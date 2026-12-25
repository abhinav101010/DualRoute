package com.freeutils.dualroute.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.freeutils.dualroute.DualRouteApp
import com.freeutils.dualroute.core.network.NetworkManager
import com.freeutils.dualroute.core.vpn.DualRouteVpnService
import com.freeutils.dualroute.data.db.RoutingRuleEntity
import com.freeutils.dualroute.data.model.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

class DualRouteViewModel(app: Application) : AndroidViewModel(app) {
    private val application = app as DualRouteApp
    private val ruleRepo = application.ruleRepository
    private val settingsRepo = application.settingsRepository

    val rules: StateFlow<List<RoutingRuleEntity>> = ruleRepo.rules
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val settings: StateFlow<AppSettings> = settingsRepo.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    private val localNetworkManager = NetworkManager(app.applicationContext)
    val networkSnapshot: StateFlow<NetworkSnapshot> = localNetworkManager.snapshot

    val vpnRunning: StateFlow<Boolean> = DualRouteVpnService.running
    val vpnStatus: StateFlow<String> = DualRouteVpnService.status

    val flows: StateFlow<List<FlowRecord>> = flow {
        while (true) {
            val value = if (DualRouteVpnService.isInitialized) DualRouteVpnService.connectionTracker.flowList.value else emptyList()
            emit(value)
            kotlinx.coroutines.delay(1000)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val stats: StateFlow<VpnStats> = flow {
        while (true) {
            val value = if (DualRouteVpnService.isInitialized) DualRouteVpnService.connectionTracker.stats.value else VpnStats()
            emit(value)
            kotlinx.coroutines.delay(1000)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), VpnStats())

    init {
        localNetworkManager.start()
    }

    override fun onCleared() {
        localNetworkManager.stop()
        super.onCleared()
    }

    fun refreshNetworks() = localNetworkManager.refresh()

    fun saveRule(existingId: Long?, domain: String, matchType: MatchType, networkType: NetworkType, enabled: Boolean, onDone: (Result<Long>) -> Unit) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val existing = existingId?.takeIf { it != 0L }?.let { ruleRepo.getById(it) }
            val entity = RoutingRuleEntity(
                id = existing?.id ?: 0L,
                domain = domain,
                matchType = matchType,
                networkType = networkType,
                enabled = enabled,
                createdAt = existing?.createdAt ?: now,
                updatedAt = now
            )
            onDone(ruleRepo.upsert(entity))
        }
    }

    fun deleteRule(id: Long) = viewModelScope.launch { ruleRepo.delete(id) }
    fun setRuleEnabled(id: Long, enabled: Boolean) = viewModelScope.launch { ruleRepo.setEnabled(id, enabled) }

    fun setDefaultNetwork(v: NetworkType) = viewModelScope.launch { settingsRepo.setDefaultNetwork(v) }
    fun setFallbackPolicy(v: FallbackPolicy) = viewModelScope.launch { settingsRepo.setFallbackPolicy(v) }
    fun setStrictUnknown(v: Boolean) = viewModelScope.launch { settingsRepo.setStrictUnknown(v) }
    fun setIpv6Enabled(v: Boolean) = viewModelScope.launch { settingsRepo.setIpv6Enabled(v) }
    fun setConnectionLogging(v: Boolean) = viewModelScope.launch { settingsRepo.setConnectionLogging(v) }
    fun setDnsLogEnabled(v: Boolean) = viewModelScope.launch { settingsRepo.setDnsLogEnabled(v) }
    fun setDnsProvider(v: DnsProvider) = viewModelScope.launch { settingsRepo.setDnsProvider(v) }
    fun clearDiagnosticLogs() = DualRouteVpnService.connectionTracker.clearClosed()
}
