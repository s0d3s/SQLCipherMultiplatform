package io.github.s0d3s.sqlcipher.multiplatform.api

import android.content.Context
import android.database.Cursor
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.s0d3s.sqlcipher.internal.DatabaseFiles
import io.github.s0d3s.sqlcipher.internal.databaseIo
import io.github.s0d3s.sqlcipher.internal.validatePassphrase
import io.github.s0d3s.sqlcipher.internal.validateSql
import java.io.Closeable
import java.io.File
import java.sql.SQLException
import net.zetetic.database.DatabaseErrorHandler
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.driver.SQLCipherConnection

internal actual object PlatformDatabase {
    @Volatile private var application: Context? = null

    actual fun initialize(context: Any?) {
        require(context is Context) { "An Android context is required" }
        System.loadLibrary("sqlcipher")
        application = context.applicationContext
    }

    private fun file(path: String): File {
        val context = checkNotNull(application) { "Initialize SQLCipher with the application context first" }
        require(path.isNotBlank() && path != ":memory:" && '\u0000' !in path && !path.startsWith("file:"))
        val file = File(path)
        return (if (file.isAbsolute) file else context.getDatabasePath(path)).canonicalFile
    }

    actual fun connect(path: String, key: ByteArray, create: Boolean): SqlCipherDatabase = databaseIo {
        validatePassphrase(key)
        connectFile(file(path), key, create)
    }

    private fun connectFile(file: File, key: ByteArray, create: Boolean): AndroidDatabase {
        val lease = DatabaseFiles.acquire(file, create)
        return try {
            openVerified(file, key, create, lease)
        } catch (failure: Throwable) {
            lease.close()
            throw failure
        }
    }

    const val hasConnectionPool = true

    fun openSQLite(path: String, key: ByteArray, createIfMissing: Boolean): SQLiteConnection = databaseIo {
        validatePassphrase(key)
        val resolved = file(path)
        val owner = connectFile(resolved, key, createIfMissing && !resolved.exists())
        val adapter = SQLCipherConnection(owner.database)
        object : SQLiteConnection by adapter {
            override fun prepare(sql: String): SQLiteStatement = sqliteCall {
                // Room generates single CREATE TRIGGER statements with semicolons in the body.
                validateSql(sql)
                adapter.prepare(sql)
            }

            override fun close() = owner.close()
        }
    }

    private fun openVerified(file: File, key: ByteArray, create: Boolean, lease: Closeable? = null): AndroidDatabase {
        val bytes = key.copyOf()
        try {
            val database = SQLiteDatabase.openDatabase(
                file.path, bytes, null, SQLiteDatabase.OPEN_READWRITE,
                DatabaseErrorHandler { _, error -> throw error }, null
            )
            try {
                database.compileStatement("PRAGMA cipher_version").use { check(!it.simpleQueryForString().isNullOrBlank()) }
                database.compileStatement("PRAGMA cipher_status").use { check(it.simpleQueryForLong() == 1L) }
                if (create) database.execSQL("PRAGMA user_version = 0")
                database.compileStatement("SELECT count(*) FROM sqlite_master").use { it.simpleQueryForLong() }
                return AndroidDatabase(database, bytes, lease)
            } catch (failure: Throwable) {
                database.close()
                throw failure
            }
        } catch (failure: Throwable) {
            bytes.fill(0)
            throw failure
        }
    }

    actual fun rekey(path: String, oldKey: ByteArray, newKey: ByteArray) = databaseIo {
        validatePassphrase(oldKey)
        validatePassphrase(newKey)
        val file = file(path)
        DatabaseFiles.acquire(file, create = false, exclusive = true).use {
            val next = newKey.copyOf()
            try {
                openVerified(file, oldKey, false).use { it.database.changePassword(next) }
                try {
                    openVerified(file, newKey, false).close()
                } catch (cause: Exception) {
                    throw SQLException("Rotation outcome unverified; retain both passphrases", "08007", cause)
                }
            } finally {
                next.fill(0)
            }
        }
    }
}

/** Borrowed for adapters such as SQLDelight. Close the owning SqlCipherDatabase after the adapter. */
val SqlCipherDatabase.supportDatabase: SupportSQLiteDatabase
    get() = (this as AndroidDatabase).database

private class AndroidDatabase(
    val database: SQLiteDatabase,
    private val bytes: ByteArray,
    private val lease: Closeable?
) : SqlCipherDatabase {
    private var closed = false

    override fun execute(sql: String, vararg arguments: Any?) {
        validateSql(sql, android = true)
        val values = arguments.bindings()
        database.rawQuery(sql, *values).use {
            if (it.columnCount != 0) throw SQLException("Use query for SQL that returns columns")
        }
        database.execSQL(sql, values)
    }

    override fun query(sql: String, vararg arguments: Any?): List<SqlCipherRow> {
        validateSql(sql, android = true)
        return database.rawQuery(sql, *arguments.bindings()).use { cursor ->
            if (cursor.columnCount == 0) throw SQLException("Query requires a result set")
            buildList {
                while (cursor.moveToNext()) {
                    add(SqlCipherRow(List(cursor.columnCount) { i ->
                        when (cursor.getType(i)) {
                            Cursor.FIELD_TYPE_NULL -> null
                            Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                            Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i)
                            Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i)
                            else -> cursor.getString(i)
                        }
                    }))
                }
            }
        }
    }

    override fun <T> transaction(block: SqlCipherDatabase.() -> T): T {
        check(!database.inTransaction()) { "Nested transactions are not supported" }
        database.beginTransaction()
        return try {
            val result = block()
            database.setTransactionSuccessful()
            result
        } finally {
            database.endTransaction()
        }
    }

    @Synchronized
    override fun close() {
        if (closed) return
        closed = true
        try {
            if (database.isOpen) database.close()
        } finally {
            bytes.fill(0)
            lease?.close()
        }
    }
}
