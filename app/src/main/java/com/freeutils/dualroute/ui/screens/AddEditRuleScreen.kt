package com.freeutils.dualroute.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.freeutils.dualroute.data.model.MatchType
import com.freeutils.dualroute.data.model.NetworkType
import com.freeutils.dualroute.ui.DualRouteViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddEditRuleScreen(vm: DualRouteViewModel, ruleId: Long, onDone: () -> Unit) {
    val rules by vm.rules.collectAsState()
    val existing = rules.firstOrNull { it.id == ruleId }

    var domain by remember(existing?.id) { mutableStateOf(existing?.domain ?: "") }
    var matchType by remember(existing?.id) { mutableStateOf(existing?.matchType ?: MatchType.DOMAIN_AND_SUBDOMAINS) }
    var networkType by remember(existing?.id) { mutableStateOf(existing?.networkType ?: NetworkType.WIFI) }
    var enabled by remember(existing?.id) { mutableStateOf(existing?.enabled ?: true) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(if (ruleId == 0L) "Add routing rule" else "Edit routing rule", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)

        OutlinedTextField(
            value = domain,
            onValueChange = { domain = it; error = null },
            label = { Text("Domain or hostname") },
            placeholder = { Text("youtube.com") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            supportingText = { Text("Hostname only. No https:// and no path.") }
        )

        Text("Match mode", style = MaterialTheme.typography.titleSmall)
        MatchType.entries.forEach { type ->
            RowOption(label = type.label, selected = matchType == type, onClick = { matchType = type })
        }

        Text("Route through", style = MaterialTheme.typography.titleSmall)
        listOf(NetworkType.WIFI to "Wi-Fi", NetworkType.MOBILE to "Mobile Data").forEach { (type, label) ->
            RowOption(label = label, selected = networkType == type, onClick = { networkType = type })
        }

        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Column(Modifier.weight(1f)) {
                Text("Rule enabled", style = MaterialTheme.typography.titleSmall)
                Text("Disabled rules are kept but not applied.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = enabled, onCheckedChange = { enabled = it })
        }

        if (error != null) {
            Text(error!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
        }

        Button(
            onClick = {
                saving = true
                vm.saveRule(ruleId.takeIf { it != 0L }, domain, matchType, networkType, enabled) { result ->
                    saving = false
                    result.onSuccess { onDone() }.onFailure { error = it.message ?: "Could not save rule" }
                }
            },
            enabled = !saving,
            modifier = Modifier.fillMaxWidth()
        ) { Text(if (saving) "Saving..." else "Save rule") }

        OutlinedButton(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
    }
}

@Composable
private fun RowOption(label: String, selected: Boolean, onClick: () -> Unit) {
    Card(onClick = onClick, colors = CardDefaults.cardColors(containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            RadioButton(selected = selected, onClick = onClick)
        }
    }
}
