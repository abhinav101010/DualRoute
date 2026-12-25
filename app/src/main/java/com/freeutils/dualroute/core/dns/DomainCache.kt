package com.freeutils.dualroute.core.dns

import java.util.concurrent.ConcurrentHashMap

data class DomainCacheEntry(
    val domain: String,
    val ip: String,
    val recordType: Int,
    val expiresAtMs: Long,
    val source: String = "DNS"
) {
    fun isExpired(now: Long = System.currentTimeMillis()): Boolean = now >= expiresAtMs
}

class DomainCache {
    private val byIp = ConcurrentHashMap<String, DomainCacheEntry>()
    private val byDomain = ConcurrentHashMap<String, MutableSet<String>>()

    @Synchronized
    fun put(domain: String, ip: String, recordType: Int, ttlSeconds: Long, source: String = "DNS") {
        val cleanDomain = normalizeDomain(domain) ?: return
        val now = System.currentTimeMillis()
        val ttlMs = (ttlSeconds.coerceIn(10, 3600)) * 1000L
        val entry = DomainCacheEntry(cleanDomain, ip, recordType, now + ttlMs, source)
        val existing = byIp[ip]
        // Prefer a more specific/non-expired mapping; keep existing if it hasn't expired and new is generic.
        if (existing == null || existing.isExpired(now) || existing.domain.length <= cleanDomain.length) {
            byIp[ip] = entry
        }
        byDomain.getOrPut(cleanDomain) { linkedSetOf() }.add(ip)
        prune(now)
    }

    fun findDomain(ip: String): String? {
        val now = System.currentTimeMillis()
        val entry = byIp[ip] ?: return null
        if (entry.isExpired(now)) {
            removeIp(ip)
            return null
        }
        return entry.domain
    }

    fun findEntry(ip: String): DomainCacheEntry? {
        val entry = byIp[ip] ?: return null
        if (entry.isExpired()) { removeIp(ip); return null }
        return entry
    }

    @Synchronized
    fun prune(now: Long = System.currentTimeMillis()) {
        val expiredIps = byIp.entries.filter { it.value.isExpired(now) }.map { it.key }
        expiredIps.forEach { removeIp(it) }
        byDomain.entries.removeIf { (_, ips) -> ips.isEmpty() }
    }

    @Synchronized
    private fun removeIp(ip: String) {
        val entry = byIp.remove(ip) ?: return
        val ips = byDomain[entry.domain]
        ips?.remove(ip)
        if (ips.isNullOrEmpty()) byDomain.remove(entry.domain)
    }

    fun snapshot(): Map<String, String> = byIp.filterValues { !it.isExpired() }.mapValues { it.value.domain }

    fun size(): Int = byIp.count { !it.value.isExpired() }

    companion object {
        fun normalizeDomain(input: String?): String? {
            if (input.isNullOrBlank()) return null
            var d = input.trim().lowercase().trimEnd('.')
            if (d.isEmpty()) return null
            if (d.any { !it.isLetterOrDigit() && it != '-' && it != '.' }) return null
            if (!d.contains('.')) return null
            return d
        }
    }
}
