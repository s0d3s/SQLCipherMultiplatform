package io.github.s0d3s.sqlcipher_multiplatform_jdbc

import io.github.s0d3s.sqlcipher.internal.DatabaseFiles
import io.github.s0d3s.sqlcipher.internal.databaseIo
import io.github.s0d3s.sqlcipher.internal.validatePassphrase
import java.io.File
import java.sql.Connection
import java.sql.Driver
import java.sql.DriverManager
import java.sql.DriverPropertyInfo
import java.sql.SQLException
import java.sql.SQLFeatureNotSupportedException
import java.util.Properties

object SqlCipherJdbcProperties {
    const val KEY = "key"
    const val KEY_BYTES = "keyBytes"
    const val CREATE = "create"
    const val SCRUB_KEY_MATERIAL_AFTER_CONNECT = "scrubKeyMaterialAfterConnect"
}

class SqlCipherDriver : Driver {
    override fun connect(url: String?, info: Properties?): Connection? {
        if (url == null || !acceptsURL(url)) return null
        val props = info ?: throw SQLException("Passphrase required")
        val raw = props[SqlCipherJdbcProperties.KEY_BYTES]
        var scrub = true
        try {
            scrub = props.boolean(SqlCipherJdbcProperties.SCRUB_KEY_MATERIAL_AFTER_CONNECT, true)
            val text = props[SqlCipherJdbcProperties.KEY] ?: props.getProperty(SqlCipherJdbcProperties.KEY)
            if (props.stringPropertyNames().any { it.startsWith("sqlcipher.pragma.", true) } ||
                props.keys.any { it.toString().startsWith("sqlcipher.pragma.", true) }
            ) throw SQLException("Cipher overrides are not supported")
            val bytes = when {
                raw is ByteArray && text == null -> raw.copyOf()
                text is String && raw == null -> text.encodeToByteArray(throwOnInvalidSequence = true)
                else -> throw SQLException("Provide exactly one passphrase: key (String) or keyBytes (UTF-8 bytes)")
            }
            try {
                validatePassphrase(bytes)
                val path = url.removePrefix(URL_PREFIX)
                val create = props.boolean(SqlCipherJdbcProperties.CREATE, false)
                return databaseIo {
                    val file = databaseFile(path)
                    NativeBridge.load()
                    val lease = DatabaseFiles.acquire(file, create)
                    try {
                        val handle = openVerified(file, bytes, create)
                        try {
                            SqlCipherConnectionProxy.create(handle) { databaseIo { lease.close() } }
                        } catch (failure: Throwable) {
                            NativeBridge.close(handle)
                            throw failure
                        }
                    } catch (failure: Throwable) {
                        lease.close()
                        throw failure
                    }
                }
            } finally {
                bytes.fill(0)
            }
        } catch (cause: java.nio.charset.CharacterCodingException) {
            throw SQLException("Invalid UTF-8 passphrase", cause)
        } finally {
            if (scrub) {
                (raw as? ByteArray)?.fill(0)
                props.remove(SqlCipherJdbcProperties.KEY_BYTES)
                if (props.getProperty(SqlCipherJdbcProperties.KEY) != null) props.setProperty(SqlCipherJdbcProperties.KEY, "")
            }
        }
    }

    private fun Properties.boolean(name: String, default: Boolean): Boolean =
        when (val value = get(name) ?: getProperty(name)) {
            null -> default
            is Boolean -> value
            is String -> value.toBooleanStrictOrNull() ?: throw SQLException("Invalid $name")
            else -> throw SQLException("Invalid $name")
        }

    override fun acceptsURL(url: String?) = url?.startsWith(URL_PREFIX) == true
    override fun getPropertyInfo(url: String?, info: Properties?) = arrayOf(
        DriverPropertyInfo(SqlCipherJdbcProperties.KEY, null).apply { description = "UTF-8 passphrase or use keyBytes" },
        DriverPropertyInfo(SqlCipherJdbcProperties.CREATE, "false")
    )
    override fun getMajorVersion() = 0
    override fun getMinorVersion() = 1
    override fun jdbcCompliant() = false
    override fun getParentLogger(): java.util.logging.Logger = throw SQLFeatureNotSupportedException()

    companion object {
        private const val URL_PREFIX = "jdbc:sqlcipher:"

        init { DriverManager.registerDriver(SqlCipherDriver()) }

        private fun databaseFile(path: String): File {
            if (path.isBlank() || '\u0000' in path || path == ":memory:" || path.startsWith("file:")) {
                throw SQLException("A filesystem database path is required")
            }
            return File(path).canonicalFile
        }

        private fun openVerified(file: File, key: ByteArray, create: Boolean): Long {
            val handle = NativeBridge.openUtf8((file.path + '\u0000').encodeToByteArray(throwOnInvalidSequence = true))
            try {
                val copy = key.copyOf()
                try {
                    NativeBridge.keyBytes(handle, copy)
                } finally {
                    copy.fill(0)
                }
                for (pragma in listOf("cipher_version", "cipher_status")) {
                    val stmt = NativeBridge.prepare(handle, "PRAGMA $pragma")
                    try {
                        if (NativeBridge.step(stmt) != 100) throw SQLException("Missing SQLCipher $pragma")
                        val value = NativeBridge.columnText(stmt, 0)
                        if (value.isNullOrBlank() || (pragma == "cipher_status" && value != "1")) {
                            throw SQLException("SQLCipher encryption unavailable")
                        }
                    } finally {
                        NativeBridge.finalizeStmt(stmt)
                    }
                }
                if (create) NativeBridge.exec(handle, "PRAGMA user_version = 0")
                NativeBridge.exec(handle, "SELECT count(*) FROM sqlite_master")
                return handle
            } catch (failure: Throwable) {
                val mapped = if (failure is SQLException) withSqliteErrorMapping(failure, handle) else failure
                NativeBridge.close(handle)
                throw mapped
            }
        }

        @JvmStatic
        @Throws(SQLException::class)
        fun rekey(path: String, oldKey: ByteArray, newKey: ByteArray) = databaseIo {
            validatePassphrase(oldKey)
            validatePassphrase(newKey)
            val file = databaseFile(path)
            NativeBridge.load()
            DatabaseFiles.acquire(file, create = false, exclusive = true).use {
                val handle = openVerified(file, oldKey, false)
                val next = newKey.copyOf()
                try {
                    NativeBridge.rekeyBytes(handle, next)
                } catch (cause: SQLException) {
                    throw withSqliteErrorMapping(cause, handle)
                } finally {
                    next.fill(0)
                    NativeBridge.close(handle)
                }
                try {
                    NativeBridge.close(openVerified(file, newKey, false))
                    Unit
                } catch (cause: SQLException) {
                    throw SQLException("Rotation outcome unverified; retain both passphrases", "08007", cause)
                }
            }
        }
    }
}
