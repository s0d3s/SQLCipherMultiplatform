package io.github.s0d3s.sqlcipher_multiplatform_jdbc

import io.github.s0d3s.sqlcipher.internal.validateSql
import java.lang.reflect.Proxy
import java.math.BigDecimal
import java.sql.*

private const val ROW = 100
private const val DONE = 101
private const val INTEGER = 1
private const val REAL = 2
private const val BLOB = 4
private const val NULL = 5

private fun unsupported(method: String): Nothing = throw SQLFeatureNotSupportedException("Unsupported JDBC operation: $method")

private inline fun <reified T> proxy(
    lock: Any,
    crossinline invoke: (T, String, Array<out Any?>) -> Any?
): T = Proxy.newProxyInstance(T::class.java.classLoader, arrayOf(T::class.java)) { self, method, args ->
    synchronized(lock) {
        when (method.name) {
            "toString" -> "SqlCipher${T::class.java.simpleName}"
            "hashCode" -> System.identityHashCode(self)
            "equals" -> self === args[0]
            "isWrapperFor" -> (args[0] as Class<*>).isInstance(self)
            "unwrap" -> if ((args[0] as Class<*>).isInstance(self)) self else throw SQLException("Not a wrapper")
            else -> invoke(self as T, method.name, args ?: emptyArray())
        }
    }
} as T

/** SQLite transaction state, including transactions begun with SQL rather than setAutoCommit. */
interface SqlCipherConnection : Connection {
    @Throws(SQLException::class)
    fun inTransaction(): Boolean
}

internal object SqlCipherConnectionProxy {
    fun create(handle: Long, release: () -> Unit): Connection {
        val db = Database(handle, release)
        return proxy<SqlCipherConnection>(db, db::invoke)
    }
}

private class Point(val id: Int, val label: String?) : Savepoint {
    override fun getSavepointId() = if (label == null) id else throw SQLException("Named savepoint")
    override fun getSavepointName() = label ?: throw SQLException("Unnamed savepoint")
    val sqlName = "\"${(label ?: "SP_$id").replace("\"", "\"\"")}\""
}

private class Database(val handle: Long, private val release: () -> Unit) {
    val statements = mutableSetOf<Command>()
    private val points = mutableListOf<Point>()
    private var serial = 0
    private var closed = false
    private var automatic = true

    inline fun <T> checked(block: () -> T): T = try {
        block()
    } catch (cause: SQLException) {
        if (cause.sqlState != null || cause is SQLFeatureNotSupportedException) throw cause
        throw withSqliteErrorMapping(cause, handle)
    }

    fun begin() {
        if (!automatic && NativeBridge.autoCommit(handle)) {
            points.clear()
            NativeBridge.exec(handle, "BEGIN DEFERRED")
        }
    }

    private fun finish(sql: String) {
        if (automatic) throw SQLException("Transaction requires autoCommit=false")
        if (!NativeBridge.autoCommit(handle)) NativeBridge.exec(handle, sql)
        points.clear()
    }

