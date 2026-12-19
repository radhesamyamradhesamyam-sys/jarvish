package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [ConversationEntity::class, MessageEntity::class],
    version = 1,
    exportSchema = false,
)
abstract class JarvishDatabase : RoomDatabase() {
    abstract fun jarvishDao(): JarvishDao

    companion object {
        @Volatile
        private var INSTANCE: JarvishDatabase? = null

        fun getInstance(context: Context): JarvishDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    JarvishDatabase::class.java,
                    "jarvish_local.db",
                ).build().also { INSTANCE = it }
            }
        }
    }
}
