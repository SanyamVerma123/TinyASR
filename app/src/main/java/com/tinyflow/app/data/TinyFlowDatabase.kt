package com.tinyflow.app.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Delete
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "dictations")
data class DictationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val createdAtMillis: Long,
    val durationSec: Int,
    val rawText: String,
    val refinedText: String,
    val styleName: String,
    val modelName: String,
    val languageCode: String = "en",
    val wordCount: Int = 0,
)

@Entity(tableName = "snippets")
data class SnippetEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val triggerPhrase: String,
    val expansion: String,
    val enabled: Boolean = true,
)

@Entity(tableName = "vocabulary")
data class VocabularyEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val term: String,
    val phoneticHint: String,
)

@Dao
interface DictationDao {
    @Query("SELECT * FROM dictations ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<DictationEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: DictationEntity): Long

    @Delete
    suspend fun delete(entry: DictationEntity)

    @Query("DELETE FROM dictations")
    suspend fun clearAll()
}

@Dao
interface LibraryDao {
    @Query("SELECT * FROM snippets ORDER BY id DESC")
    fun observeSnippets(): Flow<List<SnippetEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSnippet(snippet: SnippetEntity)

    @Delete
    suspend fun deleteSnippet(snippet: SnippetEntity)

    @Query("SELECT * FROM vocabulary ORDER BY id DESC")
    fun observeVocabulary(): Flow<List<VocabularyEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertTerm(term: VocabularyEntity)

    @Delete
    suspend fun deleteTerm(term: VocabularyEntity)
}

@Database(
    entities = [DictationEntity::class, SnippetEntity::class, VocabularyEntity::class],
    version = 2,
    exportSchema = false,
)
abstract class TinyFlowDatabase : RoomDatabase() {
    abstract fun dictationDao(): DictationDao
    abstract fun libraryDao(): LibraryDao

    companion object {
        @Volatile
        private var INSTANCE: TinyFlowDatabase? = null

        fun getInstance(context: Context): TinyFlowDatabase =
            INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    TinyFlowDatabase::class.java,
                    "tinyflow.db",
                )
                    .fallbackToDestructiveMigration()
                    .build()
                    .also { INSTANCE = it }
            }
    }
}
