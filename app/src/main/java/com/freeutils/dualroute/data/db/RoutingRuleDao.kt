package com.freeutils.dualroute.data.db

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface RoutingRuleDao {
    @Query("SELECT * FROM routing_rules ORDER BY enabled DESC, updatedAt DESC")
    fun observeAll(): Flow<List<RoutingRuleEntity>>

    @Query("SELECT * FROM routing_rules WHERE enabled = 1 ORDER BY updatedAt DESC")
    suspend fun getEnabled(): List<RoutingRuleEntity>

    @Query("SELECT * FROM routing_rules WHERE id = :id")
    suspend fun getById(id: Long): RoutingRuleEntity?

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(rule: RoutingRuleEntity): Long

    @Update
    suspend fun update(rule: RoutingRuleEntity)

    @Query("DELETE FROM routing_rules WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE routing_rules SET enabled = :enabled, updatedAt = :updatedAt WHERE id = :id")
    suspend fun setEnabled(id: Long, enabled: Boolean, updatedAt: Long = System.currentTimeMillis())

    @Query("SELECT COUNT(*) FROM routing_rules WHERE domain = :domain AND matchType = :matchType AND (:id IS NULL OR id != :id)")
    suspend fun countConflict(domain: String, matchType: String, id: Long?): Int
}
