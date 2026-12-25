package com.freeutils.dualroute

import com.freeutils.dualroute.core.routing.RoutingEngine
import com.freeutils.dualroute.data.db.RoutingRuleEntity
import com.freeutils.dualroute.data.model.*
import com.freeutils.dualroute.data.repo.RuleRepository
import org.junit.Assert.*
import org.junit.Test

class RoutingAndRulesTest {
    private fun rule(domain: String, type: MatchType, net: NetworkType, id: Long = domain.hashCode().toLong()) =
        RoutingRuleEntity(id, domain, type, net, true)

    @Test
    fun normalizesUrlsAndWildcards() {
        assertEquals("youtube.com", RuleRepository.normalizeDomain("  https://youtube.com/watch?v=x  "))
        assertEquals("example.com", RuleRepository.normalizeDomain("*.example.com"))
        assertEquals("api.example.com", RuleRepository.normalizeDomain("API.Example.COM."))
    }

    @Test
    fun validatesDomains() {
        assertNull(RuleRepository.validate(rule("youtube.com", MatchType.DOMAIN_AND_SUBDOMAINS, NetworkType.WIFI)))
        assertNull(RuleRepository.validate(rule("a-b.co.uk", MatchType.EXACT, NetworkType.MOBILE)))
        assertNotNull(RuleRepository.validate(rule("", MatchType.EXACT, NetworkType.WIFI)))
        assertNotNull(RuleRepository.validate(rule("https://example.com/path", MatchType.EXACT, NetworkType.WIFI)))
        assertNotNull(RuleRepository.validate(rule("localhost", MatchType.EXACT, NetworkType.WIFI)))
        assertNotNull(RuleRepository.validate(rule("bad domain.com", MatchType.EXACT, NetworkType.WIFI)))
        assertNotNull(RuleRepository.validate(rule("-bad.com", MatchType.EXACT, NetworkType.WIFI)))
    }

    @Test
    fun exactWildcardParentPrecedence() {
        val engine = RoutingEngine()
        engine.updateSettings(AppSettings(defaultNetwork = NetworkType.WIFI))
        engine.updateRules(listOf(
            rule("example.com", MatchType.DOMAIN_AND_SUBDOMAINS, NetworkType.MOBILE),
            rule("*.example.com", MatchType.WILDCARD, NetworkType.WIFI),
            rule("api.example.com", MatchType.EXACT, NetworkType.MOBILE)
        ))
        assertEquals(NetworkType.MOBILE, engine.decide("api.example.com", true, true).network)
        assertEquals(NetworkType.WIFI, engine.decide("www.example.com", true, true).network)
        assertEquals(NetworkType.WIFI, engine.decide("deep.sub.example.com", true, true).network)
        assertEquals(NetworkType.MOBILE, engine.decide("example.com", true, true).network)
        assertEquals(NetworkType.WIFI, engine.decide("unrelated.org", true, true).network)
    }

    @Test
    fun parentDomainMatchesSubdomains() {
        val engine = RoutingEngine()
        engine.updateRules(listOf(rule("example.com", MatchType.DOMAIN_AND_SUBDOMAINS, NetworkType.MOBILE)))
        assertEquals(NetworkType.MOBILE, engine.decide("example.com", true, true).network)
        assertEquals(NetworkType.MOBILE, engine.decide("a.b.example.com", true, true).network)
        assertEquals(NetworkType.WIFI, engine.decide("notexample.com", true, true).network)
    }

    @Test
    fun neverTreatsUnrelatedDomainsAsEqual() {
        val engine = RoutingEngine()
        engine.updateRules(listOf(rule("notexample.com", MatchType.EXACT, NetworkType.MOBILE)))
        assertEquals(NetworkType.WIFI, engine.decide("example.com", true, true).network)
        assertNull(engine.matchRule("example.com"))
    }

    @Test
    fun fallbackToDefaultNetwork() {
        val engine = RoutingEngine()
        engine.updateSettings(AppSettings(defaultNetwork = NetworkType.WIFI, fallbackPolicy = FallbackPolicy.FALLBACK_TO_DEFAULT))
        engine.updateRules(listOf(rule("instagram.com", MatchType.EXACT, NetworkType.MOBILE)))
        val d = engine.decide("instagram.com", hasWifi = true, hasMobile = false)
        assertEquals(NetworkType.WIFI, d.network)
        assertFalse(d.shouldBlock)
        assertTrue(d.reason.contains("fallback"))
    }

    @Test
    fun blockPolicyAndRetryPolicy() {
        val engine = RoutingEngine()
        engine.updateSettings(AppSettings(fallbackPolicy = FallbackPolicy.BLOCK_CONNECTION))
        engine.updateRules(listOf(rule("instagram.com", MatchType.EXACT, NetworkType.MOBILE)))
        val blocked = engine.decide("instagram.com", true, false)
        assertTrue(blocked.shouldBlock)
        assertNull(blocked.retryPreferred)

        engine.updateSettings(AppSettings(fallbackPolicy = FallbackPolicy.RETRY_UNTIL_AVAILABLE))
        val retry = engine.decide("instagram.com", true, false)
        assertTrue(retry.shouldBlock)
        assertEquals(NetworkType.MOBILE, retry.retryPreferred)
    }

    @Test
    fun strictUnknownBlocksUnidentifiedFlows() {
        val engine = RoutingEngine()
        engine.updateSettings(AppSettings(strictUnknown = true, defaultNetwork = NetworkType.WIFI))
        assertTrue(engine.decide(null, true, true).shouldBlock)
        assertFalse(engine.decide("youtube.com", true, true).shouldBlock)
    }

    @Test
    fun disabledRulesAreIgnored() {
        val engine = RoutingEngine()
        engine.updateRules(listOf(rule("youtube.com", MatchType.EXACT, NetworkType.MOBILE).copy(enabled = false)))
        assertEquals(NetworkType.WIFI, engine.decide("youtube.com", true, true).network)
    }
}
