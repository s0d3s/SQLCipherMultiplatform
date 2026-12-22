package io.github.s0d3s.sqlcipher.multiplatform.api

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.throwSQLiteException
import io.github.s0d3s.sqlcipher_multiplatform_jdbc.SqlCipherConnection
import java.sql.PreparedStatement
import java.sql.ResultSet
import java.sql.Types

internal class JdbcSQLiteConnection(private val connection: SqlCipherConnection) : SQLiteConnection {
    override fun inTransaction() = sqliteCall { connection.inTransaction() }

    override fun prepare(sql: String): SQLiteStatement = sqliteCall {
        val statement = connection.prepareStatement(sql)
        try {
            JdbcSQLiteStatement(statement)
        } catch (failure: Throwable) {
            statement.close()
            throw failure
        }
    }

    override fun close() = sqliteCall { connection.close() }
}

private class JdbcSQLiteStatement(private val statement: PreparedStatement) : SQLiteStatement {
    private val metadata = statement.metaData
    private val parameters = statement.parameterMetaData.parameterCount
    private var executed = false
    private var rows: ResultSet? = null

    init {
        clearBindings()
    }

    private fun checkOpen() {
        if (statement.isClosed) throwSQLiteException(21, "Statement is closed")
    }

    private fun bind(index: Int, value: Any?) = sqliteCall {
        if (executed) throwSQLiteException(21, "Reset the statement before binding")
        statement.setObject(index, value)
    }

    override fun bindBlob(index: Int, value: ByteArray) = bind(index, value)
    override fun bindDouble(index: Int, value: Double) = bind(index, value)
    override fun bindLong(index: Int, value: Long) = bind(index, value)
    override fun bindText(index: Int, value: String) = bind(index, value)
    override fun bindNull(index: Int) = bind(index, null)

    override fun step(): Boolean = sqliteCall {
        checkOpen()
        if (!executed) {
            executed = true
            if (statement.execute()) rows = statement.resultSet
        }
        rows?.next() ?: false
    }

    override fun reset() = sqliteCall {
        checkOpen()
        rows?.close()
        rows = null
        executed = false
    }

    override fun clearBindings() = sqliteCall {
        // JDBC rejects omitted parameters; SQLite treats each unbound parameter as SQL NULL.
        statement.clearParameters()
        for (index in 1..parameters) statement.setNull(index, Types.NULL)
    }

    override fun getColumnCount(): Int = sqliteCall {
        checkOpen()
        metadata?.columnCount ?: 0
    }

    override fun getColumnName(index: Int): String = sqliteCall {
        checkOpen()
        metadata?.getColumnLabel(index + 1) ?: throwSQLiteException(25, "Column index out of range")
    }

    private fun row(): ResultSet = rows ?: throwSQLiteException(21, "Statement is not on a row")

    override fun getColumnType(index: Int): Int = sqliteCall {
        when (row().getObject(index + 1)) {
            null -> SQLITE_DATA_NULL
            is Long -> SQLITE_DATA_INTEGER
            is Double -> SQLITE_DATA_FLOAT
            is ByteArray -> SQLITE_DATA_BLOB
            else -> SQLITE_DATA_TEXT
        }
    }

    override fun getBlob(index: Int): ByteArray = sqliteCall {
        row().getBytes(index + 1) ?: throwSQLiteException(20, "Column is NULL")
    }

    override fun getDouble(index: Int) = sqliteCall { row().getDouble(index + 1) }
    override fun getLong(index: Int) = sqliteCall { row().getLong(index + 1) }
    override fun getText(index: Int): String = sqliteCall {
        row().getString(index + 1) ?: throwSQLiteException(20, "Column is NULL")
    }

    override fun isNull(index: Int) = getColumnType(index) == SQLITE_DATA_NULL
    override fun close() = sqliteCall { statement.close() }
}
