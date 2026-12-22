package io.github.s0d3s.sqlcipher.internal

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.OverlappingFileLockException
import java.sql.SQLException

internal fun validatePassphrase(bytes: ByteArray) {
    if (bytes.isEmpty()) throw SQLException("A nonempty UTF-8 passphrase is required")
    val chars = java.nio.CharBuffer.allocate(bytes.size)
    try {
        val result = Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes), chars, true)
        if (result.isError) result.throwException()
        val size = chars.position()
        val rawLiteral = (size == 67 || size == 99) &&
            chars.get(0).equals('x', true) && chars.get(1) == '\'' && chars.get(size - 1) == '\''
        if (0.toByte() in bytes || rawLiteral) throw SQLException("NUL and SQLCipher raw-key literals are not supported")
    } catch (cause: java.nio.charset.CharacterCodingException) {
        throw SQLException("Passphrase must be valid UTF-8", cause)
    } finally {
        chars.array().fill('\u0000')
    }
}

// Use a separate file: POSIX locks on the database itself interfere with SQLite's own locking.
internal object DatabaseFiles {
    private class Lease(val file: RandomAccessFile, val exclusive: Boolean, var users: Int = 1)
    private val leases = mutableMapOf<File, Lease>()

    @Synchronized
    fun acquire(path: File, create: Boolean, exclusive: Boolean = false): Closeable {
        val file = path.canonicalFile
        if (!create && (!file.isFile || file.length() == 0L)) {
            throw SQLException("Expected an existing, initialized database", "08001")
        }
        val current = leases[file]
        if (current != null) {
            if (exclusive || current.exclusive || create) throw SQLException("Database in use", "40001")
            current.users++
        } else {
            val lock = RandomAccessFile(File(file.parentFile, "${file.name}.sqlcipher-lock"), "rw")
            try {
                if (lock.channel.tryLock(0, 1, !exclusive) == null) throw SQLException("Database in use", "40001")
                if (create && !file.createNewFile()) throw SQLException("Database already exists", "08001")
                leases[file] = Lease(lock, exclusive)
            } catch (failure: Throwable) {
                lock.close()
                if (failure is OverlappingFileLockException) throw SQLException("Database in use", "40001", failure)
                throw failure
            }
        }
        return Closeable {
            synchronized(this) {
                val lease = leases.getValue(file)
                if (--lease.users == 0) {
                    leases.remove(file)
                    lease.file.close()
                }
            }
        }
    }
}

internal inline fun <T> databaseIo(block: () -> T): T = try {
    block()
} catch (cause: IOException) {
    throw SQLException("Database file operation failed", "08001", cause)
}
