package com.freeutils.dualroute

import com.freeutils.dualroute.core.dns.DnsParser
import com.freeutils.dualroute.core.dns.DomainCache
import com.freeutils.dualroute.core.forwarding.*
import com.freeutils.dualroute.core.network.NetworkBinder
import com.freeutils.dualroute.core.routing.RoutingEngine
import com.freeutils.dualroute.data.db.RoutingRuleEntity
import com.freeutils.dualroute.data.model.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import java.net.*
import java.nio.channels.SocketChannel
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * JVM integration test of the real userspace forwarding engine against local
 * loopback TCP/UDP servers, without requiring an Android device.
 */
class ForwardingIntegrationTest {
    private class FakeBinder : NetworkBinder {
        @Volatile var snapshot = NetworkSnapshot(wifiAvailable = true, cellularAvailable = true)
        override fun currentSnapshot() = snapshot
        override fun hasNetwork(type: NetworkType) = when (type) {
            NetworkType.WIFI -> snapshot.wifiAvailable
            NetworkType.MOBILE -> snapshot.cellularAvailable
            NetworkType.DEFAULT -> true
        }
        override fun openSocketChannel(type: NetworkType, protect: (SocketChannel) -> Boolean): SocketChannel =
            SocketChannel.open().also { protect(it) }
        override fun openDatagramSocket(type: NetworkType, protect: (DatagramSocket) -> Boolean): DatagramSocket =
            DatagramSocket().also { protect(it) }
    }

