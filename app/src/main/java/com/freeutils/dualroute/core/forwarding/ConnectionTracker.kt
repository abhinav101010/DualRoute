package com.freeutils.dualroute.core.forwarding

import com.freeutils.dualroute.data.model.ClassificationSource
import com.freeutils.dualroute.data.model.FlowRecord
import com.freeutils.dualroute.data.model.FlowState
import com.freeutils.dualroute.data.model.NetworkType
import com.freeutils.dualroute.data.model.VpnStats
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

class ConnectionTracker {
    private val flows = ConcurrentHashMap<String, FlowRecord>()
    private val _flowList = MutableStateFlow<List<FlowRecord>>(emptyList())
    val flowList: StateFlow<List<FlowRecord>> = _flowList

    private val _stats = MutableStateFlow(VpnStats())
    val stats: StateFlow<VpnStats> = _stats

    private val totalConnections = AtomicLong(0)
    private val wifiBytes = AtomicLong(0)
    private val mobileBytes = AtomicLong(0)

    fun upsert(record: FlowRecord) {
        flows[record.id] = record
        publish()
    }

    fun update(id: String, transform: (FlowRecord) -> FlowRecord) {
        val existing = flows[id] ?: return
        flows[id] = transform(existing)
        publish()
    }

    fun remove(id: String) {
        flows.remove(id)
        publish()
    }

    fun markNew() {
        totalConnections.incrementAndGet()
        publishStats()
    }

    fun addBytes(network: NetworkType, up: Long = 0, down: Long = 0) {
        val delta = (up + down).coerceAtLeast(0)
        when (network) {
            NetworkType.WIFI -> wifiBytes.addAndGet(delta)
            NetworkType.MOBILE -> mobileBytes.addAndGet(delta)
            NetworkType.DEFAULT -> {}
        }
        publishStats()
    }

    fun setDnsCacheEntries(count: Int) {
        _stats.update { it.copy(dnsCacheEntries = count) }
    }

    fun clearClosed() {
        val toRemove = flows.values.filter { it.state == FlowState.CLOSED || it.state == FlowState.ERROR || it.state == FlowState.BLOCKED }
            .sortedBy { it.startedAt }
            .dropLast(100)
            .map { it.id }
        toRemove.forEach { flows.remove(it) }
        publish()
    }

    fun snapshot(): List<FlowRecord> = _flowList.value

    private fun publish() {
        val list = flows.values.sortedByDescending { it.startedAt }.take(300)
        _flowList.value = list
        publishStats()
    }

    private fun publishStats() {
        val active = flows.values.count { it.state == FlowState.ACTIVE || it.state == FlowState.CONNECTING }
        _stats.update {
            it.copy(
                activeConnections = active,
                wifiBytes = wifiBytes.get(),
                mobileBytes = mobileBytes.get(),
                totalConnections = totalConnections.get()
            )
        }
    }

    companion object {
        fun flowId(proto: String, srcIp: String, srcPort: Int, dstIp: String, dstPort: Int): String =
            "$proto|$srcIp:$srcPort->$dstIp:$dstPort"
    }
}
