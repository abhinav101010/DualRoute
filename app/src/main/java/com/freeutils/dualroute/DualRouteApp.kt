package com.freeutils.dualroute

import android.app.Application
import com.freeutils.dualroute.data.db.RoutingDatabase
import com.freeutils.dualroute.data.repo.RuleRepository
import com.freeutils.dualroute.data.repo.SettingsRepository

class DualRouteApp : Application() {
    val database: RoutingDatabase by lazy { RoutingDatabase.get(this) }
    val ruleRepository: RuleRepository by lazy { RuleRepository(database.routingRuleDao()) }
    val settingsRepository: SettingsRepository by lazy { SettingsRepository(this) }
}
