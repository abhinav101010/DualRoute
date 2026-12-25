package com.freeutils.dualroute.data.repo

import com.freeutils.dualroute.data.db.RoutingRuleDao
import com.freeutils.dualroute.data.db.RoutingRuleEntity
import com.freeutils.dualroute.data.model.MatchType
import kotlinx.coroutines.flow.Flow

class RuleRepository(private val dao: RoutingRuleDao) {
    val rules: Flow<List<RoutingRuleEntity>> = dao.observeAll()

    suspend fun getEnabled(): List<RoutingRuleEntity> = dao.getEnabled()
    suspend fun getById(id: Long): RoutingRuleEntity? = dao.getById(id)

    suspend fun upsert(rule: RoutingRuleEntity): Result<Long> {
        val normalized = rule.copy(domain = normalizeDomain(rule.domain), updatedAt = System.currentTimeMillis())
        val err = validate(normalized)
        if (err != null) return Result.failure(IllegalArgumentException(err))
        val conflict = dao.countConflict(normalized.domain, normalized.matchType.name, normalized.id.takeIf { it != 0L })
        if (conflict > 0) return Result.failure(IllegalArgumentException("A rule for ${normalized.domain} (${normalized.matchType.label}) already exists"))
        return runCatching {
            if (normalized.id == 0L) dao.insert(normalized) else {
                dao.update(normalized)
                normalized.id
            }
        }
    }

    suspend fun delete(id: Long) = dao.deleteById(id)
    suspend fun setEnabled(id: Long, enabled: Boolean) = dao.setEnabled(id, enabled)

    companion object {
        fun normalizeDomain(input: String): String {
            var d = input.trim().lowercase()
            d = d.removePrefix("https://").removePrefix("http://")
            d = d.substringBefore('/').substringBefore('?').substringBefore('#')
            d = d.removePrefix("*.").trim('.')
            return d
        }

        fun validate(rule: RoutingRuleEntity): String? {
            val d = rule.domain.trim().lowercase()
            if (d.isBlank()) return "Domain is required"
            if (d.contains("://") || d.contains('/') || d.contains(' ')) return "Enter a hostname only (no URL path)"
            val host = d.removePrefix("*.")
            val label = Regex("^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$")
            val parts = host.split('.')
            if (parts.size < 2) return "Use a full hostname like example.com"
            if (parts.any { it.isBlank() || !label.matches(it) }) return "Domain contains invalid characters"
            if (rule.matchType == MatchType.WILDCARD && !d.startsWith("*.") && !host.contains('.')) return "Wildcard must target a domain"
            return null
        }
    }
}
