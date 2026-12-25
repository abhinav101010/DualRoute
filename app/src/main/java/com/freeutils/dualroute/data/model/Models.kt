package com.freeutils.dualroute.data.model

enum class NetworkType(val label: String) {
    WIFI("Wi-Fi"),
    MOBILE("Mobile Data"),
    DEFAULT("Default")
}

enum class MatchType(val label: String) {
    EXACT("Exact"),
    DOMAIN_AND_SUBDOMAINS("Domain + subdomains"),
    WILDCARD("Wildcard")
}

enum class FallbackPolicy(val label: String) {
    FALLBACK_TO_DEFAULT("Fallback to default network"),
    BLOCK_CONNECTION("Block connection"),
    RETRY_UNTIL_AVAILABLE("Retry until available")
}

enum class RuleStatus { ACTIVE, DISABLED }

enum class FlowState { CONNECTING, ACTIVE, CLOSED, BLOCKED, ERROR }

enum class ClassificationSource { DNS, SNI, CACHE, UNKNOWN }

data class NetworkSnapshot(
    val wifiAvailable: Boolean = false,
    val cellularAvailable: Boolean = false,
    val wifiName: String? = null,
    val cellularName: String? = null,
    val defaultNetworkType: NetworkType = NetworkType.DEFAULT
)

data class FlowRecord(
    val id: String,
    val protocol: String,
    val destinationIp: String,
    val destinationPort: Int,
    val domain: String?,
    val selectedNetwork: NetworkType,
    val state: FlowState,
    val bytesUp: Long = 0,
    val bytesDown: Long = 0,
    val classification: ClassificationSource = ClassificationSource.UNKNOWN,
    val startedAt: Long = System.currentTimeMillis(),
    val note: String? = null
)

data class VpnStats(
    val activeConnections: Int = 0,
    val wifiBytes: Long = 0,
    val mobileBytes: Long = 0,
    val totalConnections: Long = 0,
    val dnsCacheEntries: Int = 0
)

enum class DnsProvider(val label: String) {
    SYSTEM("Network-provided DNS"),
    CLOUDFLARE("Cloudflare (1.1.1.1)"),
    GOOGLE("Google (8.8.8.8)")
}

data class AppSettings(
    val defaultNetwork: NetworkType = NetworkType.WIFI,
    val fallbackPolicy: FallbackPolicy = FallbackPolicy.FALLBACK_TO_DEFAULT,
    val strictUnknown: Boolean = false,
    val ipv6Enabled: Boolean = true,
    val connectionLogging: Boolean = true,
    val dnsLogEnabled: Boolean = false,
    val dnsProvider: DnsProvider = DnsProvider.CLOUDFLARE
)
