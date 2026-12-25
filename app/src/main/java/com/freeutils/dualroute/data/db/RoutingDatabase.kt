package com.freeutils.dualroute.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters

@Database(entities = [RoutingRuleEntity::class], version = 1, exportSchema = false)
@TypeConverters(Converters::class)
abstract class RoutingDatabase : RoomDatabase() {
    abstract fun routingRuleDao(): RoutingRuleDao

    companion object {
        @Volatile private var INSTANCE: RoutingDatabase? = null

        fun get(context: Context): RoutingDatabase = INSTANCE ?: synchronized(this) {
            INSTANCE ?: Room.databaseBuilder(
                context.applicationContext,
                RoutingDatabase::class.java,
                "dualroute.db"
            ).fallbackToDestructiveMigration(dropAllTables = true).build().also { INSTANCE = it }
        }
    }
}
