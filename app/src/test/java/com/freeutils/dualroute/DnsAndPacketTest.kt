package com.freeutils.dualroute

import com.freeutils.dualroute.core.dns.DnsParser
import com.freeutils.dualroute.core.dns.DomainCache
import com.freeutils.dualroute.core.forwarding.ConnectionTracker
import com.freeutils.dualroute.core.forwarding.PacketBuilder
import com.freeutils.dualroute.core.forwarding.PacketParser
import com.freeutils.dualroute.core.sni.SniParser
import com.freeutils.dualroute.data.model.*
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.nio.ByteBuffer

class DnsAndPacketTest {
    private fun buildDnsQuery(name: String, type: Int = DnsParser.TYPE_A, id: Int = 0x1234): ByteArray {
        val buf = ByteBuffer.allocate(512)
        buf.putShort(id.toShort())
        buf.putShort(0x0100.toShort()) // standard query, RD
        buf.putShort(1) // qdcount
        buf.putShort(0); buf.putShort(0); buf.putShort(0)
        name.split('.').forEach { label ->
            buf.put(label.length.toByte())
            buf.put(label.toByteArray(Charsets.US_ASCII))
        }
        buf.put(0)
        buf.putShort(type.toShort())
        buf.putShort(1.toShort())
        return buf.array().copyOf(buf.position())
    }

    private fun buildDnsResponse(query: ByteArray, answers: List<Triple<String, Int, String>>, ttl: Int = 60): ByteArray {
        val q = DnsParser.parse(query)!!
        val buf = ByteBuffer.allocate(1024)
        buf.putShort(0x1234.toShort())
        buf.putShort(0x8180.toShort()) // response, no error
        buf.putShort(1.toShort())
        buf.putShort(answers.size.toShort())
        buf.putShort(0); buf.putShort(0)
        buf.put(query.copyOfRange(12, query.size))
        for ((name, type, addr) in answers) {
            name.split('.').forEach { label ->
                buf.put(label.length.toByte())
                buf.put(label.toByteArray(Charsets.US_ASCII))
            }
            buf.put(0)
            buf.putShort(type.toShort())
            buf.putShort(1.toShort())
            buf.putInt(ttl)
            val ipBytes = InetAddress.getByName(addr).address
            buf.putShort(ipBytes.size.toShort())
            buf.put(ipBytes)
        }
        return buf.array().copyOf(buf.position())
    }

    @Test
    fun dnsParserHandlesQueriesAndAaaaResponses() {
        val q = buildDnsQuery("youtube.com", DnsParser.TYPE_AAAA)
        val parsedQ = DnsParser.parse(q)!!
        assertFalse(parsedQ.isResponse)
        assertEquals("youtube.com", parsedQ.questions[0].name)
        assertEquals(DnsParser.TYPE_AAAA, parsedQ.questions[0].type)

        val resp = buildDnsResponse(q, listOf(
            Triple("youtube.com", DnsParser.TYPE_A, "142.250.64.78"),
            Triple("youtube.com", DnsParser.TYPE_AAAA, "2607:f8b0:4004:800::200e")
        ), ttl = 120)
        val pr = DnsParser.parse(resp)!!
        assertTrue(pr.isResponse)
        assertEquals(2, pr.answers.size)
        assertEquals("142.250.64.78", pr.answers[0].address)
        assertEquals("2607:f8b0:4004:800::200e", pr.answers[1].address)
        assertEquals(120L, pr.answers[1].ttl)
    }

    @Test
    fun domainCacheTtlAndMultipleIps() {
        val cache = DomainCache()
        cache.put("youtube.com", "142.250.64.78", DnsParser.TYPE_A, ttlSeconds = 10)
        cache.put("youtube.com", "142.250.64.79", DnsParser.TYPE_A, ttlSeconds = 10)
        assertEquals("youtube.com", cache.findDomain("142.250.64.78"))
        assertEquals("youtube.com", cache.findDomain("142.250.64.79"))
        assertEquals(2, cache.size())
        Thread.sleep(120)
        cache.prune(System.currentTimeMillis() + 60_000)
        assertNull(cache.findDomain("142.250.64.78"))
        assertEquals(0, cache.size())
    }

    @Test
    fun ipv4PacketRoundTrip() {
        val src = InetAddress.getByName("10.88.0.2")
        val dst = InetAddress.getByName("1.1.1.1")
        val payload = buildDnsQuery("example.com")
        val udp = PacketBuilder.buildUdp(src, 42000, dst, 53, payload)
        val ip = PacketParser.parse(udp, udp.size)!!
        assertEquals(4, ip.version)
        assertEquals(17, ip.protocol)
        val parsedUdp = PacketParser.parseUdp(ip)!!
        assertEquals(42000, parsedUdp.srcPort)
        assertEquals(53, parsedUdp.dstPort)
        val p = ip.raw.copyOfRange(parsedUdp.payloadOffset, parsedUdp.payloadOffset + parsedUdp.payloadLength)
        assertArrayEquals(payload, p)
    }

