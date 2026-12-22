package io.github.s0d3s.sqlcipher.room.sample

import androidx.room3.ConstructedBy
import androidx.room3.Dao
import androidx.room3.Database
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.RoomDatabase
import androidx.room3.RoomDatabaseConstructor
import androidx.room3.migration.Migration
import androidx.sqlite.async.executeSQL
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherSQLiteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "notes")
data class Note(@PrimaryKey val id: Long, val title: String, val body: String?)

@Dao
interface NotesDao {
    @Insert suspend fun insert(note: Note)

    @Query("SELECT * FROM notes ORDER BY id")
    suspend fun all(): List<Note>

    @Query("SELECT * FROM notes WHERE id = :id")
    fun observe(id: Long): Flow<Note?>

    @Query("UPDATE notes SET body = :body WHERE id = :id")
    suspend fun update(id: Long, body: String): Int

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun delete(id: Long): Int
}

@Database(entities = [Note::class], version = 2, exportSchema = false)
@ConstructedBy(NotesConstructor::class)
abstract class NotesDatabase : RoomDatabase() {
    abstract fun notes(): NotesDao
}

@Suppress("KotlinNoActualForExpect")
expect object NotesConstructor : RoomDatabaseConstructor<NotesDatabase> {
    override fun initialize(): NotesDatabase
}

fun buildDatabase(builder: RoomDatabase.Builder<NotesDatabase>, driver: SqlCipherSQLiteDriver): NotesDatabase =
    builder.setDriver(driver)
        .setQueryCoroutineContext(Dispatchers.IO)
        .addMigrations(Migration(1, 2) { it.executeSQL("ALTER TABLE notes ADD COLUMN body TEXT") })
        .build()
