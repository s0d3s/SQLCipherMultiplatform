package io.github.s0d3s.sqlcipher.multiplatform.api

interface SqlCipherDatabase : AutoCloseable {
    fun execute(sql: String, vararg arguments: Any?)
    fun query(sql: String, vararg arguments: Any?): List<SqlCipherRow>
    fun <T> transaction(block: SqlCipherDatabase.() -> T): T

    fun querySingleColumn(sql: String, vararg arguments: Any?): List<String?> =
        query(sql, *arguments).map { it[0]?.toString() }
}

class SqlCipherRow internal constructor(private val values: List<Any?>) {
    operator fun get(index: Int): Any? = values[index]
    fun long(index: Int): Long? = values[index] as Long?
    fun double(index: Int): Double? = values[index] as Double?
    fun string(index: Int): String? = values[index] as String?
    fun bytes(index: Int): ByteArray? = values[index] as ByteArray?
}

internal fun Array<out Any?>.bindings(): Array<Any?> = Array(size) { index ->
    when (val value = this[index]) {
        null, is String, is Long, is Double, is ByteArray -> value
        is Boolean -> if (value) 1L else 0L
        is Int, is Short, is Byte -> (value as Number).toLong()
        is Float -> value.toDouble()
        else -> throw IllegalArgumentException("Unsupported argument at index $index")
    }
}

object SqlCipherDatabaseFactory {
    fun initialize(platformContext: Any? = null) = PlatformDatabase.initialize(platformContext)
    fun create(path: String, key: ByteArray): SqlCipherDatabase = PlatformDatabase.connect(path, key, true)
    fun open(path: String, key: ByteArray): SqlCipherDatabase = PlatformDatabase.connect(path, key, false)
    fun create(path: String, key: String) = key.withBytes { create(path, it) }
    fun open(path: String, key: String) = key.withBytes { open(path, it) }
    fun rekey(path: String, oldKey: ByteArray, newKey: ByteArray) = PlatformDatabase.rekey(path, oldKey, newKey)
    fun rekey(path: String, oldKey: String, newKey: String) =
        oldKey.withBytes { old -> newKey.withBytes { new -> rekey(path, old, new) } }

    private inline fun <T> String.withBytes(block: (ByteArray) -> T): T {
        val bytes = encodeToByteArray(throwOnInvalidSequence = true)
        return try { block(bytes) } finally { bytes.fill(0) }
    }
}

internal expect object PlatformDatabase {
    fun initialize(context: Any?)
    fun connect(path: String, key: ByteArray, create: Boolean): SqlCipherDatabase
    fun rekey(path: String, oldKey: ByteArray, newKey: ByteArray)
}