    @Test
    fun ipv6TcpPacketRoundTrip() {
        val src = InetAddress.getByName("fd66:1:1::2")
        val dst = InetAddress.getByName("2606:4700:4700::1111")
        val payload = "GET / HTTP/1.1\r\n\r\n".toByteArray()
        val pkt = PacketBuilder.buildTcp(src, 54321, dst, 443, 100L, 200L, 0x18, 65535, payload)
        val ip = PacketParser.parse(pkt, pkt.size)!!
        assertEquals(6, ip.version)
        assertEquals(6, ip.protocol)
        val tcp = PacketParser.parseTcp(ip)!!
        assertEquals(54321, tcp.srcPort)
        assertEquals(443, tcp.dstPort)
        assertEquals(100L, tcp.seq)
        assertEquals(200L, tcp.ack)
        assertTrue(tcp.psh && tcp.ackFlag)
        assertArrayEquals(payload, ip.raw.copyOfRange(tcp.payloadOffset, tcp.payloadOffset + tcp.payloadLength))
    }

    @Test
    fun ipv6ExtensionHeadersAreWalkedAndFragmentsDropped() {
        val src = InetAddress.getByName("fd66:1:1::2")
        val dst = InetAddress.getByName("2606:4700:4700::1111")
        val udp = PacketBuilder.buildIpv6Udp(src, 30000, dst, 53, buildDnsQuery("example.com"))
        // Insert a Destination Options extension header (next header = 17, hdr ext len = 0 -> 8 bytes)
        val out = ByteBuffer.allocate(udp.size + 8)
        out.put(udp.copyOfRange(0, 6))
        out.put(60.toByte()) // next header = destination options
        out.put(udp.copyOfRange(7, 40))
        out.put(17.toByte()); out.put(0.toByte()); out.put(ShortArray(3).let { ByteArray(6) })
        out.put(udp.copyOfRange(40, udp.size))
        val parsed = PacketParser.parse(out.array(), out.array().size)!!
        assertEquals(17, parsed.protocol)
        assertEquals(8, parsed.payloadOffset - 40)
        // Fragment header => drop
        val frag = ByteBuffer.allocate(udp.size + 8)
        frag.put(udp.copyOfRange(0, 6))
        frag.put(44.toByte())
        frag.put(udp.copyOfRange(7, 40))
        frag.put(17.toByte()); frag.put(0.toByte()); frag.put(ByteArray(6))
        frag.put(udp.copyOfRange(40, udp.size))
        assertNull(PacketParser.parse(frag.array(), frag.array().size))
    }

    @Test
    fun sniParserExtractsHostname() {
        val host = "youtube.com"
        val hostBytes = host.toByteArray(Charsets.US_ASCII)
        val sniList = ByteBuffer.allocate(3 + hostBytes.size).apply {
            put(0.toByte())
            putShort(hostBytes.size.toShort())
            put(hostBytes)
        }.array()
        val serverNameExt = ByteBuffer.allocate(4 + 2 + sniList.size).apply {
            putShort(0.toShort())
            putShort((2 + sniList.size).toShort())
            putShort(sniList.size.toShort())
            put(sniList)
        }.array()
        val body = ByteBuffer.allocate(2 + 32 + 1 + 4 + 2 + 2 + serverNameExt.size).apply {
            putShort(0x0303.toShort()) // legacy version
            put(ByteArray(32)) // random
            put(0.toByte()) // session id len
            putShort(2.toShort()); putShort(0x1301.toShort()) // cipher suites
            put(1.toByte()); put(0.toByte()) // compression
            putShort(serverNameExt.size.toShort())
            put(serverNameExt)
        }.array()
        val handshake = ByteBuffer.allocate(4 + body.size).apply {
            put(1.toByte())
            put(byteArrayOf((body.size ushr 16).toByte(), (body.size ushr 8).toByte(), body.size.toByte()))
            put(body)
        }.array()
        val record = ByteBuffer.allocate(5 + handshake.size).apply {
            put(0x16.toByte()); putShort(0x0301.toShort()); putShort(handshake.size.toShort()); put(handshake)
        }.array()
        assertEquals(host, SniParser.parseClientHelloSni(record))
        assertNull(SniParser.parseClientHelloSni(record.copyOf(20)))
    }

    @Test
    fun connectionTrackerAggregatesBytes() {
        val tracker = ConnectionTracker()
        val flow = FlowRecord("id1", "TCP", "1.2.3.4", 443, "example.com", NetworkType.WIFI, FlowState.ACTIVE)
        tracker.markNew()
        tracker.upsert(flow)
        tracker.addBytes(NetworkType.WIFI, up = 100, down = 400)
        tracker.addBytes(NetworkType.MOBILE, down = 250)
        tracker.update("id1") { it.copy(bytesUp = 100, bytesDown = 400) }
        assertEquals(1, tracker.stats.value.activeConnections)
        assertEquals(500, tracker.stats.value.wifiBytes)
        assertEquals(250, tracker.stats.value.mobileBytes)
        assertEquals(1, tracker.stats.value.totalConnections)
        assertEquals(100, tracker.snapshot().first().bytesUp)
    }
}
