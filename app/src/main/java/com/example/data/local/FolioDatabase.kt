package com.example.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "local_books")
data class LocalBookEntity(
    @PrimaryKey val id: String,
    val title: String,
    val authorsCsv: String,
    val series: String = "",
    val seriesIndex: Double? = null,
    val isbn: String = "",
    val publisher: String = "",
    val language: String = "en",
    val description: String = "",
    val tagsCsv: String = "",
    val shelf: String = "All Books",
    val rating: Int = 0,
    val format: String = "EPUB",
    val coverUrl: String? = null,
    val localCoverPath: String? = null,
    val localEpubPath: String? = null,
    val localFileHash: String? = null,
    val wordCount: Int = 0,
    val chapterCount: Int = 0,
    val readingProgress: Double = 0.0,
    val lastEditedSummary: String? = null,
    val opdsSourceUrl: String? = null,
    val syncedToCloud: Boolean = false,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_plugins")
data class LocalPluginEntity(
    @PrimaryKey val id: String,
    val pluginKey: String,
    val name: String,
    val category: String,
    val enabled: Boolean,
    val customRecipe: Boolean,
    val description: String,
    val recipeJson: String? = null,
    val settingsJson: String = "{}",
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Entity(tableName = "local_opds_connections")
data class LocalOpdsEntity(
    @PrimaryKey val id: String,
    val name: String,
    val serverUrl: String,
    val requiresAuth: Boolean = false,
    val bookCountHint: Int = 0,
    val lastSyncedMillis: Long? = null,
    val updatedAtMillis: Long = System.currentTimeMillis()
)

@Dao
interface LocalBookDao {
    @Query("SELECT * FROM local_books ORDER BY updatedAtMillis DESC")
    fun observeAllBooks(): Flow<List<LocalBookEntity>>

    @Query("SELECT * FROM local_books WHERE id = :id LIMIT 1")
    suspend fun getBookById(id: String): LocalBookEntity?

    @Query("SELECT * FROM local_books")
    suspend fun getAllBooksOnce(): List<LocalBookEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBook(book: LocalBookEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(books: List<LocalBookEntity>)

    @Query("DELETE FROM local_books WHERE id = :id")
    suspend fun deleteBookById(id: String)
}

@Dao
interface LocalPluginDao {
    @Query("SELECT * FROM local_plugins ORDER BY customRecipe ASC, name ASC")
    fun observeAllPlugins(): Flow<List<LocalPluginEntity>>

    @Query("SELECT * FROM local_plugins")
    suspend fun getAllPluginsOnce(): List<LocalPluginEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlugin(plugin: LocalPluginEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(plugins: List<LocalPluginEntity>)

    @Query("DELETE FROM local_plugins WHERE id = :id")
    suspend fun deletePluginById(id: String)
}

@Dao
interface LocalOpdsDao {
    @Query("SELECT * FROM local_opds_connections ORDER BY name ASC")
    fun observeAllConnections(): Flow<List<LocalOpdsEntity>>

    @Query("SELECT * FROM local_opds_connections WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): LocalOpdsEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConnection(connection: LocalOpdsEntity)

    @Query("DELETE FROM local_opds_connections WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Database(
    entities = [LocalBookEntity::class, LocalPluginEntity::class, LocalOpdsEntity::class],
    version = 1,
    exportSchema = false
)
abstract class FolioDatabase : RoomDatabase() {
    abstract fun bookDao(): LocalBookDao
    abstract fun pluginDao(): LocalPluginDao
    abstract fun opdsDao(): LocalOpdsDao

    companion object {
        @Volatile
        private var INSTANCE: FolioDatabase? = null

        fun getInstance(context: Context): FolioDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    FolioDatabase::class.java,
                    "folio_studio_local.db"
                ).fallbackToDestructiveMigration(dropAllTables = true).build().also {
                    INSTANCE = it
                }
            }
        }
    }
}
