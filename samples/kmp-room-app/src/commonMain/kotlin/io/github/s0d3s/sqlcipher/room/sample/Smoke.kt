package io.github.s0d3s.sqlcipher.room.sample

import androidx.room3.RoomDatabase
import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLiteException
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherDatabaseFactory
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherSQLiteDriver
import kotlinx.coroutines.flow.first

private const val ORIGINAL = "room-fixture-\u03bb"
private const val ROTATED = "room-rotated-\u00e9"

internal suspend fun verifyRoom(
    path: String,
    builder: (String) -> RoomDatabase.Builder<NotesDatabase>
) {
    suspend fun run(
        file: String,
        passphrase: String,
        create: Boolean = false,
        block: suspend (NotesDatabase) -> Unit
    ) {
        val bytes = passphrase.encodeToByteArray()
        SqlCipherSQLiteDriver(bytes, createIfMissing = create).use { driver ->
            bytes.fill(0)
            val db = buildDatabase(builder(file), driver)
            try {
                block(db)
            } finally {
                db.close()
            }
        }
    }

    val saved = Note(1, "encrypted-\uD83D\uDE00", "updated")
    run(path, ORIGINAL, create = true) { db ->
        val dao = db.notes()
        db.withWriteTransaction {
            dao.insert(saved.copy(body = null))
            check(dao.update(saved.id, saved.body!!) == 1)
            dao.insert(Note(2, "temporary", null))
            check(dao.delete(2) == 1)
        }
        db.withWriteTransaction<Unit> {
            dao.delete(saved.id)
            rollback(Unit)
        }
        check(dao.all() == listOf(saved))
        check(dao.observe(saved.id).first() == saved)
    }
    SqlCipherDatabaseFactory.open(path, ORIGINAL).use {
        check(it.querySingleColumn("PRAGMA cipher_status").single() == "1")
        check(it.querySingleColumn("SELECT title FROM notes").single() == saved.title)
    }
    SqlCipherDatabaseFactory.rekey(path, ORIGINAL, ROTATED)
    try {
        run(path, ORIGINAL, create = true) { it.notes().all() }
        error("Room accepted the old passphrase")
    } catch (_: SQLiteException) {
        // Room opens lazily, so the first DAO call must be inside this check.
    }
    run(path, ROTATED) { check(it.notes().all() == listOf(saved)) }

    val legacy = "$path.v1"
    SqlCipherDatabaseFactory.create(legacy, ORIGINAL).use {
        it.execute("CREATE TABLE notes(id INTEGER NOT NULL PRIMARY KEY, title TEXT NOT NULL)")
        it.execute("INSERT INTO notes VALUES(1, ?)", saved.title)
        it.execute("PRAGMA user_version = 1")
    }
    run(legacy, ORIGINAL) { check(it.notes().all() == listOf(saved.copy(body = null))) }
}