    fun invoke(connection: Connection, name: String, args: Array<out Any?>): Any? {
        when (name) {
            "isClosed" -> return closed
            "close" -> {
                if (!closed) {
                    closed = true
                    try {
                        var error: SQLException? = null
                        for (statement in statements.toList()) {
                            try {
                                statement.close()
                            } catch (e: SQLException) {
                                if (error == null) error = e else error.addSuppressed(e)
                            }
                        }
                        error?.let { throw it }
                    } finally {
                        NativeBridge.close(handle)
                        release()
                    }
                }
                return null
            }
            "isValid" -> {
                if ((args[0] as Int) < 0) throw SQLException("Negative timeout")
                if (closed) return false
                return try {
                    NativeBridge.exec(handle, "SELECT count(*) FROM sqlite_master")
                    true
                } catch (_: SQLException) {
                    false
                }
            }
        }
        if (closed) throw SQLException("Connection closed")
        return checked {
            when (name) {
                "createStatement" -> {
                    if (args.isNotEmpty()) unsupported(name)
                    val command = Command(this, connection, null)
                    proxy<Statement>(this, command::invoke)
                }
                "prepareStatement" -> {
                    if (args.size != 1) unsupported(name)
                    val command = Command(this, connection, args[0] as String)
                    proxy<PreparedStatement>(this, command::invoke)
                }
                "getAutoCommit" -> automatic
                "inTransaction" -> !NativeBridge.autoCommit(handle)
                "setAutoCommit" -> {
                    val next = args[0] as Boolean
                    if (next && !automatic) finish("COMMIT")
                    automatic = next
                    null
                }
                "commit" -> finish("COMMIT")
                "setSavepoint" -> {
                    if (automatic) throw SQLException("Savepoint requires autoCommit=false")
                    begin()
                    val point = Point(++serial, args.firstOrNull() as String?)
                    if (point.label?.contains('\u0000') == true) throw SQLException("Invalid savepoint name")
                    NativeBridge.exec(handle, "SAVEPOINT ${point.sqlName}")
                    points.add(point)
                    point
                }
                "rollback", "releaseSavepoint" -> {
                    if (args.isEmpty()) finish("ROLLBACK") else {
                        val index = points.indexOfFirst { it === args[0] }
                        if (index < 0 || NativeBridge.autoCommit(handle)) throw SQLException("Invalid savepoint")
                        val rollback = name == "rollback"
                        val action = if (rollback) "ROLLBACK TO" else "RELEASE"
                        NativeBridge.exec(handle, "$action SAVEPOINT ${points[index].sqlName}")
                        points.subList(if (rollback) index + 1 else index, points.size).clear()
                    }
                    null
                }
                "nativeSQL" -> args[0]
                "clearWarnings", "getWarnings" -> null
                else -> unsupported(name)
            }
        }
    }
}

private fun Database.prepare(sql: String): Long {
    validateSql(sql)
    return NativeBridge.prepare(handle, sql)
}

private class Command(private val db: Database, private val connection: Connection, sql: String?) {
    private val prepared = sql?.let { db.prepare(it) }
    private val bindings = mutableMapOf<Int, Any?>()
    private val batch = mutableListOf<Map<Int, Any?>>()
    private var closed = false
    private var result: ResultSet? = null
    private var count = -1

    init { db.statements.add(this) }

    fun close() {
        if (closed) return
        closed = true
        db.statements.remove(this)
        try {
            result?.close()
        } finally {
            prepared?.let { NativeBridge.finalizeStmt(it) }
            bindings.clear()
            batch.clear()
        }
    }

    fun invoke(statement: Statement, name: String, args: Array<out Any?>): Any? {
        if (name == "isClosed") return closed
        if (name == "close") return close()
        if (closed) throw SQLException("Statement closed")
        return db.checked {
            when (name) {
                "execute", "executeQuery", "executeUpdate" -> {
                    if (args.size != (if (prepared == null) 1 else 0)) unsupported(name)
                    execute(statement, args.firstOrNull() as String?, name, bindings)
                }
                "setString", "setBytes", "setInt", "setLong", "setShort", "setByte", "setBoolean",
                "setFloat", "setDouble", "setBigDecimal", "setObject", "setNull" -> {
                    if (args.size != 2) unsupported(name)
                    val index = args[0] as Int
                    if (index !in 1..NativeBridge.parameterCount(prepared!!)) throw SQLException("Invalid parameter $index")
                    val value = args[1]
                    bindings[index] = when {
                        name == "setNull" -> null
                        value is ByteArray -> value.copyOf()
                        else -> value
                    }
                    null
                }
                "addBatch" -> {
                    if (prepared == null || args.isNotEmpty()) unsupported(name)
                    batch.add(bindings.toMap())
                    null
                }
                "executeBatch" -> {
                    if (prepared == null) unsupported(name)
                    val counts = mutableListOf<Int>()
                    try {
                        for (item in batch) counts.add(execute(statement, null, "executeUpdate", item) as Int)
                        counts.toIntArray()
                    } catch (e: SQLException) {
                        throw BatchUpdateException(e.message, e.sqlState, e.errorCode, counts.toIntArray(), e)
                    } finally {
                        batch.clear()
                    }
                }
                "clearBatch" -> batch.clear()
                "clearParameters" -> bindings.clear()
                "getParameterMetaData" -> {
                    val parameters = NativeBridge.parameterCount(prepared!!)
                    proxy<ParameterMetaData>(db) { _, method, _ ->
                        if (method == "getParameterCount") parameters else unsupported(method)
                    }
                }
                "getMetaData" -> {
                    val columns = NativeBridge.columnCount(prepared!!)
                    if (columns == 0) null else Columns(db, prepared, columns).metadata()
                }
                "getConnection" -> connection
                "getResultSet" -> result
                "getUpdateCount" -> count
                "clearWarnings", "getWarnings" -> null
                else -> unsupported(name)
            }
        }
    }

