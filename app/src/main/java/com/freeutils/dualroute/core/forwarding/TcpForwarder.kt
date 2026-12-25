package com.freeutils.dualroute.core.forwarding

import android.util.Log
import com.freeutils.dualroute.core.dns.DnsParser
import com.freeutils.dualroute.core.dns.DomainCache
import com.freeutils.dualroute.core.network.NetworkBinder
import com.freeutils.dualroute.core.routing.RoutingEngine
import com.freeutils.dualroute.core.sni.SniParser
import com.freeutils.dualroute.data.model.ClassificationSource
import com.freeutils.dualroute.data.model.FlowRecord
import com.freeutils.dualroute.data.model.FlowState
import com.freeutils.dualroute.data.model.NetworkType
import kotlinx.coroutines.*
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Minimal userspace TCP forwarder.
 *
 * It emulates a TCP endpoint for TUN-side flows and bridges payload to a real outbound
 * SocketChannel bound to the selected Android Network. This is intentionally conservative:
 * it supports common app traffic patterns (HTTP(S)/TCP) but is not a full RFC-compliant stack.
 */
class TcpForwarder(
    private val networkManager: NetworkBinder,
    private val routingEngine: RoutingEngine,
    private val domainCache: DomainCache,
    private val tracker: ConnectionTracker,
    private val protectSocket: (Socket) -> Boolean,
    private val writeToTun: (ByteArray) -> Unit,
    private val scope: CoroutineScope
) {
    private val tag = "TcpForwarder"
    private val sessions = ConcurrentHashMap<String, TcpSession>()
    private val selector: Selector = Selector.open()
    private val pending = LinkedBlockingQueue<() -> Unit>()
    private val running = AtomicBoolean(true)
    private val loopJob: Job

    init {
        loopJob = scope.launch(Dispatchers.IO) { loop() }
    }

    fun handle(ip: IpPacket, tcp: TcpPacket) {
        val key = key(ip, tcp)
        val existing = sessions[key]
        if (existing != null) {
            existing.onPacket(ip, tcp)
            return
        }
        if (!tcp.syn) {
            // Unknown flow; send RST so client can recover.
            if (!tcp.rst) sendRst(ip, tcp)
            return
        }
        val session = TcpSession(key, ip.src, tcp.srcPort, ip.dst, tcp.dstPort)
        sessions[key] = session
        tracker.markNew()
        session.onPacket(ip, tcp)
    }

    fun stop() {
        running.set(false)
        selector.wakeup()
        sessions.values.forEach { it.closeQuietly("VPN stopped") }
        sessions.clear()
        runCatching { selector.close() }
    }

    private fun enqueue(block: () -> Unit) {
        pending.add(block)
        selector.wakeup()
    }

    private fun loop() {
        while (running.get()) {
            try {
                drainPending()
                selector.select(1000)
                drainPending()
                val it = selector.selectedKeys().iterator()
                while (it.hasNext()) {
                    val key = it.next()
                    it.remove()
                    val session = key.attachment() as? TcpSession ?: continue
                    try {
                        if (key.isValid && key.isConnectable) session.onConnectable()
                        if (key.isValid && key.isReadable) session.onReadable()
                        if (key.isValid && key.isWritable) session.onWritable()
                    } catch (e: Exception) {
                        session.fail("I/O: ${e.message}")
                    }
                }
                cleanup()
            } catch (e: Exception) {
                if (running.get()) Log.w(tag, "selector loop: ${e.message}")
            }
        }
    }

    private fun drainPending() {
        while (true) {
            val task = pending.poll() ?: break
            runCatching { task() }.onFailure { Log.w(tag, "pending task: ${it.message}") }
        }
    }

    private fun cleanup() {
        val now = System.currentTimeMillis()
        sessions.entries.removeIf { (_, s) ->
            val stale = (s.state == TcpState.CLOSED || s.state == TcpState.ERROR) && now - s.lastActive > 5000
            val idle = now - s.lastActive > 120_000
            if (stale || idle) { s.closeQuietly(if (idle) "Idle timeout" else "Closed"); true } else false
        }
    }

    private fun key(ip: IpPacket, tcp: TcpPacket): String = "TCP|${ip.srcHost}:${tcp.srcPort}|${ip.dstHost}:${tcp.dstPort}"

    private fun sendRst(ip: IpPacket, tcp: TcpPacket) {
        val ack = if (tcp.ackFlag) tcp.ack else (tcp.seq + tcp.payloadLength + if (tcp.syn || tcp.fin) 1 else 0).toUInt().toLong()
        val seq = if (tcp.ackFlag) tcp.ack else 0L
        val flags = 0x04 or if (!tcp.ackFlag) 0x10 else 0 // RST (+ACK when responding to non-ACK)
        val pkt = PacketBuilder.buildTcp(ip.dst, tcp.dstPort, ip.src, tcp.srcPort, seq, ack, flags, 0)
        writeToTun(pkt)
    }

    private enum class TcpState { SYN_RECEIVED, CONNECTING, ESTABLISHED, FIN_WAIT, CLOSED, ERROR }

    private inner class TcpSession(
        val key: String,
        val clientAddr: InetAddress,
        val clientPort: Int,
        val remoteAddr: InetAddress,
        val remotePort: Int
    ) {
        @Volatile var state: TcpState = TcpState.SYN_RECEIVED
        @Volatile var lastActive: Long = System.currentTimeMillis()
        val flowId = ConnectionTracker.flowId("TCP", clientAddr.hostAddress ?: "", clientPort, IpFormat.format(remoteAddr), remotePort)

        private var channel: SocketChannel? = null
        private var selectionKey: SelectionKey? = null
        private var clientSeq: Long = 0
        private var serverSeq: Long = (System.nanoTime() and 0x7FFFFFFF).toLong()
        private var clientFinReceived = false
        private var serverFinSent = false
        private var pendingToRemote = ArrayDeque<ByteArray>()
        private var network: NetworkType = NetworkType.DEFAULT
        private var domain: String? = null
        private var classification: ClassificationSource = ClassificationSource.UNKNOWN
        private var sniChecked = false
        private var retryPreferred: NetworkType? = null

        @Synchronized
        fun onPacket(ip: IpPacket, tcp: TcpPacket) {
            lastActive = System.currentTimeMillis()
            when {
                tcp.rst -> { closeQuietly("Client RST"); return }
                state == TcpState.SYN_RECEIVED && tcp.syn -> {
                    clientSeq = (tcp.seq + 1).toUInt().toLong()
                    domain = domainCache.findDomain(IpFormat.format(remoteAddr))
                    classification = if (domain != null) ClassificationSource.CACHE else ClassificationSource.UNKNOWN
                    val snap = networkManager.currentSnapshot()
                    val decision = routingEngine.decide(domain, snap.wifiAvailable, snap.cellularAvailable)
                    network = decision.network
                    retryPreferred = decision.retryPreferred
                    Log.d(tag, "TCP flow domain=${domain ?: "null"} ip=${IpFormat.format(remoteAddr)} port=$remotePort ruleMatch=${decision.matchedRule?.id?.toString() ?: "-"} selectedNet=${decision.network.label} actualNet=? shouldBlock=${decision.shouldBlock} note=${decision.reason}")
                    tracker.upsert(FlowRecord(flowId, "TCP", IpFormat.format(remoteAddr), remotePort, domain, network, FlowState.CONNECTING, classification = classification, note = decision.reason))
                    if (decision.shouldBlock) {
                        sendRstToClient(tcp)
                        tracker.update(flowId) { it.copy(state = FlowState.BLOCKED, note = decision.reason) }
                        state = TcpState.CLOSED
                        return
                    }
                    // SYN-ACK
                    sendTcp(flags = 0x12, seq = serverSeq, ack = clientSeq) // SYN+ACK
                    serverSeq = (serverSeq + 1).toUInt().toLong()
                    state = TcpState.CONNECTING
                    openRemote()
                }
                tcp.syn && tcp.ackFlag && state == TcpState.CONNECTING -> {
                    // duplicate SYN; ignore
                }
                tcp.fin -> {
                    clientSeq = (tcp.seq + tcp.payloadLength + 1).toUInt().toLong()
                    sendTcp(flags = 0x10, seq = serverSeq, ack = clientSeq) // ACK FIN
                    clientFinReceived = true
                    if (!serverFinSent) {
                        sendTcp(flags = 0x11, seq = serverSeq, ack = clientSeq) // FIN+ACK
                        serverSeq = (serverSeq + 1).toUInt().toLong()
                        serverFinSent = true
                    }
                    state = TcpState.FIN_WAIT
                    enqueue { closeRemote() }
                }
                tcp.ackFlag -> {
                    // ACK of our SYN-ACK
                    if (tcp.payloadLength > 0) {
                        clientSeq = (tcp.seq + tcp.payloadLength).toUInt().toLong()
                        val payload = ip.raw.copyOfRange(tcp.payloadOffset, tcp.payloadOffset + tcp.payloadLength)
                        maybeSni(payload)
                        queueOrWrite(payload)
                        sendTcp(flags = 0x10, seq = serverSeq, ack = clientSeq) // ACK
                        tracker.addBytes(network, up = payload.size.toLong())
                        tracker.update(flowId) { it.copy(bytesUp = it.bytesUp + payload.size, state = FlowState.ACTIVE, domain = domain ?: it.domain, classification = if (domain != null && classification == ClassificationSource.UNKNOWN) ClassificationSource.SNI else classification) }
                    }
                    if (state == TcpState.FIN_WAIT && serverFinSent) {
                        closeQuietly("FIN complete")
                    }
                }
            }
        }

        private fun openRemote() {
            val preferred = retryPreferred
            if (preferred != null) {
                scope.launch(Dispatchers.IO) {
                    val deadline = System.currentTimeMillis() + 5000L
                    while (System.currentTimeMillis() < deadline && isActive && state != TcpState.CLOSED) {
                        if (networkManager.hasNetwork(preferred)) {
                            network = preferred
                            enqueue { connectRemote() }
                            return@launch
                        }
                        delay(250)
                    }
                    if (state != TcpState.CLOSED) {
                        fail("${preferred.label} unavailable (retry timeout)")
                        tracker.update(flowId) { it.copy(state = FlowState.BLOCKED) }
                    }
                }
            } else {
                enqueue { connectRemote() }
            }
        }

        private fun connectRemote() {
            if (state == TcpState.CLOSED || state == TcpState.ERROR) return
            try {
                val ch = networkManager.openSocketChannel(network) { protectSocket(it.socket()) }
                ch.configureBlocking(false)
                val connected = ch.connect(InetSocketAddress(remoteAddr, remotePort))
                channel = ch
                selectionKey = ch.register(selector, if (connected) SelectionKey.OP_READ else SelectionKey.OP_CONNECT, this)
                if (connected) onConnectable()
            } catch (e: Exception) {
                fail("Connect failed: ${e.message}")
            }
        }

        @Synchronized
        fun onConnectable() {
            val ch = channel ?: return
            try {
                if (ch.isConnectionPending) ch.finishConnect()
                state = TcpState.ESTABLISHED
                tracker.update(flowId) { it.copy(state = FlowState.ACTIVE, note = "TCP connected via ${network.label}") }
                selectionKey?.interestOps(SelectionKey.OP_READ or if (pendingToRemote.isNotEmpty()) SelectionKey.OP_WRITE else 0)
                flushPending()
            } catch (e: Exception) {
                fail("Finish connect: ${e.message}")
            }
        }

        @Synchronized
        fun onReadable() {
            val ch = channel ?: return
            val buf = ByteArray(16 * 1024)
            try {
                val n = ch.read(ByteBuffer.wrap(buf))
                if (n > 0) {
                    var offset = 0
                    while (offset < n) {
                        val chunkLen = min(1400, n - offset)
                        val chunk = buf.copyOfRange(offset, offset + chunkLen)
                        sendTcp(flags = 0x18, seq = serverSeq, ack = clientSeq, payload = chunk) // PSH+ACK
                        serverSeq = (serverSeq + chunk.size).toUInt().toLong()
                        tracker.addBytes(network, down = chunk.size.toLong())
                        tracker.update(flowId) { it.copy(bytesDown = it.bytesDown + chunk.size, state = FlowState.ACTIVE) }
                        offset += chunkLen
                    }
                    lastActive = System.currentTimeMillis()
                } else if (n < 0) {
                    if (!serverFinSent) {
                        sendTcp(flags = 0x11, seq = serverSeq, ack = clientSeq)
                        serverSeq = (serverSeq + 1).toUInt().toLong()
                        serverFinSent = true
                    }
                    state = TcpState.FIN_WAIT
                    closeRemote()
                }
            } catch (e: IOException) {
                fail("Read: ${e.message}")
            }
        }

        @Synchronized
        fun onWritable() {
            flushPending()
        }

        private fun queueOrWrite(payload: ByteArray) {
            val ch = channel
            if (ch == null || !ch.isConnected) {
                pendingToRemote.addLast(payload)
                return
            }
            pendingToRemote.addLast(payload)
            enqueue { flushPending() }
        }

        @Synchronized
        private fun flushPending() {
            val ch = channel ?: return
            try {
                while (pendingToRemote.isNotEmpty()) {
                    val head = pendingToRemote.first()
                    val buf = ByteBuffer.wrap(head)
                    ch.write(buf)
                    if (buf.hasRemaining()) {
                        val remaining = ByteArray(buf.remaining())
                        buf.get(remaining)
                        pendingToRemote.removeFirst()
                        pendingToRemote.addFirst(remaining)
                        selectionKey?.interestOps(SelectionKey.OP_READ or SelectionKey.OP_WRITE)
                        return
                    } else {
                        pendingToRemote.removeFirst()
                    }
                }
                selectionKey?.interestOps(SelectionKey.OP_READ)
            } catch (e: Exception) {
                fail("Write: ${e.message}")
            }
        }

        private fun maybeSni(payload: ByteArray) {
            if (sniChecked || payload.isEmpty()) return
            sniChecked = true
            val sni = runCatching { SniParser.parseClientHelloSni(payload) }.getOrNull() ?: return
            domain = DomainCache.normalizeDomain(sni) ?: sni
            classification = ClassificationSource.SNI
            // Cache SNI -> IP for future flows (never reroute the existing TCP connection).
            domainCache.put(domain!!, IpFormat.format(remoteAddr), if (remoteAddr.address.size == 16) DnsParser.TYPE_AAAA else DnsParser.TYPE_A, 120, "SNI")
            tracker.setDnsCacheEntries(domainCache.size())
            tracker.update(flowId) { it.copy(domain = domain, classification = ClassificationSource.SNI, note = (it.note ?: "") + " | SNI observed") }
        }

        private fun sendTcp(flags: Int, seq: Long, ack: Long, payload: ByteArray = ByteArray(0)) {
            val pkt = PacketBuilder.buildTcp(remoteAddr, remotePort, clientAddr, clientPort, seq, ack, flags, 65535, payload)
            writeToTun(pkt)
        }

        private fun sendRstToClient(tcp: TcpPacket) {
            val pkt = PacketBuilder.buildTcp(remoteAddr, remotePort, clientAddr, clientPort, 0, (tcp.seq + 1).toUInt().toLong(), 0x14, 0) // RST+ACK
            writeToTun(pkt)
        }

        @Synchronized
        fun fail(reason: String) {
            if (state == TcpState.CLOSED || state == TcpState.ERROR) return
            state = TcpState.ERROR
            tracker.update(flowId) { it.copy(state = FlowState.ERROR, note = reason) }
            runCatching { sendTcp(flags = 0x14, seq = serverSeq, ack = clientSeq) } // RST+ACK
            closeRemote()
            lastActive = System.currentTimeMillis()
        }

        @Synchronized
        fun closeQuietly(reason: String) {
            if (state == TcpState.CLOSED) return
            val terminal = state == TcpState.ERROR || state == TcpState.FIN_WAIT
            state = TcpState.CLOSED
            closeRemote()
            tracker.update(flowId) {
                if (it.state == FlowState.ERROR || it.state == FlowState.BLOCKED) it
                else it.copy(state = if (terminal) FlowState.CLOSED else FlowState.CLOSED, note = reason)
            }
            lastActive = System.currentTimeMillis()
        }

        private fun closeRemote() {
            runCatching { selectionKey?.cancel() }
            runCatching { channel?.close() }
            selectionKey = null
            channel = null
        }
    }
}
