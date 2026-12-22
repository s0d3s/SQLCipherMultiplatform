package io.github.s0d3s.sqlcipher.multiplatform.api

import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteIfExists
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class SqlCipherDatabaseFactoryJvmIntegrationTest {

    private val createdPaths = mutableListOf<java.nio.file.Path>()

    @AfterTest
    fun cleanupTempFiles() {
        createdPaths.asReversed().forEach { path ->
            runCatching {
                if (java.nio.file.Files.isDirectory(path)) {
                    java.nio.file.Files.walk(path)
                        .sorted(Comparator.reverseOrder())
                        .forEach { it.deleteIfExists() }
                } else {
                    path.deleteIfExists()
                }
            }
        }
        createdPaths.clear()
    }

    @Test
    fun open_execute_query_rekey_shouldWork() {
        val tempDir = createTempDirectory("sqlcipher-kmp-test-")
        createdPaths.add(tempDir)
        val dbPath = tempDir.resolve("api-test.db")

        val initialKey = "initial-secret"
        val newKey = "rotated-secret"

        val path = dbPath.toString()
        assertFails { SqlCipherDatabaseFactory.rekey(path, initialKey, newKey) }
        assertFails { SqlCipherDatabaseFactory.create(path, byteArrayOf()) }
        assertTrue(java.nio.file.Files.notExists(dbPath))
        SqlCipherDatabaseFactory.create(path, initialKey).use { db ->
            assertFails { SqlCipherDatabaseFactory.create(path, newKey) }
            assertFails { SqlCipherDatabaseFactory.rekey(path, initialKey, newKey) }
            db.execute("CREATE TABLE t(v TEXT)")
            db.transaction {
                execute("WITH source(v) AS (VALUES(?)) INSERT INTO t SELECT v FROM source", "one")
                execute("INSERT INTO t(v) VALUES (?)", "two")
            }
            assertFails {
                db.transaction {
                    execute("DELETE FROM t")
                    error("rollback")
                }
            }
            assertEquals(2L, db.query("SELECT count(*) FROM t").single().long(0))
        }
        SqlCipherDatabaseFactory.rekey(path, initialKey, newKey)
        assertFails("Opening with old key should fail after rekey") { SqlCipherDatabaseFactory.open(path, initialKey) }

        val reopened = SqlCipherDatabaseFactory.open(dbPath.toString(), newKey)
        assertEquals(listOf("one", "two"), reopened.querySingleColumn("SELECT v FROM t ORDER BY v"))
        reopened.close()

        assertTrue(java.nio.file.Files.exists(dbPath), "Database file should exist after lifecycle operations")
    }

    @Test
    fun rejectNonEncryptedOrDamagedFilesWithoutReplacingThem() {
        val directory = createTempDirectory()
        createdPaths.add(directory)
        val path = directory.resolve("invalid.db")
        for (bytes in listOf("SQLite format 3\u0000".encodeToByteArray(), ByteArray(4096) { 42 })) {
            java.nio.file.Files.write(path, bytes)
            assertFails { SqlCipherDatabaseFactory.open(path.toString(), "passphrase") }
            assertTrue(java.nio.file.Files.readAllBytes(path).contentEquals(bytes))
        }
    }
}
