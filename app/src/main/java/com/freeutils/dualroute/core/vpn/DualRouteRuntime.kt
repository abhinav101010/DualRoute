package com.freeutils.dualroute.core.vpn

import android.content.Context
import com.freeutils.dualroute.core.dns.DomainCache
import com.freeutils.dualroute.core.forwarding.ConnectionTracker
import com.freeutils.dualroute.core.network.NetworkManager
import com.freeutils.dualroute.core.routing.RoutingEngine
import com.freeutils.dualroute.data.db.RoutingDatabase
import com.freeutils.dualroute.data.model.AppSettings
import com.freeutils.dualroute.data.repo.RuleRepository
import com.freeutils.dualroute.data.repo.SettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first

/** Process-wide shared routing state (initialized lazily on first access). */
object DualRouteRuntime {
    lateinit var connectionTracker: ConnectionTracker
        private set
    lateinit var domainCache: DomainCache
        private set
    lateinit var routingEngine: RoutingEngine
        private set
    lateinit var networkManager: NetworkManager
        private set
    lateinit var ruleRepository: RuleRepository
        private set
    lateinit var settingsRepository: SettingsRepository
        private set

    @Volatile var initialized: Boolean = false
    @Volatile var currentSettings: AppSettings = AppSettings()
        private set

    @Synchronized
    fun init(context: Context) {
        if (initialized) return
        val app = context.applicationContext
        val db = RoutingDatabase.get(app)
        connectionTracker = ConnectionTracker()
        domainCache = DomainCache()
        routingEngine = RoutingEngine()
        networkManager = NetworkManager(app).also { it.start() }
        ruleRepository = RuleRepository(db.routingRuleDao())
        settingsRepository = SettingsRepository(app)
        initialized = true

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope.launch { ruleRepository.rules.collect { routingEngine.updateRules(it) } }
        scope.launch {
            settingsRepository.settings.collect {
                currentSettings = it
                routingEngine.updateSettings(it)
            }
        }
    }
}
