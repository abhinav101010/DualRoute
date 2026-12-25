package com.freeutils.dualroute.core.forwarding

import java.net.InetAddress
import java.nio.ByteBuffer

enum class IpProto(val number: Int) { TCP(6), UDP(17), ICMP(1), ICMPV6(58), OTHER(-1);
    companion object { fun from(n: Int) = entries.firstOrNull { it.number == n } ?: OTHER }
}

/** Version-agnostic parsed IP header (IPv4/IPv6). */
data class IpPacket(
    val version: Int,
    val protocol: Int,
    val src: InetAddress,
    val dst: InetAddress,
    val payloadOffset: Int,
    val payloadLength: Int,
    val totalLength: Int,
    val raw: ByteArray
) {
    val srcHost: String get() = IpFormat.format(src)
    val dstHost: String get() = IpFormat.format(dst)
    val isV6: Boolean get() = version == 6
}

data class UdpPacket(
    val srcPort: Int,
    val dstPort: Int,
    val length: Int,
    val checksum: Int,
    val payloadOffset: Int,
    val payloadLength: Int
)

data class TcpPacket(
    val srcPort: Int,
    val dstPort: Int,
    val seq: Long,
    val ack: Long,
    val dataOffset: Int,
    val flags: Int,
    val window: Int,
    val checksum: Int,
    val payloadOffset: Int,
    val payloadLength: Int
) {
    val syn: Boolean get() = flags and 0x02 != 0
    val ackFlag: Boolean get() = flags and 0x10 != 0
    val fin: Boolean get() = flags and 0x01 != 0
    val rst: Boolean get() = flags and 0x04 != 0
    val psh: Boolean get() = flags and 0x08 != 0
}

object PacketParser {
    /** Parses IPv4 and IPv6 packets. Extension headers are walked; fragmented packets are dropped. */
    fun parse(raw: ByteArray, length: Int): IpPacket? {
        if (length < 20) return null
        return when (raw[0].toInt() ushr 4) {
            4 -> parseIpv4(raw, length)
            6 -> parseIpv6(raw, length)
            else -> null
        }
    }

    fun parseIpv4(raw: ByteArray, length: Int): IpPacket? {
        if (length < 20) return null
        val b = ByteBuffer.wrap(raw, 0, length)
        val vihl = b.get(0).toInt() and 0xFF
        if ((vihl ushr 4) != 4) return null
        val ihl = (vihl and 0x0F) * 4
        if (ihl < 20 || length < ihl) return null
        val totalLen = (b.getShort(2).toInt() and 0xFFFF).coerceAtMost(length)
        if (totalLen < ihl) return null
        val frag = b.getShort(6).toInt() and 0xFFFF
        if ((frag and 0x1FFF) != 0) return null // non-first fragment: drop safely
        val proto = b.get(9).toInt() and 0xFF
        val src = InetAddress.getByAddress(raw.copyOfRange(12, 16))
        val dst = InetAddress.getByAddress(raw.copyOfRange(16, 20))
        return IpPacket(4, proto, src, dst, ihl, totalLen - ihl, totalLen, raw.copyOf(totalLen))
    }

    fun parseIpv6(raw: ByteArray, length: Int): IpPacket? {
        if (length < 40) return null
        if ((raw[0].toInt() ushr 4) != 6) return null
        val payloadLen = (ByteBuffer.wrap(raw, 4, 2).short.toInt() and 0xFFFF)
        val totalLen = (40 + payloadLen).coerceAtMost(length)
        if (payloadLen > length - 40) return null
        val src = InetAddress.getByAddress(raw.copyOfRange(8, 24))
        val dst = InetAddress.getByAddress(raw.copyOfRange(24, 40))
        var nextHeader = raw[6].toInt() and 0xFF
        var offset = 40
        var guard = 0
        while (nextHeader in setOf(0, 43, 44, 51, 60)) {
            if (++guard > 8 || offset + 8 > totalLen) return null
            if (nextHeader == 44) {
                // Fragment header: drop fragmented IPv6 traffic rather than misroute.
                return null
            }
            val hdrLen = if (nextHeader == 51) 12 else ((raw[offset + 1].toInt() and 0xFF) + 1) * 8
            if (offset + hdrLen > totalLen) return null
            nextHeader = raw[offset].toInt() and 0xFF
            offset += hdrLen
        }
        return IpPacket(6, nextHeader, src, dst, offset, totalLen - offset, totalLen, raw.copyOf(totalLen))
    }

    fun parseUdp(ip: IpPacket): UdpPacket? = parseUdp(ip.raw, ip.payloadOffset, ip.payloadLength)

