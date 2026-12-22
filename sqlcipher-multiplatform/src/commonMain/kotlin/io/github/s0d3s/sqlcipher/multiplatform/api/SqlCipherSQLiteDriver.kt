package io.github.s0d3s.sqlcipher.multiplatform.api

import androidx.sqlite.SQLiteDriver

/**
 * AndroidX SQLite driver for encrypted files. Each connection verifies the database before use.
 * [createIfMissing] permits creating a new file, never replacing an existing or unreadable one.
 * Close the database first, then close this driver to erase its private copy of [passphrase].
 */
expect class SqlCipherSQLiteDriver(
    passphrase: ByteArray,
    createIfMissing: Boolean = false
) : SQLiteDriver, AutoCloseable {
    override fun close()
}
