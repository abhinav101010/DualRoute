package com.freeutils.dualroute

import android.Manifest
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.ListAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.freeutils.dualroute.core.vpn.DualRouteVpnService
import com.freeutils.dualroute.ui.DualRouteViewModel
import com.freeutils.dualroute.ui.screens.*
import com.freeutils.dualroute.ui.theme.DualRouteTheme

class MainActivity : ComponentActivity() {
    private val vm: DualRouteViewModel by viewModels()

    private val vpnPermissionLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            startVpnService()
        }
    }

    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        // Proceed regardless; notification is best-effort on supported devices.
        requestVpnThenStart()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            DualRouteTheme {
                DualRouteAppRoot(
                    vm = vm,
                    onStartVpn = { prepareAndStartVpn() },
                    onStopVpn = { stopVpnService() }
                )
            }
        }
    }

    private fun prepareAndStartVpn() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            // Ask notification permission first (non-blocking UX but better to request).
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            requestVpnThenStart()
        }
    }

    private fun requestVpnThenStart() {
        val prepare = VpnService.prepare(this)
        if (prepare != null) {
            vpnPermissionLauncher.launch(prepare)
        } else {
            startVpnService()
        }
    }

    private fun startVpnService() {
        val intent = Intent(this, DualRouteVpnService::class.java).setAction(DualRouteVpnService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun stopVpnService() {
        val intent = Intent(this, DualRouteVpnService::class.java).setAction(DualRouteVpnService.ACTION_STOP)
        startService(intent)
    }
}

private data class NavItem(val route: String, val label: String, val icon: ImageVector)

@Composable
fun DualRouteAppRoot(vm: DualRouteViewModel, onStartVpn: () -> Unit, onStopVpn: () -> Unit) {
    val navController = rememberNavController()
    val items = listOf(
        NavItem("dashboard", "Dashboard", Icons.Filled.Dashboard),
        NavItem("rules", "Rules", Icons.Filled.ListAlt),
        NavItem("connections", "Live", Icons.Filled.SwapHoriz),
        NavItem("settings", "Settings", Icons.Filled.Settings),
    )
    Scaffold(
        bottomBar = {
            NavigationBar {
                val navBackStackEntry by navController.currentBackStackEntryAsState()
                val currentRoute = navBackStackEntry?.destination?.route
                items.forEach { item ->
                    NavigationBarItem(
                        selected = currentRoute == item.route,
                        onClick = {
                            navController.navigate(item.route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(item.icon, contentDescription = item.label) },
                        label = { Text(item.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        NavHost(navController, startDestination = "dashboard", modifier = Modifier.padding(innerPadding)) {
            composable("dashboard") { DashboardScreen(vm, onStartVpn, onStopVpn) }
            composable("rules") {
                RulesScreen(vm, onAddRule = { navController.navigate("rule_edit?ruleId=0") }, onEditRule = { id -> navController.navigate("rule_edit?ruleId=$id") })
            }
            composable("connections") { LiveConnectionsScreen(vm) }
            composable("settings") { SettingsScreen(vm) }
            composable("rule_edit?ruleId={ruleId}") { backStack ->
                val ruleId = backStack.arguments?.getString("ruleId")?.toLongOrNull() ?: 0L
                AddEditRuleScreen(vm, ruleId = ruleId, onDone = { navController.popBackStack() })
            }
        }
    }
}
