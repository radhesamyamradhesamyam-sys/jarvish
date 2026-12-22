package com.example.brain

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(
    tableName = "knowledge",
    indices = [Index(value = ["hash"], unique = true), Index("topic")],
)
data class KnowledgeChunk(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val topic: String,
    val source: String,
    val text: String,
    val hash: String,
    val embedding: ByteArray,
    val createdAt: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is KnowledgeChunk) return false
        return id == other.id && hash == other.hash
    }

    override fun hashCode(): Int = hash.hashCode()
}

@Dao
interface KnowledgeDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(c: KnowledgeChunk): Long

    @Query(
        "SELECT id, topic, source, text, hash, embedding, createdAt " +
            "FROM knowledge ORDER BY id DESC LIMIT :limit",
    )
    suspend fun load(limit: Int): List<KnowledgeChunk>

    @Query("SELECT DISTINCT topic FROM knowledge ORDER BY topic")
    suspend fun topics(): List<String>

    @Query("SELECT DISTINCT topic FROM knowledge ORDER BY topic")
    fun observeTopics(): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM knowledge")
    suspend fun count(): Int

    @Query("SELECT COUNT(*) FROM knowledge")
    fun observeCount(): Flow<Int>

    @Query("DELETE FROM knowledge WHERE topic = :topic")
    suspend fun deleteTopic(topic: String)
}

@Database(entities = [KnowledgeChunk::class], version = 1, exportSchema = false)
abstract class KnowledgeDb : RoomDatabase() {
    abstract fun dao(): KnowledgeDao

    companion object {
        @Volatile
        private var INSTANCE: KnowledgeDb? = null

        fun getInstance(context: Context): KnowledgeDb {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    KnowledgeDb::class.java,
                    "jarvish_knowledge.db",
                )
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}