    fun parseUdp(raw: ByteArray, offset: Int, available: Int): UdpPacket? {
        if (available < 8) return null
        val b = ByteBuffer.wrap(raw, offset, available)
        val srcPort = b.short.toInt() and 0xFFFF
        val dstPort = b.short.toInt() and 0xFFFF
        val len = b.short.toInt() and 0xFFFF
        val csum = b.short.toInt() and 0xFFFF
        if (len < 8 || len > available) return null
        return UdpPacket(srcPort, dstPort, len, csum, offset + 8, len - 8)
    }

    fun parseTcp(ip: IpPacket): TcpPacket? = parseTcp(ip.raw, ip.payloadOffset, ip.payloadLength)

    fun parseTcp(raw: ByteArray, offset: Int, available: Int): TcpPacket? {
        if (available < 20) return null
        val b = ByteBuffer.wrap(raw, offset, available)
        val srcPort = b.short.toInt() and 0xFFFF
        val dstPort = b.short.toInt() and 0xFFFF
        val seq = b.int.toLong() and 0xFFFFFFFFL
        val ack = b.int.toLong() and 0xFFFFFFFFL
        val dataOffsetFlags = b.short.toInt() and 0xFFFF
        val dataOffset = ((dataOffsetFlags ushr 12) and 0xF) * 4
        val flags = dataOffsetFlags and 0x3F
        val window = b.short.toInt() and 0xFFFF
        val csum = b.short.toInt() and 0xFFFF
        if (dataOffset < 20 || dataOffset > available) return null
        return TcpPacket(srcPort, dstPort, seq, ack, dataOffset, flags, window, csum, offset + dataOffset, available - dataOffset)
    }
}

object PacketBuilder {
    fun buildUdp(src: InetAddress, srcPort: Int, dst: InetAddress, dstPort: Int, payload: ByteArray): ByteArray =
        if (src.address.size == 16) buildIpv6Udp(src, srcPort, dst, dstPort, payload)
        else buildIpv4Udp(src, srcPort, dst, dstPort, payload)

    fun buildTcp(
        src: InetAddress, srcPort: Int, dst: InetAddress, dstPort: Int,
        seq: Long, ack: Long, flags: Int, window: Int,
        payload: ByteArray = ByteArray(0), options: ByteArray = ByteArray(0)
    ): ByteArray =
        if (src.address.size == 16) buildIpv6Tcp(src, srcPort, dst, dstPort, seq, ack, flags, window, payload, options)
        else buildIpv4Tcp(src, srcPort, dst, dstPort, seq, ack, flags, window, payload, options)

    fun buildIpv4Udp(src: InetAddress, srcPort: Int, dst: InetAddress, dstPort: Int, payload: ByteArray): ByteArray {
        val totalLen = 20 + 8 + payload.size
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(((4 shl 4) or 5).toByte())
        buf.put(0)
        buf.putShort(totalLen.toShort())
        buf.putShort(0)
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(17.toByte())
        buf.putShort(0)
        buf.put(src.address)
        buf.put(dst.address)
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putShort((8 + payload.size).toShort())
        buf.putShort(0)
        buf.put(payload)
        val out = buf.array()
        ByteBuffer.wrap(out).putShort(10, checksum(out, 0, 20).toShort())
        ByteBuffer.wrap(out).putShort(26, transportChecksum(src.address, dst.address, 17, out, 20, 8 + payload.size).toShort())
        return out
    }

    fun buildIpv4Tcp(
        src: InetAddress, srcPort: Int, dst: InetAddress, dstPort: Int,
        seq: Long, ack: Long, flags: Int, window: Int,
        payload: ByteArray = ByteArray(0), options: ByteArray = ByteArray(0)
    ): ByteArray {
        val tcpHeaderLen = 20 + options.size
        val totalLen = 20 + tcpHeaderLen + payload.size
        val buf = ByteBuffer.allocate(totalLen)
        buf.put(((4 shl 4) or 5).toByte())
        buf.put(0)
        buf.putShort(totalLen.toShort())
        buf.putShort(0)
        buf.putShort(0x4000.toShort())
        buf.put(64.toByte())
        buf.put(6.toByte())
        buf.putShort(0)
        buf.put(src.address)
        buf.put(dst.address)
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putInt(seq.toInt())
        buf.putInt(ack.toInt())
        buf.putShort(((((tcpHeaderLen / 4) shl 12) or (flags and 0x3F))).toShort())
        buf.putShort(window.toShort())
        buf.putShort(0)
        buf.putShort(0)
        if (options.isNotEmpty()) buf.put(options)
        if (payload.isNotEmpty()) buf.put(payload)
        val out = buf.array()
        ByteBuffer.wrap(out).putShort(10, checksum(out, 0, 20).toShort())
        ByteBuffer.wrap(out).putShort(36, transportChecksum(src.address, dst.address, 6, out, 20, tcpHeaderLen + payload.size).toShort())
        return out
    }