    private fun execute(owner: Statement, sql: String?, method: String, values: Map<Int, Any?>): Any {
        result?.close()
        count = -1
        val stmt = prepared ?: db.prepare(sql!!)
        var transferred = false
        try {
            val columns = NativeBridge.columnCount(stmt)
            if ((method == "executeQuery" && columns == 0) || (method == "executeUpdate" && columns != 0)) {
                throw SQLException("Statement result does not match $method")
            }
            if (values.size != NativeBridge.parameterCount(stmt)) throw SQLException("Unbound SQL parameter")
            for ((index, value) in values) bind(stmt, index, value)
            db.begin()
            val before = NativeBridge.totalChanges(db.handle)
            val first = db.checked { NativeBridge.step(stmt) }
            if (columns > 0) {
                val cursor = Rows(db, owner, stmt, columns, first) {
                    result = null
                    release(stmt)
                }
                val rows = proxy<ResultSet>(db) { _, name, args -> cursor.invoke(name, args) }
                result = rows
                transferred = true
                return if (method == "executeQuery") rows else true
            }
            count = if (before == NativeBridge.totalChanges(db.handle)) 0 else NativeBridge.changes(db.handle)
            return if (method == "executeUpdate") count else false
        } finally {
            if (!transferred) release(stmt)
        }
    }

    private fun release(stmt: Long) {
        if (prepared == null) {
            NativeBridge.finalizeStmt(stmt)
        } else {
            NativeBridge.reset(stmt)
            NativeBridge.clearBindings(stmt)
        }
    }

    private fun bind(stmt: Long, index: Int, value: Any?) {
        when (value) {
            null -> NativeBridge.bindNull(stmt, index)
            is Boolean -> NativeBridge.bindInt(stmt, index, if (value) 1 else 0)
            is Byte, is Short, is Int, is Long -> NativeBridge.bindLong(stmt, index, (value as Number).toLong())
            is Float, is Double -> NativeBridge.bindDouble(stmt, index, (value as Number).toDouble())
            is ByteArray -> NativeBridge.bindBlob(stmt, index, value)
            is BigDecimal -> NativeBridge.bindText(stmt, index, value.toPlainString())
            is String -> NativeBridge.bindText(stmt, index, value)
            else -> unsupported("bind ${value.javaClass.name}")
        }
    }
}

