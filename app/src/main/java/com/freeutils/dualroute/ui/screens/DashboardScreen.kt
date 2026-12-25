package com.freeutils.dualroute.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CellTower
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.freeutils.dualroute.data.model.NetworkType
import com.freeutils.dualroute.ui.DualRouteViewModel

@Composable
fun DashboardScreen(vm: DualRouteViewModel, onStartVpn: () -> Unit, onStopVpn: () -> Unit) {
    val snap by vm.networkSnapshot.collectAsState()
    val running by vm.vpnRunning.collectAsState()
    val status by vm.vpnStatus.collectAsState()
    val stats by vm.stats.collectAsState()

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Text("DualRoute", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Route each domain through Wi-Fi or mobile data.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)

        Card(colors = CardDefaults.cardColors(containerColor = if (running) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Filled.Shield, contentDescription = null)
                    Column(Modifier.weight(1f)) {
                        Text(if (running) "VPN active" else "VPN inactive", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(status, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Button(
                    onClick = { if (running) onStopVpn() else onStartVpn() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = if (running) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error) else ButtonDefaults.buttonColors()
                ) {
                    Text(if (running) "Stop routing" else "Start routing")
                }
                if (!running) {
                    Text("Android will ask for VPN permission. No external VPN server is used.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
            NetworkCard("Wi-Fi", snap.wifiAvailable, snap.wifiName ?: "Unavailable", Icons.Filled.Wifi, Modifier.weight(1f))
            NetworkCard("Mobile data", snap.cellularAvailable, snap.cellularName ?: "Unavailable", Icons.Filled.CellTower, Modifier.weight(1f))
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Routing status", style = MaterialTheme.typography.titleMedium)
                InfoRow("Default network", when (snap.defaultNetworkType) { NetworkType.WIFI -> "Wi-Fi"; NetworkType.MOBILE -> "Mobile"; else -> "None" })
                InfoRow("Active connections", stats.activeConnections.toString())
                InfoRow("Total seen", stats.totalConnections.toString())
                InfoRow("Wi-Fi bytes", formatBytes(stats.wifiBytes))
                InfoRow("Mobile bytes", formatBytes(stats.mobileBytes))
                InfoRow("DNS cache entries", stats.dnsCacheEntries.toString())
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Important limitations", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("• Domain routing depends on DNS/SNI visibility. DoH/ECH/IP-literal traffic may be classified as unknown.", style = MaterialTheme.typography.bodySmall)
                Text("• HTTPS content/URL paths are not inspected. Encryption is preserved.", style = MaterialTheme.typography.bodySmall)
                Text("• Some devices/OEMs restrict simultaneous Wi-Fi + cellular data.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun NetworkCard(title: String, available: Boolean, detail: String, icon: androidx.compose.ui.graphics.vector.ImageVector, modifier: Modifier = Modifier) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = if (available) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Icon(icon, contentDescription = null)
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(if (available) "Available" else "Not available", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.2f MB".format(mb)
    val gb = mb / 1024.0
    return "%.2f GB".format(gb)
}
