package com.freeutils.dualroute.core.forwarding

import android.util.Log
import com.freeutils.dualroute.core.dns.DnsParser
import com.freeutils.dualroute.core.dns.DomainCache
import com.freeutils.dualroute.core.network.NetworkBinder
import com.freeutils.dualroute.core.routing.RoutingEngine
import com.freeutils.dualroute.data.model.ClassificationSource
import com.freeutils.dualroute.data.model.FlowRecord
import com.freeutils.dualroute.data.model.FlowState
import com.freeutils.dualroute.data.model.NetworkType
import kotlinx.coroutines.*
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

class UdpForwarder(
    private val networkManager: NetworkBinder,
    private val routingEngine: RoutingEngine,
    private val domainCache: DomainCache,
    private val tracker: ConnectionTracker,
    private val protect: (DatagramSocket) -> Boolean,
    private val writeToTun: (ByteArray) -> Unit,
    private val scope: CoroutineScope,
    private val dnsPort: Int = 53
) {
    private val tag = "UdpForwarder"
    private val sessions = ConcurrentHashMap<String, UdpSession>()
    private val sessionTimeoutMs = 60_000L

    fun handle(ip: IpPacket, udp: UdpPacket) {
        // --- DNS Response (source port == 53): came back via TUN, cache it and inject back to TUN ---
        if (udp.srcPort == dnsPort) {
            handleDnsResponse(ip, udp)
            // Write the original response packet straight back to the TUN so the requesting app receives it.
            writeToTun(ip.raw.copyOfRange(0, ip.totalLength))
            return
        }

        val key = sessionKey(ip, udp)
        val now = System.currentTimeMillis()
        val existing = sessions[key]
        if (existing != null) {
            existing.lastActive = now
            existing.sendPayload(ip.raw.copyOfRange(udp.payloadOffset, udp.payloadOffset + udp.payloadLength))
            return
        }

        val payload = ip.raw.copyOfRange(udp.payloadOffset, udp.payloadOffset + udp.payloadLength)
        val dnsDomain = maybeParseDnsQuery(payload, udp.dstPort)
        val cachedDomain = domainCache.findDomain(ip.dstHost)
        val domain = dnsDomain ?: cachedDomain
        val classification = when {
            dnsDomain != null -> ClassificationSource.DNS
            cachedDomain != null -> ClassificationSource.CACHE
            else -> ClassificationSource.UNKNOWN
        }
        val snap = networkManager.currentSnapshot()
        val decision = routingEngine.decide(domain, snap.wifiAvailable, snap.cellularAvailable)
        val chosen = decision.network
        val flowId = ConnectionTracker.flowId("UDP", ip.srcHost, udp.srcPort, ip.dstHost, udp.dstPort)

        Log.d(tag, "UDP flow domain=${domain ?: "null"} ip=${ip.dstHost} port=${udp.dstPort} ruleMatch=${decision.matchedRule?.id?.toString() ?: "-"} selectedNet=${chosen.label} actualNet=? shouldBlock=${decision.shouldBlock} note=${decision.reason}")

        if (decision.shouldBlock) {
            tracker.upsert(FlowRecord(flowId, "UDP", ip.dstHost, udp.dstPort, domain, chosen, FlowState.BLOCKED, classification = classification, note = decision.reason))
            return
        }

        val session = UdpSession(
            key = key,
            flowId = flowId,
            src = ip.src,
            srcPort = udp.srcPort,
            dst = ip.dst,
            dstPort = udp.dstPort,
            domain = domain,
            network = chosen,
            classification = classification,
            retryPreferred = decision.retryPreferred
        )
        val prev = sessions.putIfAbsent(key, session)
        if (prev != null) {
            prev.sendPayload(payload)
            return
        }
        tracker.markNew()
        tracker.upsert(FlowRecord(flowId, "UDP", ip.dstHost, udp.dstPort, domain, chosen, FlowState.CONNECTING, classification = classification, note = decision.reason))
        session.start(payload)
    }

    /** Handle an inbound DNS response packet that arrived via the TUN. Cache domain->IP mappings. */
    private fun handleDnsResponse(ip: IpPacket, udp: UdpPacket) {
        val payload = ip.raw.copyOfRange(udp.payloadOffset, udp.payloadOffset + udp.payloadLength)
        val msg = runCatching { DnsParser.parse(payload) }.getOrNull() ?: return
        if (!msg.isResponse) return
        val questionName = msg.questions.firstOrNull()?.name
        for (ans in msg.answers) {
            val ipAddr = ans.address ?: continue
            if (ans.type == DnsParser.TYPE_A || ans.type == DnsParser.TYPE_AAAA) {
                domainCache.put(ans.name, ipAddr, ans.type, ans.ttl, "DNS")
                // CNAME chains: bind the original question name to the final IP too.
                if (questionName != null && questionName != ans.name) {
                    domainCache.put(questionName, ipAddr, ans.type, ans.ttl, "DNS-CNAME")
                }
            }
        }
        tracker.setDnsCacheEntries(domainCache.size())
        Log.d(tag, "DNS response cached: question=${questionName ?: "-"} answers=${msg.answers.size} cacheSize=${domainCache.size()}")
    }

    fun stop() {
        sessions.values.forEach { it.close() }
        sessions.clear()
    }

    fun cleanup() {
        val now = System.currentTimeMillis()
        sessions.entries.removeIf { (_, s) ->
            val stale = now - s.lastActive > sessionTimeoutMs
            if (stale) s.close()
            stale
        }
    }

    private fun maybeParseDnsQuery(payload: ByteArray, dstPort: Int): String? {
        if (dstPort != dnsPort) return null
        val msg = runCatching { DnsParser.parse(payload) }.getOrNull() ?: return null
        if (msg.isResponse) return null
        return msg.questions.firstOrNull()?.name
    }

    private fun sessionKey(ip: IpPacket, udp: UdpPacket): String =
        "UDP|${ip.srcHost}:${udp.srcPort}|${ip.dstHost}:${udp.dstPort}"

    private inner class UdpSession(
        val key: String,
        val flowId: String,
        val src: InetAddress,
        val srcPort: Int,
        val dst: InetAddress,
        val dstPort: Int,
        val domain: String?,
        val network: NetworkType,
        val classification: ClassificationSource,
        val retryPreferred: NetworkType?
    ) {
        @Volatile var lastActive: Long = System.currentTimeMillis()
        @Volatile private var socket: DatagramSocket? = null
        @Volatile private var job: Job? = null
        @Volatile private var closed = false
        private val queuedPayloads = ArrayDeque<ByteArray>()

        fun start(firstPayload: ByteArray) {
            queuedPayloads.addLast(firstPayload)
            job = scope.launch(Dispatchers.IO) {
                try {
                    // Bounded wait for preferred network when RETRY_UNTIL_AVAILABLE is configured.
                    if (retryPreferred != null && !waitForNetwork(retryPreferred, 5000L)) {
                        tracker.update(flowId) { it.copy(state = FlowState.BLOCKED, note = "${retryPreferred.label} did not return within 5s") }
                        close()
                        return@launch
                    }
                    val s = networkManager.openDatagramSocket(network, protect)
                    s.soTimeout = 15000
                    s.connect(dst, dstPort)
                    socket = s
                    tracker.update(flowId) { it.copy(state = FlowState.ACTIVE, note = "UDP active via ${network.label}") }
                    synchronized(queuedPayloads) {
                        while (queuedPayloads.isNotEmpty()) sendPayloadInternal(s, queuedPayloads.removeFirst())
                    }
                    val buf = ByteArray(64 * 1024)
                    while (isActive && !closed) {
                        try {
                            val packet = DatagramPacket(buf, buf.size)
                            s.receive(packet)
                            lastActive = System.currentTimeMillis()
                            val data = packet.data.copyOf(packet.length)
                            val out = PacketBuilder.buildUdp(dst, dstPort, src, srcPort, data)
                            writeToTun(out)
                            tracker.addBytes(network, down = data.size.toLong())
                            tracker.update(flowId) { it.copy(bytesDown = it.bytesDown + data.size, state = FlowState.ACTIVE) }
                        } catch (_: SocketTimeoutException) {
                            if (System.currentTimeMillis() - lastActive > sessionTimeoutMs) break
                        }
                    }
                } catch (e: Exception) {
                    if (!closed) {
                        Log.w(tag, "UDP session failed $flowId: ${e.message}")
                        tracker.update(flowId) { it.copy(state = FlowState.ERROR, note = e.message) }
                    }
                } finally {
                    close()
                }
            }
        }

        private suspend fun waitForNetwork(type: NetworkType, timeoutMs: Long): Boolean {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline && currentCoroutineContext().isActive && !closed) {
                if (networkManager.hasNetwork(type)) return true
                delay(250)
            }
            return false
        }

        fun sendPayload(payload: ByteArray) {
            synchronized(queuedPayloads) { queuedPayloads.addLast(payload) }
            val s = socket ?: return
            scope.launch(Dispatchers.IO) {
                synchronized(queuedPayloads) {
                    while (queuedPayloads.isNotEmpty() && !closed) {
                        runCatching { sendPayloadInternal(s, queuedPayloads.removeFirst()) }
                    }
                }
            }
        }

        private fun sendPayloadInternal(s: DatagramSocket, payload: ByteArray) {
            if (payload.isEmpty()) return
            s.send(DatagramPacket(payload, payload.size, dst, dstPort))
            lastActive = System.currentTimeMillis()
            tracker.addBytes(network, up = payload.size.toLong())
            tracker.update(flowId) { it.copy(bytesUp = it.bytesUp + payload.size, state = FlowState.ACTIVE) }
        }

        fun close() {
            if (closed) return
            closed = true
            runCatching { socket?.close() }
            job?.cancel()
            sessions.remove(key, this)
            tracker.update(flowId) { if (it.state == FlowState.ACTIVE || it.state == FlowState.CONNECTING) it.copy(state = FlowState.CLOSED) else it }
        }
    }
}