    private class TunRecorder {
        val packets = ConcurrentLinkedQueue<ByteArray>()
        @Volatile var listener: ((ByteArray) -> Unit)? = null
        fun write(bytes: ByteArray) {
            packets.add(bytes)
            listener?.invoke(bytes)
        }
        fun waitFor(timeoutMs: Long = 5000L, predicate: (IpPacket) -> Boolean): IpPacket? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                while (true) {
                    val raw = packets.poll() ?: break
                    val ip = PacketParser.parse(raw, raw.size) ?: continue
                    if (predicate(ip)) return ip
                }
                Thread.sleep(10)
            }
            return null
        }
    }

    @Test
    fun tcpForwardingCompletesHandshakeAndEchoesPayloadWithRuleNetwork() = runBlocking(Dispatchers.IO) {
        val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val serverJob = launch {
            while (running.get()) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                launch {
                    client.use { s ->
                        val buf = ByteArray(4096)
                        while (running.get()) {
                            val n = runCatching { s.getInputStream().read(buf) }.getOrNull() ?: -1
                            if (n <= 0) break
                            s.getOutputStream().write(buf, 0, n)
                            s.getOutputStream().flush()
                        }
                    }
                }
            }
        }

        val binder = FakeBinder()
        val cache = DomainCache()
        // Simulate a previously observed DNS A answer for example.com -> 127.0.0.1
        cache.put("example.com", "127.0.0.1", DnsParser.TYPE_A, 300)
        val engine = RoutingEngine()
        engine.updateSettings(AppSettings(defaultNetwork = NetworkType.WIFI, strictUnknown = true))
        engine.updateRules(listOf(RoutingRuleEntity(1, "example.com", MatchType.DOMAIN_AND_SUBDOMAINS, NetworkType.MOBILE, true)))
        val tracker = ConnectionTracker()
        val tun = TunRecorder()
        val forwarder = TcpForwarder(binder, engine, cache, tracker, { true }, { tun.write(it) }, this)

        val src = InetAddress.getByName("10.88.0.2")
        val dst = InetAddress.getByName("127.0.0.1")
        val srcPort = 40001
        val dstPort = server.localPort
        val clientSeq = 1000L

        fun sendTcp(seq: Long, ack: Long, flags: Int, payload: ByteArray = ByteArray(0)) {
            val pkt = PacketBuilder.buildTcp(src, srcPort, dst, dstPort, seq, ack, flags, 65535, payload)
            val ip = PacketParser.parse(pkt, pkt.size)!!
            forwarder.handle(ip, PacketParser.parseTcp(ip)!!)
        }

        sendTcp(clientSeq, 0L, 0x02) // SYN
        val synAckIp = tun.waitFor { ip ->
            val t = PacketParser.parseTcp(ip) ?: return@waitFor false
            t.syn && t.ackFlag
        } ?: throw AssertionError("No SYN-ACK from engine")
        val synAck = PacketParser.parseTcp(synAckIp)!!
        val serverSeq = synAck.seq + 1
        sendTcp(serverSeq, 0L, 0x10) // ACK

        val message = "hello dualroute".toByteArray()
        sendTcp(serverSeq, 0L, 0x18, message) // PSH+ACK
        val echoedIp = tun.waitFor { ip ->
            val t = PacketParser.parseTcp(ip) ?: return@waitFor false
            t.payloadLength > 0 && ip.raw.copyOfRange(t.payloadOffset, t.payloadOffset + t.payloadLength).contentEquals(message)
        } ?: throw AssertionError("No echoed TCP payload from engine")

        val echoed = PacketParser.parseTcp(echoedIp)!!
        assertArrayEquals(message, echoedIp.raw.copyOfRange(echoed.payloadOffset, echoed.payloadOffset + echoed.payloadLength))
        val flow = tracker.snapshot().firstOrNull { it.protocol == "TCP" } ?: throw AssertionError("No TCP flow tracked")
        assertEquals("example.com", flow.domain)
        assertEquals(NetworkType.MOBILE, flow.selectedNetwork)
        assertTrue(flow.bytesUp >= message.size)
        assertTrue(flow.bytesDown >= message.size)

        forwarder.stop()
        running.set(false)
        server.close()
        serverJob.join()
    }

    @Test
    fun udpForwardingAndDnsCachePopulationWork() = runBlocking(Dispatchers.IO) {
        val echo = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val echoJob = launch {
            val buf = ByteArray(2048)
            while (running.get()) {
                val p = DatagramPacket(buf, buf.size)
                runCatching { echo.receive(p) }.onFailure { break }
                val data = buf.copyOfRange(p.offset, p.offset + p.length)
                val parsed = runCatching { DnsParser.parse(data) }.getOrNull()
                val replyData = if (parsed != null && !parsed.isResponse && parsed.questions.isNotEmpty()) {
                    buildSimpleDnsResponse(data, parsed.questions[0].name, "127.0.0.1", ttl = 60)
                } else data
                val reply = DatagramPacket(replyData, replyData.size, p.socketAddress)
                runCatching { echo.send(reply) }
            }
        }

        val binder = FakeBinder()
        val cache = DomainCache()
        val engine = RoutingEngine()
        engine.updateSettings(AppSettings(defaultNetwork = NetworkType.WIFI))
        val tracker = ConnectionTracker()
        val tun = TunRecorder()
        val forwarder = UdpForwarder(binder, engine, cache, tracker, { true }, { tun.write(it) }, this, dnsPort = echo.localPort)

        val src = InetAddress.getByName("10.88.0.2")
        val dst = InetAddress.getByName("127.0.0.1")
        val srcPort = 45001
        val dstPort = echo.localPort
        val payload = "udp-ping".toByteArray()
        var pkt = PacketBuilder.buildUdp(src, srcPort, dst, dstPort, payload)
        var ip = PacketParser.parse(pkt, pkt.size)!!
        forwarder.handle(ip, PacketParser.parseUdp(ip)!!)

        val echoedIp = tun.waitFor { p ->
            val u = PacketParser.parseUdp(p) ?: return@waitFor false
            u.dstPort == srcPort && u.payloadLength > 0 &&
                p.raw.copyOfRange(u.payloadOffset, u.payloadOffset + u.payloadLength).contentEquals(payload)
        } ?: throw AssertionError("No echoed UDP payload")
        val echoedUdp = PacketParser.parseUdp(echoedIp)!!
        assertEquals(dstPort, echoedUdp.srcPort)
        assertArrayEquals(payload, echoedIp.raw.copyOfRange(echoedUdp.payloadOffset, echoedUdp.payloadOffset + echoedUdp.payloadLength))

        // Directly inject a DNS response packet (as if it arrived via TUN) to verify caching.
        val dnsQuery = buildSimpleDnsQuery("cached.example")
        val dnsResponse = buildSimpleDnsResponse(dnsQuery, "cached.example", "127.0.0.1", ttl = 60)
        val dnsRespPacket = PacketBuilder.buildUdp(dst, echo.localPort, src, 45002, dnsResponse)
        val dnsRespIp = PacketParser.parse(dnsRespPacket, dnsRespPacket.size)!!
        forwarder.handle(dnsRespIp, PacketParser.parseUdp(dnsRespIp)!!)
        assertEquals("cached.example", cache.findDomain("127.0.0.1"))

        forwarder.stop()
        running.set(false)
        echo.close()
        echoJob.join()
    }

    private fun buildSimpleDnsQuery(name: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val bb = java.nio.ByteBuffer.allocate(512)
        bb.putShort(0x2222.toShort()); bb.putShort(0x0100.toShort())
        bb.putShort(1); bb.putShort(0); bb.putShort(0); bb.putShort(0)
        name.split('.').forEach { l -> bb.put(l.length.toByte()); bb.put(l.toByteArray(Charsets.US_ASCII)) }
        bb.put(0); bb.putShort(1); bb.putShort(1)
        return bb.array().copyOf(bb.position())
    }

    private fun buildSimpleDnsResponse(query: ByteArray, name: String, ip: String, ttl: Int): ByteArray {
        val bb = java.nio.ByteBuffer.allocate(512)
        bb.put(query.copyOfRange(0, 2)); bb.putShort(0x8180.toShort())
        bb.putShort(1); bb.putShort(1); bb.putShort(0); bb.putShort(0)
        bb.put(query.copyOfRange(12, query.size))
        name.split('.').forEach { l -> bb.put(l.length.toByte()); bb.put(l.toByteArray(Charsets.US_ASCII)) }
        bb.put(0); bb.putShort(1); bb.putShort(1); bb.putInt(ttl)
        val addr = InetAddress.getByName(ip).address
        bb.putShort(addr.size.toShort()); bb.put(addr)
        return bb.array().copyOf(bb.position())
    }
}
