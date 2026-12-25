package com.freeutils.dualroute.ui.screens

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.freeutils.dualroute.data.model.ClassificationSource
import com.freeutils.dualroute.data.model.FlowRecord
import com.freeutils.dualroute.data.model.FlowState
import com.freeutils.dualroute.ui.DualRouteViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun LiveConnectionsScreen(vm: DualRouteViewModel) {
    val flows by vm.flows.collectAsState()
    val running by vm.vpnRunning.collectAsState()
    val settings by vm.settings.collectAsState()

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Live connections", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
        Text(
            if (running) "Showing recent/active flows observed by the VPN." else "Start VPN to observe connections.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        if (!settings.connectionLogging) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Connection logging is off", style = MaterialTheme.typography.titleMedium)
                    Text("Routing still works. Enable connection logging in Settings to inspect flows.")
                }
            }
        } else if (flows.isEmpty()) {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No flows yet", style = MaterialTheme.typography.titleMedium)
                    Text("When apps make network connections, they will appear here with destination, selected network, and classification status.")
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(flows, key = { it.id + it.startedAt }) { flow -> FlowCard(flow) }
            }
        }
    }
}

@Composable
private fun FlowCard(flow: FlowRecord) {
    Card {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(flow.domain ?: "Unknown domain", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                StatusChip(flow.state)
            }
            Text("${flow.protocol}  ${flow.destinationIp}:${flow.destinationPort}", style = MaterialTheme.typography.bodyMedium)
            Text("Network: ${flow.selectedNetwork.label}", style = MaterialTheme.typography.bodySmall)
            Text("Classification: ${classificationLabel(flow.classification)}", style = MaterialTheme.typography.bodySmall)
            Text("Up ${formatBytes(flow.bytesUp)} / Down ${formatBytes(flow.bytesDown)}", style = MaterialTheme.typography.bodySmall)
            val time = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(flow.startedAt))
            Text("Started $time${flow.note?.let { " • $it" } ?: ""}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun StatusChip(state: FlowState) {
    val (label, color) = when (state) {
        FlowState.ACTIVE -> "Active" to MaterialTheme.colorScheme.primaryContainer
        FlowState.CONNECTING -> "Connecting" to MaterialTheme.colorScheme.secondaryContainer
        FlowState.CLOSED -> "Closed" to MaterialTheme.colorScheme.surfaceVariant
        FlowState.BLOCKED -> "Blocked" to MaterialTheme.colorScheme.errorContainer
        FlowState.ERROR -> "Error" to MaterialTheme.colorScheme.errorContainer
    }
    AssistChip(onClick = {}, label = { Text(label) }, colors = AssistChipDefaults.assistChipColors(containerColor = color))
}

private fun classificationLabel(source: ClassificationSource): String = when (source) {
    ClassificationSource.DNS -> "DNS (observed)"
    ClassificationSource.SNI -> "TLS SNI (observed)"
    ClassificationSource.CACHE -> "DNS cache"
    ClassificationSource.UNKNOWN -> "Unknown (default/strict policy applies)"
}
