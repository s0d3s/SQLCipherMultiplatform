package io.github.s0d3s.sqlcipher.multiplatform.api

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.throwSQLiteException
import java.sql.SQLException

actual class SqlCipherSQLiteDriver actual constructor(
    passphrase: ByteArray,
    private val createIfMissing: Boolean
) : SQLiteDriver, AutoCloseable {
    private var key: ByteArray? = passphrase.also {
        require(it.isNotEmpty()) { "A nonempty UTF-8 passphrase is required" }
    }.copyOf()

    override val hasConnectionPool: Boolean get() = PlatformDatabase.hasConnectionPool

    @Synchronized
    override fun open(fileName: String): SQLiteConnection = sqliteCall {
        val bytes = checkNotNull(key) { "SQLCipher driver is closed" }
        PlatformDatabase.openSQLite(fileName, bytes, createIfMissing)
    }

    @Synchronized
    actual override fun close() {
        key?.fill(0)
        key = null
    }
}

internal inline fun <T> sqliteCall(block: () -> T): T = try {
    block()
} catch (error: SQLException) {
    throwSQLiteException(if (error.errorCode != 0) error.errorCode else 1, error.message)
}