    fun buildIpv6Udp(src: InetAddress, srcPort: Int, dst: InetAddress, dstPort: Int, payload: ByteArray): ByteArray {
        val udpLen = 8 + payload.size
        val buf = ByteBuffer.allocate(40 + udpLen)
        buf.putInt(0x60000000) // version 6, traffic class/flow label 0
        buf.putShort(udpLen.toShort())
        buf.put(17.toByte())
        buf.put(64.toByte())
        buf.put(src.address)
        buf.put(dst.address)
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putShort(udpLen.toShort())
        buf.putShort(0)
        buf.put(payload)
        val out = buf.array()
        val csum = ipv6TransportChecksum(src.address, dst.address, 17, out, 40, udpLen)
        ByteBuffer.wrap(out).putShort(42, csum.toShort())
        return out
    }

    fun buildIpv6Tcp(
        src: InetAddress, srcPort: Int, dst: InetAddress, dstPort: Int,
        seq: Long, ack: Long, flags: Int, window: Int,
        payload: ByteArray = ByteArray(0), options: ByteArray = ByteArray(0)
    ): ByteArray {
        val tcpHeaderLen = 20 + options.size
        val tcpLen = tcpHeaderLen + payload.size
        val buf = ByteBuffer.allocate(40 + tcpLen)
        buf.putInt(0x60000000)
        buf.putShort(tcpLen.toShort())
        buf.put(6.toByte())
        buf.put(64.toByte())
        buf.put(src.address)
        buf.put(dst.address)
        buf.putShort(srcPort.toShort())
        buf.putShort(dstPort.toShort())
        buf.putInt(seq.toInt())
        buf.putInt(ack.toInt())
        buf.putShort(((((tcpHeaderLen / 4) shl 12) or (flags and 0x3F))).toShort())
        buf.putShort(window.toShort())
        buf.putShort(0)
        buf.putShort(0)
        if (options.isNotEmpty()) buf.put(options)
        if (payload.isNotEmpty()) buf.put(payload)
        val out = buf.array()
        val csum = ipv6TransportChecksum(src.address, dst.address, 6, out, 40, tcpLen)
        ByteBuffer.wrap(out).putShort(40 + 16, csum.toShort())
        return out
    }

    private fun checksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = accumulate(data, offset, length)
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }

    private fun accumulate(data: ByteArray, offset: Int, length: Int): Long {
        var sum = 0L
        var i = offset
        val end = offset + length
        while (i < end - 1) {
            sum += ((data[i].toInt() and 0xFF) shl 8) or (data[i + 1].toInt() and 0xFF)
            i += 2
        }
        if (i < end) sum += (data[i].toInt() and 0xFF) shl 8
        return sum
    }

    private fun transportChecksum(src: ByteArray, dst: ByteArray, proto: Int, packet: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        fun add(v: Int) { sum += v and 0xFFFF }
        add(((src[0].toInt() and 0xFF) shl 8) or (src[1].toInt() and 0xFF))
        add(((src[2].toInt() and 0xFF) shl 8) or (src[3].toInt() and 0xFF))
        add(((dst[0].toInt() and 0xFF) shl 8) or (dst[1].toInt() and 0xFF))
        add(((dst[2].toInt() and 0xFF) shl 8) or (dst[3].toInt() and 0xFF))
        add(proto)
        add(length)
        sum += accumulate(packet, offset, length)
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        val res = (sum.inv() and 0xFFFF).toInt()
        return if (res == 0) 0xFFFF else res
    }

    private fun ipv6TransportChecksum(src: ByteArray, dst: ByteArray, proto: Int, packet: ByteArray, offset: Int, length: Int): Int {
        var sum = accumulate(src, 0, 16) + accumulate(dst, 0, 16)
        fun add(v: Int) { sum += v and 0xFFFF }
        add(length)
        add(0)
        add(0)
        add(proto)
        sum += accumulate(packet, offset, length)
        while ((sum ushr 16) != 0L) sum = (sum and 0xFFFF) + (sum ushr 16)
        val res = (sum.inv() and 0xFFFF).toInt()
        return if (res == 0) 0xFFFF else res
    }
}