private class Rows(
    private val db: Database,
    private val owner: Statement,
    private val stmt: Long,
    columns: Int,
    first: Int,
    private val release: () -> Unit
) {
    private val description = Columns(db, stmt, columns)
    private var pending: Int? = first
    private var exhausted = false
    private var closed = false
    private var wasNull = false

    fun invoke(name: String, args: Array<out Any?>): Any? {
        if (name == "isClosed") return closed
        if (name == "close") {
            if (!closed) {
                closed = true
                release()
            }
            return null
        }
        if (closed) throw SQLException("Result set closed")
        return when (name) {
            "next" -> {
                if (exhausted) return false
                // A failed step is terminal too; never let SQLite auto-restart a write.
                exhausted = true
                val rc = pending ?: db.checked { NativeBridge.step(stmt) }
                pending = null
                exhausted = rc == DONE
                rc == ROW
            }
            "getStatement" -> owner
            "getMetaData" -> description.metadata()
            "findColumn" -> description.index(args[0]) + 1
            "wasNull" -> wasNull
            "getString", "getInt", "getLong", "getDouble", "getFloat", "getBytes", "getObject", "getBoolean" -> {
                if (args.size != 1) unsupported(name)
                if (pending != null || exhausted) throw SQLException("Cursor is not positioned on a row")
                val i = description.index(args[0])
                val type = NativeBridge.columnType(stmt, i)
                wasNull = type == NULL
                when (name) {
                    "getString" -> NativeBridge.columnText(stmt, i)
                    "getBytes" -> NativeBridge.columnBlob(stmt, i)
                    "getObject" -> when (type) {
                        NULL -> null
                        INTEGER -> NativeBridge.columnLong(stmt, i)
                        REAL -> NativeBridge.columnDouble(stmt, i)
                        BLOB -> NativeBridge.columnBlob(stmt, i)
                        else -> NativeBridge.columnText(stmt, i)
                    }
                    else -> numeric(name, i, type)
                }
            }
            else -> unsupported(name)
        }
    }

    private fun numeric(name: String, i: Int, type: Int): Any {
        val value = when (type) {
            NULL -> BigDecimal.ZERO
            INTEGER -> BigDecimal.valueOf(NativeBridge.columnLong(stmt, i))
            REAL -> NativeBridge.columnDouble(stmt, i).takeIf { it.isFinite() }?.let { BigDecimal.valueOf(it) }
            BLOB -> null
            else -> NativeBridge.columnText(stmt, i)?.toBigDecimalOrNull()
        } ?: throw SQLException("Invalid numeric conversion", "22018")
        try {
            return when (name) {
                "getBoolean" -> value.signum() != 0
                "getInt" -> value.intValueExact()
                "getLong" -> value.longValueExact()
                "getDouble" -> value.toDouble().takeIf { it.isFinite() } ?: throw ArithmeticException()
                else -> value.toFloat().takeIf { it.isFinite() } ?: throw ArithmeticException()
            }
        } catch (e: ArithmeticException) {
            throw SQLException("Numeric value out of range or inexact", "22003", e)
        }
    }

}

private class Columns(private val db: Database, stmt: Long, columns: Int) {
    private val names = List(columns) { NativeBridge.columnName(stmt, it) }
    private val types = List(columns) { NativeBridge.columnDeclType(stmt, it)?.uppercase().orEmpty() }

    fun index(column: Any?): Int {
        val i = if (column is Int) column - 1 else names.indexOfFirst { it.equals(column as String, true) }
        if (i !in names.indices) throw SQLException("Invalid column: $column")
        return i
    }

    fun metadata(): ResultSetMetaData = proxy(db) { _, name, args ->
        if (name == "getColumnCount") return@proxy names.size
        val i = index(args[0])
        val type = types[i]
        val (code, klass) = when {
            "INT" in type -> Types.BIGINT to Long::class.javaObjectType
            "BLOB" in type -> Types.BLOB to ByteArray::class.java
            type.contains("REAL") || type.contains("DOUB") || type.contains("FLOA") -> Types.DOUBLE to Double::class.javaObjectType
            type.isEmpty() -> Types.OTHER to Any::class.java
            else -> Types.VARCHAR to String::class.java
        }
        when (name) {
            "getColumnName", "getColumnLabel" -> names[i]
            "getColumnType" -> code
            "getColumnClassName" -> klass.name
            "getColumnTypeName" -> type
            "isNullable" -> ResultSetMetaData.columnNullableUnknown
            "isReadOnly", "isSearchable", "isCaseSensitive" -> true
            "isWritable", "isDefinitelyWritable", "isCurrency", "isAutoIncrement" -> false
            "isSigned" -> code == Types.BIGINT || code == Types.DOUBLE
            "getSchemaName", "getTableName", "getCatalogName" -> ""
            "getPrecision", "getScale" -> 0
            else -> unsupported(name)
        }
    }
}

internal fun withSqliteErrorMapping(cause: SQLException, handle: Long): SQLException {
    val code = NativeBridge.lastErrorCode(handle)
    val state = when (code and 255) {
        19 -> "23000"
        5, 6 -> "40001"
        8, 23, 3 -> "42501"
        14, 10, 26, 11 -> "08000"
        13, 7 -> "53000"
        else -> "HY000"
    }
    return SQLException(cause.message, state, code, cause)
}
