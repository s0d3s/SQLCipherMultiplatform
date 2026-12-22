package io.github.s0d3s.sqlcipher.multiplatform.api

import androidx.sqlite.SQLiteConnection
import io.github.s0d3s.sqlcipher_multiplatform_jdbc.SqlCipherConnection
import io.github.s0d3s.sqlcipher_multiplatform_jdbc.SqlCipherDriver
import io.github.s0d3s.sqlcipher_multiplatform_jdbc.SqlCipherJdbcProperties
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import java.sql.PreparedStatement
import java.util.Properties

internal actual object PlatformDatabase {
    actual fun initialize(context: Any?) = Unit

    const val hasConnectionPool = false

    fun openSQLite(path: String, key: ByteArray, createIfMissing: Boolean): SQLiteConnection =
        JdbcSQLiteConnection(openJdbc(path, key, createIfMissing && !File(path).exists()))

    actual fun connect(path: String, key: ByteArray, create: Boolean): SqlCipherDatabase =
        JdbcDatabase(openJdbc(path, key, create))

    private fun openJdbc(path: String, key: ByteArray, create: Boolean): SqlCipherConnection {
        val bytes = key.copyOf()
        val props = Properties().apply {
            put(SqlCipherJdbcProperties.KEY_BYTES, bytes)
            put(SqlCipherJdbcProperties.CREATE, create)
        }
        return try {
            DriverManager.getConnection("jdbc:sqlcipher:$path", props).unwrap(SqlCipherConnection::class.java)
        } finally {
            bytes.fill(0)
        }
    }

    actual fun rekey(path: String, oldKey: ByteArray, newKey: ByteArray) =
        SqlCipherDriver.rekey(path, oldKey, newKey)
}

private class JdbcDatabase(private val connection: Connection) : SqlCipherDatabase {
    private inline fun <T> prepared(sql: String, arguments: Array<out Any?>, block: (PreparedStatement) -> T): T =
        connection.prepareStatement(sql).use { statement ->
            arguments.bindings().forEachIndexed { i, value -> statement.setObject(i + 1, value) }
            block(statement)
        }

    override fun execute(sql: String, vararg arguments: Any?) {
        prepared(sql, arguments) { it.executeUpdate() }
    }

    override fun query(sql: String, vararg arguments: Any?): List<SqlCipherRow> =
        prepared(sql, arguments) { statement ->
            statement.executeQuery().use { rows ->
                val columns = rows.metaData.columnCount
                buildList {
                    while (rows.next()) add(SqlCipherRow(List(columns) { rows.getObject(it + 1) }))
                }
            }
        }

    override fun <T> transaction(block: SqlCipherDatabase.() -> T): T {
        check(connection.autoCommit) { "Nested transactions are not supported" }
        connection.autoCommit = false
        try {
            val value = block()
            connection.commit()
            return value
        } catch (failure: Throwable) {
            try {
                connection.rollback()
            } catch (rollback: Throwable) {
                failure.addSuppressed(rollback)
                connection.close()
            }
            throw failure
        } finally {
            if (!connection.isClosed) connection.autoCommit = true
        }
    }

    override fun close() = connection.close()
}
