package com.freeutils.dualroute.core.dns

import com.freeutils.dualroute.core.forwarding.IpFormat
import java.nio.ByteBuffer

object DnsParser {
    const val TYPE_A = 1
    const val TYPE_AAAA = 28
    const val TYPE_CNAME = 5

    data class Question(val name: String, val type: Int, val clazz: Int)
    data class Answer(val name: String, val type: Int, val clazz: Int, val ttl: Long, val address: String?)
    data class DnsMessage(
        val id: Int,
        val isResponse: Boolean,
        val questions: List<Question>,
        val answers: List<Answer>
    )

    fun parse(packet: ByteArray, offset: Int = 0, length: Int = packet.size - offset): DnsMessage? {
        if (length < 12) return null
        val buf = ByteBuffer.wrap(packet, offset, length)
        val id = buf.short.toInt() and 0xFFFF
        val flags = buf.short.toInt() and 0xFFFF
        val qd = buf.short.toInt() and 0xFFFF
        val an = buf.short.toInt() and 0xFFFF
        val ns = buf.short.toInt() and 0xFFFF
        val ar = buf.short.toInt() and 0xFFFF
        val questions = ArrayList<Question>(qd)
        repeat(qd) {
            val name = readName(buf, offset, length) ?: return null
            if (buf.remaining() < 4) return null
            val type = buf.short.toInt() and 0xFFFF
            val clazz = buf.short.toInt() and 0xFFFF
            questions += Question(name, type, clazz)
        }
        val answers = ArrayList<Answer>(an + ns + ar)
        repeat(an + ns + ar) {
            val name = readName(buf, offset, length) ?: return null
            if (buf.remaining() < 10) return null
            val type = buf.short.toInt() and 0xFFFF
            val clazz = buf.short.toInt() and 0xFFFF
            val ttl = buf.int.toLong() and 0xFFFFFFFFL
            val rdLength = buf.short.toInt() and 0xFFFF
            if (buf.remaining() < rdLength) return null
            val rdataStart = buf.position()
            val addr = when (type) {
                TYPE_A -> if (rdLength == 4) readIp(buf, 4) else null
                TYPE_AAAA -> if (rdLength == 16) readIp(buf, 16) else null
                TYPE_CNAME -> {
                    val prevLimit = buf.limit()
                    buf.limit(rdataStart + rdLength)
                    val cname = readName(buf, offset, length)
                    buf.limit(prevLimit)
                    buf.position(rdataStart + rdLength)
                    cname
                }
                else -> { buf.position(rdataStart + rdLength); null }
            }
            if (type != TYPE_CNAME) buf.position(rdataStart + rdLength)
            answers += Answer(name, type, clazz, ttl, addr)
        }
        return DnsMessage(id, isResponse = (flags and 0x8000) != 0, questions = questions, answers = answers)
    }

    private fun readIp(buf: ByteBuffer, len: Int): String? {
        val bytes = ByteArray(len)
        buf.get(bytes)
        return IpFormat.format(bytes)
    }

    private fun readName(buf: ByteBuffer, msgOffset: Int, msgLen: Int): String? {
        val labels = ArrayList<String>()
        var jumped = false
        var jumpPos = -1
        var guard = 0
        while (buf.hasRemaining()) {
            if (++guard > 128) return null
            val b = buf.get().toInt() and 0xFF
            if (b == 0) break
            val pointer = b and 0xC0
            if (pointer == 0xC0) {
                if (!buf.hasRemaining()) return null
                val b2 = buf.get().toInt() and 0xFF
                val offset = ((b and 0x3F) shl 8) or b2
                if (offset < 0 || offset >= msgLen) return null
                if (!jumped) jumpPos = buf.position()
                buf.position(msgOffset + offset)
                jumped = true
                continue
            } else if (pointer != 0) {
                return null
            }
            if (buf.remaining() < b) return null
            val bytes = ByteArray(b)
            buf.get(bytes)
            labels += String(bytes, Charsets.US_ASCII)
        }
        if (jumped && jumpPos >= 0) buf.position(jumpPos)
        return labels.joinToString(".").lowercase()
    }
}
