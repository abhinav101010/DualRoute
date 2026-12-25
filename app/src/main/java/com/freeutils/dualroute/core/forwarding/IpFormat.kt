package com.freeutils.dualroute.core.forwarding

import java.net.InetAddress

/** Canonical RFC-5952-like IPv6 formatting so DNS cache keys match TUN packet addresses. */
object IpFormat {
    fun format(address: InetAddress): String = format(address.address)

    fun format(bytes: ByteArray): String {
        if (bytes.size == 4) {
            return "${bytes[0].toInt() and 0xFF}.${bytes[1].toInt() and 0xFF}.${bytes[2].toInt() and 0xFF}.${bytes[3].toInt() and 0xFF}"
        }
        if (bytes.size != 16) return InetAddress.getByAddress(bytes).hostAddress ?: ""
        val groups = IntArray(8) { i -> ((bytes[i * 2].toInt() and 0xFF) shl 8) or (bytes[i * 2 + 1].toInt() and 0xFF) }
        var bestStart = -1
        var bestLen = 0
        var i = 0
        while (i < 8) {
            if (groups[i] == 0) {
                val start = i
                while (i < 8 && groups[i] == 0) i++
                val len = i - start
                if (len > bestLen) { bestLen = len; bestStart = start }
            } else i++
        }
        if (bestLen < 2) return groups.joinToString(":") { it.toString(16) }
        val left = (0 until bestStart).joinToString(":") { groups[it].toString(16) }
        val right = (bestStart + bestLen until 8).joinToString(":") { groups[it].toString(16) }
        return "$left::$right"
    }
}
