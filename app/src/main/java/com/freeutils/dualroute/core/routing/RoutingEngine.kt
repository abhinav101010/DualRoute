package com.freeutils.dualroute.core.routing

import com.freeutils.dualroute.data.db.RoutingRuleEntity
import com.freeutils.dualroute.data.model.AppSettings
import com.freeutils.dualroute.data.model.FallbackPolicy
import com.freeutils.dualroute.data.model.MatchType
import com.freeutils.dualroute.data.model.NetworkType

data class RouteDecision(
    val network: NetworkType,
    val matchedRule: RoutingRuleEntity?,
    val reason: String,
    val shouldBlock: Boolean = false,
    /** Set when policy is RETRY_UNTIL_AVAILABLE and the desired network is currently absent. */
    val retryPreferred: NetworkType? = null
)

class RoutingEngine {
    @Volatile private var rules: List<RoutingRuleEntity> = emptyList()
    @Volatile private var settings: AppSettings = AppSettings()

    fun updateRules(newRules: List<RoutingRuleEntity>) {
        rules = newRules.filter { it.enabled }
    }

    fun updateSettings(newSettings: AppSettings) {
        settings = newSettings
    }

    fun decide(domain: String?, hasWifi: Boolean, hasMobile: Boolean): RouteDecision {
        val normalized = domain?.trim()?.lowercase()?.trimEnd('.')
        val matched = normalized?.let { matchRule(it) }
        val desired = matched?.networkType ?: settings.defaultNetwork

        if (normalized == null && settings.strictUnknown) {
            return RouteDecision(NetworkType.DEFAULT, null, "Unknown destination blocked by strict mode", shouldBlock = true)
        }

        val resolved = resolveAvailability(desired, hasWifi, hasMobile)
        if (resolved != null) {
            val reason = if (matched != null) "Matched ${matched.domain} (${matched.matchType.label})" else "Default network"
            return RouteDecision(resolved, matched, reason)
        }

        return when (settings.fallbackPolicy) {
            FallbackPolicy.BLOCK_CONNECTION -> RouteDecision(desired, matched, "${desired.label} unavailable; blocked by policy", shouldBlock = true)
            FallbackPolicy.RETRY_UNTIL_AVAILABLE -> RouteDecision(desired, matched, "${desired.label} unavailable; waiting for network", shouldBlock = true, retryPreferred = desired)
            FallbackPolicy.FALLBACK_TO_DEFAULT -> {
                val fallback = when (desired) {
                    NetworkType.WIFI -> if (hasMobile) NetworkType.MOBILE else null
                    NetworkType.MOBILE -> if (hasWifi) NetworkType.WIFI else null
                    NetworkType.DEFAULT -> when {
                        hasWifi -> NetworkType.WIFI
                        hasMobile -> NetworkType.MOBILE
                        else -> null
                    }
                }
                if (fallback != null) RouteDecision(fallback, matched, "${desired.label} unavailable; fallback to ${fallback.label}")
                else RouteDecision(desired, matched, "No network available", shouldBlock = true, retryPreferred = desired)
            }
        }
    }

    /** Precedence: exact > wildcard > domain+subdomains (most specific first) > default via decide(). */
    fun matchRule(domain: String): RoutingRuleEntity? {
        val d = domain.lowercase().trimEnd('.')
        var best: Pair<RoutingRuleEntity, Int>? = null
        for (rule in rules) {
            val score = score(rule, d) ?: continue
            val current = best
            if (current == null || score > current.second) best = rule to score
        }
        return best?.first
    }

    private fun score(rule: RoutingRuleEntity, domain: String): Int? {
        val rd = rule.domain.lowercase().trimEnd('.').removePrefix("*.")
        return when (rule.matchType) {
            MatchType.EXACT -> if (domain == rd) 10_000 + rd.length else null
            MatchType.WILDCARD -> if (domain.endsWith(".$rd")) 5_000 + rd.length * 10 else null
            MatchType.DOMAIN_AND_SUBDOMAINS -> when {
                domain == rd -> 1_000 + rd.length * 10 + 100
                domain.endsWith(".$rd") -> 1_000 + rd.length * 10
                else -> null
            }
        }
    }

    private fun resolveAvailability(desired: NetworkType, hasWifi: Boolean, hasMobile: Boolean): NetworkType? = when (desired) {
        NetworkType.WIFI -> if (hasWifi) NetworkType.WIFI else null
        NetworkType.MOBILE -> if (hasMobile) NetworkType.MOBILE else null
        NetworkType.DEFAULT -> when {
            hasWifi -> NetworkType.WIFI
            hasMobile -> NetworkType.MOBILE
            else -> null
        }
    }
}
