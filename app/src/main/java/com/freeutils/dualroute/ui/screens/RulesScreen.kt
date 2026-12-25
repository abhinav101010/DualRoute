package com.freeutils.dualroute.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.freeutils.dualroute.data.db.RoutingRuleEntity
import com.freeutils.dualroute.data.model.NetworkType
import com.freeutils.dualroute.ui.DualRouteViewModel

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RulesScreen(vm: DualRouteViewModel, onAddRule: () -> Unit, onEditRule: (Long) -> Unit) {
    val rules by vm.rules.collectAsState()
    var query by remember { mutableStateOf("") }
    val filtered = rules.filter { it.domain.contains(query.trim(), ignoreCase = true) }

    Scaffold(
        floatingActionButton = { FloatingActionButton(onClick = onAddRule) { Icon(Icons.Filled.Add, contentDescription = "Add rule") } }
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Routing rules", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            OutlinedTextField(value = query, onValueChange = { query = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Search domain") }, singleLine = true)
            if (filtered.isEmpty()) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("No rules yet", style = MaterialTheme.typography.titleMedium)
                        Text("Add a domain rule like youtube.com -> Wi-Fi or instagram.com -> Mobile Data.")
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(bottom = 80.dp)) {
                    items(filtered, key = { it.id }) { rule ->
                        RuleCard(rule = rule, onToggle = { vm.setRuleEnabled(rule.id, it) }, onEdit = { onEditRule(rule.id) }, onDelete = { vm.deleteRule(rule.id) })
                    }
                }
            }
        }
    }
}

@Composable
private fun RuleCard(rule: RoutingRuleEntity, onToggle: (Boolean) -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    Card {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(rule.domain, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(rule.matchType.label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = rule.enabled, onCheckedChange = onToggle)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = {}, label = { Text(if (rule.networkType == NetworkType.MOBILE) "Mobile Data" else "Wi-Fi") })
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onEdit) { Icon(Icons.Filled.Edit, contentDescription = "Edit") }
                IconButton(onClick = onDelete) { Icon(Icons.Filled.Delete, contentDescription = "Delete") }
            }
        }
    }
}
