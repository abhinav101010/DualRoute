package com.freeutils.dualroute.core.sni

import java.nio.ByteBuffer

object SniParser {
    /**
     * Best-effort parse of SNI hostname from a TLS ClientHello record.
     * Returns null when packet is not a ClientHello or SNI is absent/malformed (e.g. ECH).
     */
    fun parseClientHelloSni(payload: ByteArray, offset: Int = 0, length: Int = payload.size - offset): String? {
        if (length < 43) return null
        val buf = ByteBuffer.wrap(payload, offset, length)
        val contentType = buf.get().toInt() and 0xFF
        if (contentType != 0x16) return null // Handshake
        if (buf.remaining() < 4) return null
        buf.short // legacy_record_version
        val recordLen = buf.short.toInt() and 0xFFFF
        if (recordLen < 40 || buf.remaining() < recordLen) return null
        val handshakeType = buf.get().toInt() and 0xFF
        if (handshakeType != 0x01) return null // ClientHello
        val hsLen = readUInt24(buf) ?: return null
        if (buf.remaining() < hsLen) return null
        buf.short // legacy_version
        if (buf.remaining() < 32) return null
        buf.position(buf.position() + 32) // random
        val sessionIdLen = (buf.get().toInt() and 0xFF)
        if (buf.remaining() < sessionIdLen) return null
        buf.position(buf.position() + sessionIdLen)
        if (buf.remaining() < 2) return null
        val cipherLen = buf.short.toInt() and 0xFFFF
        if (buf.remaining() < cipherLen) return null
        buf.position(buf.position() + cipherLen)
        if (buf.remaining() < 1) return null
        val compLen = buf.get().toInt() and 0xFF
        if (buf.remaining() < compLen) return null
        buf.position(buf.position() + compLen)
        if (buf.remaining() < 2) return null
        val extTotal = buf.short.toInt() and 0xFFFF
        if (buf.remaining() < extTotal) return null
        val end = buf.position() + extTotal
        while (buf.position() + 4 <= end) {
            val extType = buf.short.toInt() and 0xFFFF
            val extLen = buf.short.toInt() and 0xFFFF
            if (buf.remaining() < extLen || buf.position() + extLen > end) return null
            val extEnd = buf.position() + extLen
            if (extType == 0x0000) { // server_name
                if (buf.remaining() < 2) return null
                val listLen = buf.short.toInt() and 0xFFFF
                val listEnd = (buf.position() + listLen).coerceAtMost(extEnd)
                while (buf.position() + 3 <= listEnd) {
                    val nameType = buf.get().toInt() and 0xFF
                    val nameLen = buf.short.toInt() and 0xFFFF
                    if (buf.remaining() < nameLen || buf.position() + nameLen > listEnd) return null
                    val nameBytes = ByteArray(nameLen)
                    buf.get(nameBytes)
                    if (nameType == 0) {
                        val host = String(nameBytes, Charsets.US_ASCII).trim().lowercase().trimEnd('.')
                        return host.takeIf { it.contains('.') && host.all { c -> c.isLetterOrDigit() || c == '-' || c == '.' } }
                    }
                }
            }
            buf.position(extEnd)
        }
        return null
    }

    private fun readUInt24(buf: ByteBuffer): Int? {
        if (buf.remaining() < 3) return null
        val b1 = buf.get().toInt() and 0xFF
        val b2 = buf.get().toInt() and 0xFF
        val b3 = buf.get().toInt() and 0xFF
        return (b1 shl 16) or (b2 shl 8) or b3
    }
}
