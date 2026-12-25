package com.freeutils.dualroute.data.repo

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.freeutils.dualroute.data.model.AppSettings
import com.freeutils.dualroute.data.model.DnsProvider
import com.freeutils.dualroute.data.model.FallbackPolicy
import com.freeutils.dualroute.data.model.NetworkType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

class SettingsRepository(private val context: Context) {
    private object Keys {
        val DEFAULT_NETWORK = stringPreferencesKey("default_network")
        val FALLBACK = stringPreferencesKey("fallback_policy")
        val STRICT_UNKNOWN = booleanPreferencesKey("strict_unknown")
        val IPV6 = booleanPreferencesKey("ipv6_enabled")
        val CONN_LOG = booleanPreferencesKey("connection_logging")
        val DNS_LOG = booleanPreferencesKey("dns_log_enabled")
        val DNS_PROVIDER = stringPreferencesKey("dns_provider")
    }

    val settings: Flow<AppSettings> = context.settingsDataStore.data.map { p ->
        AppSettings(
            defaultNetwork = p[Keys.DEFAULT_NETWORK]?.let { runCatching { NetworkType.valueOf(it) }.getOrNull() } ?: NetworkType.WIFI,
            fallbackPolicy = p[Keys.FALLBACK]?.let { runCatching { FallbackPolicy.valueOf(it) }.getOrNull() } ?: FallbackPolicy.FALLBACK_TO_DEFAULT,
            strictUnknown = p[Keys.STRICT_UNKNOWN] ?: false,
            ipv6Enabled = p[Keys.IPV6] ?: true,
            connectionLogging = p[Keys.CONN_LOG] ?: true,
            dnsLogEnabled = p[Keys.DNS_LOG] ?: false,
            dnsProvider = p[Keys.DNS_PROVIDER]?.let { runCatching { DnsProvider.valueOf(it) }.getOrNull() } ?: DnsProvider.CLOUDFLARE,
        )
    }

    suspend fun setDefaultNetwork(v: NetworkType) = context.settingsDataStore.edit { it[Keys.DEFAULT_NETWORK] = v.name }
    suspend fun setFallbackPolicy(v: FallbackPolicy) = context.settingsDataStore.edit { it[Keys.FALLBACK] = v.name }
    suspend fun setStrictUnknown(v: Boolean) = context.settingsDataStore.edit { it[Keys.STRICT_UNKNOWN] = v }
    suspend fun setIpv6Enabled(v: Boolean) = context.settingsDataStore.edit { it[Keys.IPV6] = v }
    suspend fun setConnectionLogging(v: Boolean) = context.settingsDataStore.edit { it[Keys.CONN_LOG] = v }
    suspend fun setDnsLogEnabled(v: Boolean) = context.settingsDataStore.edit { it[Keys.DNS_LOG] = v }
    suspend fun setDnsProvider(v: DnsProvider) = context.settingsDataStore.edit { it[Keys.DNS_PROVIDER] = v.name }
}
