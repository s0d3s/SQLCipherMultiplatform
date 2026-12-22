package io.github.s0d3s.sqlcipher.multiplatform.api

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteException
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.jupiter.api.io.TempDir

class SqlCipherSQLiteDriverTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun creationIsExplicitAndNeverReplacesAnUnreadableFile() {
        val file = directory.resolve("existing.db")
        val path = file.toString()
        val key = "test-key".encodeToByteArray()
        SqlCipherSQLiteDriver(key).use { driver ->
            assertFailsWith<SQLiteException> { driver.open(path) }
            assertTrue(Files.notExists(file))
        }
        val driver = SqlCipherSQLiteDriver(key, createIfMissing = true)
        key.fill(0)
        driver.use {
            assertFalse(driver.hasConnectionPool)
            val connection = driver.open(path)
            connection.use { first ->
                first.prepare("CREATE TABLE notes(id INTEGER)").use { assertFalse(it.step()) }
                driver.open(path).use {
                    assertFailsWith<SQLException> { SqlCipherDatabaseFactory.rekey(path, "test-key", "new-key") }
                }
            }
            assertFailsWith<SQLiteException> { connection.inTransaction() }
        }
        assertFailsWith<IllegalStateException> { driver.open(path) }
        val before = Files.readAllBytes(file)
        SqlCipherSQLiteDriver("incorrect".encodeToByteArray(), createIfMissing = true).use {
            assertFailsWith<SQLiteException> { it.open(path) }
        }
        assertContentEquals(before, Files.readAllBytes(file))
        SqlCipherDatabaseFactory.rekey(path, "test-key", "new-key")
    }

    @Test
    fun metadataDoesNotRunWritesAndResetPreservesBindings() {
        val path = directory.resolve("statement.db").toString()
        SqlCipherSQLiteDriver("test-key".encodeToByteArray(), createIfMissing = true).use { driver ->
            driver.open(path).use { db ->
                db.prepare("CREATE TABLE t(x)").use { it.step() }
                db.prepare("BEGIN IMMEDIATE").use { it.step() }
                assertTrue(db.inTransaction())
                db.prepare("INSERT INTO t VALUES(1) RETURNING x").use {
                    assertEquals(listOf("x"), it.getColumnNames())
                }
                db.prepare("SELECT count(*) FROM t").use {
                    assertTrue(it.step())
                    assertEquals(0L, it.getLong(0))
                }
                db.prepare("ROLLBACK").use { it.step() }
                assertFalse(db.inTransaction())
                db.prepare("SELECT ?, ?, ?, ?, ?").use { statement ->
                    val bytes = byteArrayOf(1, 2, 3)
                    statement.bindBlob(1, bytes)
                    statement.bindDouble(2, 3.25)
                    statement.bindLong(3, Long.MAX_VALUE)
                    statement.bindText(4, "hello")
                    statement.bindNull(5)
                    val types = listOf(SQLITE_DATA_BLOB, SQLITE_DATA_FLOAT, SQLITE_DATA_INTEGER, SQLITE_DATA_TEXT, SQLITE_DATA_NULL)
                    repeat(2) {
                        assertTrue(statement.step())
                        assertEquals(types, types.indices.map(statement::getColumnType))
                        assertContentEquals(bytes, statement.getBlob(0))
                        assertEquals(3.25, statement.getDouble(1))
                        assertEquals(Long.MAX_VALUE, statement.getLong(2))
                        assertEquals("hello", statement.getText(3))
                        assertTrue(statement.isNull(4))
                        assertFalse(statement.step())
                        statement.reset()
                    }
                    statement.clearBindings()
                    assertTrue(statement.step())
                    assertTrue(types.indices.all(statement::isNull))
                }
            }
        }
    }
}
