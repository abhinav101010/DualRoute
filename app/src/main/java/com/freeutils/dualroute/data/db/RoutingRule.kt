package com.freeutils.dualroute.data.db

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import com.freeutils.dualroute.data.model.MatchType
import com.freeutils.dualroute.data.model.NetworkType

@Entity(
    tableName = "routing_rules",
    indices = [Index(value = ["domain", "matchType"], unique = true)]
)
data class RoutingRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val domain: String,
    val matchType: MatchType,
    val networkType: NetworkType,
    val enabled: Boolean = true,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)
