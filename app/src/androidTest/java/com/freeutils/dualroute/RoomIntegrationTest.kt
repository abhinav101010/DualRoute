package com.freeutils.dualroute

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.freeutils.dualroute.data.db.RoutingDatabase
import com.freeutils.dualroute.data.db.RoutingRuleEntity
import com.freeutils.dualroute.data.model.MatchType
import com.freeutils.dualroute.data.model.NetworkType
import com.freeutils.dualroute.data.repo.RuleRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomIntegrationTest {
    @Test
    fun rulesPersistAndEnforceUniqueness() = runBlocking {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, RoutingDatabase::class.java).allowMainThreadQueries().build()
        val repo = RuleRepository(db.routingRuleDao())

        val id = repo.upsert(RoutingRuleEntity(0, "youtube.com", MatchType.DOMAIN_AND_SUBDOMAINS, NetworkType.WIFI)).getOrThrow()
        assertTrue(id > 0)
        val duplicate = repo.upsert(RoutingRuleEntity(0, "youtube.com", MatchType.DOMAIN_AND_SUBDOMAINS, NetworkType.MOBILE))
        assertTrue(duplicate.isFailure)

        val edit = repo.upsert(RoutingRuleEntity(id, "youtube.com", MatchType.DOMAIN_AND_SUBDOMAINS, NetworkType.MOBILE))
        assertTrue(edit.isSuccess)
        val loaded = repo.getById(id)!!
        assertEquals(NetworkType.MOBILE, loaded.networkType)

        repo.setEnabled(id, false)
        assertFalse(repo.getById(id)!!.enabled)
        assertEquals(0, repo.getEnabled().size)

        repo.delete(id)
        assertTrue(repo.rules.first().isEmpty())
        db.close()
    }
}
