package com.example.brain

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.PrimaryKey
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "chat_turns")
data class ChatTurn(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val role: String,
    val text: String,
    val ts: Long = System.currentTimeMillis(),
    val synced: Boolean = false,
)

@Entity(
    tableName = "memories",
    indices = [Index(value = ["hash"], unique = true)],
)
data class Memory(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val text: String,
    val hash: String,
    val category: String,
    val importance: Int,
    val createdAt: Long,
    val lastUsedAt: Long,
    val useCount: Int = 0,
    val synced: Boolean = false,
)

@Dao
interface JarvishMemoryDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMemory(m: Memory): Long

    @Query("SELECT * FROM memories ORDER BY importance DESC, lastUsedAt DESC LIMIT 400")
    suspend fun candidateMemories(): List<Memory>

    @Query("SELECT * FROM memories ORDER BY importance DESC, lastUsedAt DESC LIMIT 100")
    fun observeMemories(): Flow<List<Memory>>

    @Query("UPDATE memories SET useCount = useCount + 1, lastUsedAt = :now WHERE id IN (:ids)")
    suspend fun markUsed(ids: List<Long>, now: Long)

    @Query("SELECT COUNT(*) FROM memories")
    suspend fun memoryCount(): Int

    @Query("SELECT COUNT(*) FROM memories")
    fun observeMemoryCount(): Flow<Int>

    @Query(
        "DELETE FROM memories WHERE id IN (" +
            "SELECT id FROM memories WHERE importance < 5 " +
            "ORDER BY importance ASC, lastUsedAt ASC LIMIT :n" +
            ")",
    )
    suspend fun pruneMemories(n: Int)

    @Query("SELECT * FROM memories WHERE synced = 0 LIMIT 20")
    suspend fun unsyncedMemories(): List<Memory>

    @Query("UPDATE memories SET synced = 1 WHERE id = :id")
    suspend fun markMemorySynced(id: Long)

    @Insert
    suspend fun insertTurn(t: ChatTurn): Long

    @Query("SELECT * FROM (SELECT * FROM chat_turns ORDER BY id DESC LIMIT :n) ORDER BY id ASC")
    suspend fun recentTurns(n: Int): List<ChatTurn>

    @Query("SELECT COUNT(*) FROM chat_turns")
    suspend fun turnCount(): Int

    @Query("DELETE FROM chat_turns")
    suspend fun clearAllTurns()

    @Query("DELETE FROM chat_turns WHERE id NOT IN (SELECT id FROM chat_turns ORDER BY id DESC LIMIT :keep)")
    suspend fun trimTurns(keep: Int)

    @Query("SELECT * FROM chat_turns WHERE synced = 0 LIMIT 20")
    suspend fun unsyncedTurns(): List<ChatTurn>

    @Query("UPDATE chat_turns SET synced = 1 WHERE id = :id")
    suspend fun markTurnSynced(id: Long)
}

@Database(entities = [ChatTurn::class, Memory::class], version = 1, exportSchema = false)
abstract class JarvishDb : RoomDatabase() {
    abstract fun dao(): JarvishMemoryDao

    companion object {
        @Volatile
        private var INSTANCE: JarvishDb? = null

        fun getInstance(context: Context): JarvishDb {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    JarvishDb::class.java,
                    "jarvish.db",
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
