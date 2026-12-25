package com.freeutils.dualroute.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.freeutils.dualroute.data.model.DnsProvider
import com.freeutils.dualroute.data.model.FallbackPolicy
import com.freeutils.dualroute.data.model.NetworkType
import com.freeutils.dualroute.ui.DualRouteViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(vm: DualRouteViewModel) {
    val s by vm.settings.collectAsState()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Settings", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Routing", style = MaterialTheme.typography.titleMedium)
                OptionDropdown("Default network", s.defaultNetwork.label, listOf("Wi-Fi" to NetworkType.WIFI, "Mobile Data" to NetworkType.MOBILE)) { vm.setDefaultNetwork(it) }
                OptionDropdown("Fallback policy", s.fallbackPolicy.label, FallbackPolicy.entries.map { it.label to it }) { vm.setFallbackPolicy(it) }
                SwitchRow("Strict unknown traffic", "Block flows whose domain cannot be identified (DNS/DoH/ECH may hide domains).", s.strictUnknown) { vm.setStrictUnknown(it) }
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("DNS & Protocols", style = MaterialTheme.typography.titleMedium)
                OptionDropdown("DNS resolver", s.dnsProvider.label, DnsProvider.entries.map { it.label to it }) { vm.setDnsProvider(it) }
                SwitchRow("Forward IPv6 traffic", "When off, IPv6 is dropped inside the VPN (fail-closed, never bypasses routing). Restart VPN after changing DNS resolver.", s.ipv6Enabled) { vm.setIpv6Enabled(it) }
                SwitchRow("Connection logging", "Show connection metadata locally in Live Connections.", s.connectionLogging) { vm.setConnectionLogging(it) }
                SwitchRow("DNS debug logging", "Include DNS query names in local diagnostics (off by default).", s.dnsLogEnabled) { vm.setDnsLogEnabled(it) }
                Text("Apps using private DNS/DoT/DoH may bypass ordinary DNS interception; TLS SNI or the default/strict policy applies.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedButton(onClick = { vm.clearDiagnosticLogs() }, modifier = Modifier.fillMaxWidth()) { Text("Clear local connection log") }
            }
        }

        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Battery optimization", style = MaterialTheme.typography.titleMedium)
                Text("DualRoute runs as a foreground service with a persistent notification. For reliable background routing, disable battery optimization for DualRoute in Android Settings > Apps > DualRoute > Battery.")
                Text("No traffic logs or rules are sent off-device. Clear app data to remove local rules and logs.")
                Text("Limitations: exact HTTPS URL paths are never visible without TLS interception (not used). Domain routing depends on DNS/SNI visibility. Some OEMs restrict simultaneous Wi-Fi + cellular data.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> OptionDropdown(label: String, selected: String, options: List<Pair<String, T>>, onSelect: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected,
            onValueChange = {},
            readOnly = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier.menuAnchor().fillMaxWidth()
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (text, value) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(value); expanded = false })
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, desc: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            Text(desc, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
