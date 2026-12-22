package io.github.s0d3s.sqlcipher_multiplatform_jdbc

import java.nio.file.Files
import java.sql.Connection
import java.sql.BatchUpdateException
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.jupiter.api.condition.EnabledIfSystemProperty
import org.junit.jupiter.api.io.TempDir

@EnabledIfSystemProperty(named = "sqlcipher.integration.enabled", matches = "true")
class SqlCipherIntegrationTest {
    @TempDir
    lateinit var temp: java.nio.file.Path

    @Test
    fun invalidKeysAndMissingFilesFailBeforeCreation() {
        val path = temp.resolve("missing.db")
        for (value in listOf(null, "", byteArrayOf(), byteArrayOf(-1), "x'${"A".repeat(64)}'")) {
            val props = Properties().apply {
                put("create", true)
                if (value is String) put("key", value)
                if (value is ByteArray) put("keyBytes", value)
            }
            assertFailsWith<SQLException> { DriverManager.getConnection("jdbc:sqlcipher:$path", props) }
            assertTrue(Files.notExists(path))
        }
        assertFailsWith<SQLException> { openConnectionWithKeyBytes(path.toString(), byteArrayOf(65)) }
        assertTrue(Files.notExists(path))
    }

    @Test
    fun writesAndReturnedRowsAgreeAfterReopen() {
        val file = temp.resolve("write.db").toString()
        openConnection(file).use { db ->
            db.createStatement().use { st ->
                st.execute("CREATE TABLE t(x)")
                assertEquals(false, st.execute("WITH src(v) AS (VALUES(1)) INSERT INTO t SELECT v FROM src"))
                assertEquals(1, st.updateCount)
                assertFailsWith<SQLException> { st.executeUpdate("INSERT INTO t VALUES(2) RETURNING x") }
                assertFailsWith<SQLException> { st.execute("INSERT INTO t VALUES(9); SELECT 1") }
                assertFailsWith<SQLException> { st.execute("/* reserved */ PRAGMA main.rekey = 'other'") }
                st.execute("PRAGMA user_version=12")
                st.executeQuery("PRAGMA user_version").use { assertTrue(it.next()); assertEquals(12, it.getInt(1)) }
            }
            db.prepareStatement("INSERT INTO t VALUES(?) RETURNING x").use {
                it.setInt(1, 2)
                assertTrue(it.execute())
                it.resultSet.use { r -> assertTrue(r.next()); assertEquals(2, r.getInt(1)) }
            }
        }
        openConnectionWithKeyBytes(file, "integration-secret".encodeToByteArray()).use {
            assertEquals(2, queryCount(it, "t"))
        }
    }

    @Test
    fun resultsHaveOwnersAndDoNotRestart() {
        val db = openConnection(temp.resolve("cursor.db").toString())
        val st = db.createStatement()
        val result = st.executeQuery("/* comment */ VALUES(1)")
        assertTrue(st.resultSet === result)
        assertFailsWith<SQLException> { result.getLong(1) }
        assertTrue(result.next())
        repeat(2) { assertTrue(!result.next()) }
        val empty = st.executeQuery("SELECT 1 WHERE 0")
        assertTrue(result.isClosed)
        assertTrue(!empty.next())
        st.close()
        assertTrue(empty.isClosed)
        val ps = db.prepareStatement("SELECT 1")
        val remaining = ps.executeQuery()
        db.close()
        assertTrue(ps.isClosed && remaining.isClosed)
    }

    @Test
    fun numericFailuresAreNotNullAndUnicodeUsesSQLiteEncoding() {
        val emoji = "\uD83D\uDE00"
        openConnection(temp.resolve("$emoji.db").toString()).use { db ->
            db.prepareStatement("SELECT hex(?), length(?), ? AS \"$emoji\", 3.5, 2147483648, NULL, x''").use { st ->
                st.setString(1, emoji)
                st.setString(2, emoji)
                st.setString(3, "$emoji\u0000end")
                st.executeQuery().use {
                    assertTrue(it.next())
                    assertEquals("F09F9880", it.getString(1))
                    assertEquals(1, it.getInt(2))
                    assertEquals("$emoji\u0000end", it.getString(emoji))
                    for (i in 4..5) {
                        assertFailsWith<SQLException> { it.getInt(i) }
                        assertTrue(!it.wasNull())
                    }
                    assertEquals(0, it.getInt(6))
                    assertTrue(it.wasNull())
                    assertContentEquals(byteArrayOf(), it.getBytes(7))
                }
            }
        }
    }

    @Test
    fun batchesSnapshotBuffersAndReportPartialSuccess() {
        openConnection(temp.resolve("buffers.db").toString()).use { db ->
            db.createStatement().use { it.execute("CREATE TABLE t(x BLOB UNIQUE)") }
            db.prepareStatement("INSERT INTO t VALUES(?)").use { ps ->
                val bytes = byteArrayOf(1)
                ps.setBytes(1, bytes)
                ps.addBatch()
                bytes[0] = 2
                ps.setBytes(1, bytes)
                repeat(2) { ps.addBatch() }
                val error = assertFailsWith<BatchUpdateException> { ps.executeBatch() }
                assertContentEquals(intArrayOf(1, 1), error.updateCounts)
                assertTrue(ps.executeBatch().isEmpty())
            }
            assertEquals(2, queryCount(db, "t"))
        }
    }

    @Test
    fun idleManualTransactionDoesNotBlockAnotherWriter() {
        val file = temp.resolve("writers.db").toString()
        openConnection(file).use { first ->
            first.createStatement().use { it.execute("CREATE TABLE t(x)") }
            openConnectionWithKeyBytes(file, "integration-secret".encodeToByteArray()).use { second ->
                first.autoCommit = false
                for (commit in listOf(true, false)) {
                    first.createStatement().use { it.execute("INSERT INTO t VALUES(1)") }
                    if (commit) first.commit() else first.rollback()
                    second.createStatement().use { assertEquals(1, it.executeUpdate("INSERT INTO t VALUES(2)")) }
                }
            }
        }
    }

    @Test
    fun uncommittedWriterBlocksRotationAndRollsBackOnClose() {
        val file = temp.resolve("rollback.db").toString()
        val original = "integration-secret".encodeToByteArray()
        val next = "rotated".encodeToByteArray()
        openConnection(file).use { connection ->
            connection.createStatement().use { it.execute("CREATE TABLE t(x)") }
            connection.autoCommit = false
            connection.createStatement().use { it.execute("INSERT INTO t VALUES(1)") }
            assertFailsWith<SQLException> { SqlCipherDriver.rekey(file, original, next) }
        }
        SqlCipherDriver.rekey(file, original, next)
        openConnectionWithKeyBytes(file, next).use { assertEquals(0, queryCount(it, "t")) }
    }

    @Test
    fun preparedStatement_batch_double_blob_shouldWork() {
        val dbPath = temp.resolve("batch-test.db").toString()

        openConnection(dbPath).use { connection ->
            connection.createStatement().use { st ->
                st.execute("DROP TABLE IF EXISTS metrics")
                st.execute(
                    """
                    CREATE TABLE metrics(
                        id INTEGER PRIMARY KEY,
                        name TEXT NOT NULL,
                        score REAL NOT NULL,
                        payload BLOB
                    )
                    """.trimIndent()
                )
            }

            connection.prepareStatement("INSERT INTO metrics(name, score, payload) VALUES (?, ?, ?)").use { ps ->
                ps.setString(1, "a")
                ps.setDouble(2, 1.5)
                ps.setBytes(3, byteArrayOf(1, 2, 3))
                ps.addBatch()

                ps.setString(1, "b")
                ps.setDouble(2, 2.5)
                ps.setBytes(3, byteArrayOf(9, 8))
                ps.addBatch()

                val counts = ps.executeBatch()
                assertContentEquals(intArrayOf(1, 1), counts)
            }

            connection.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*), CAST(SUM(score) AS INT), SUM(length(payload)) FROM metrics").use { rs ->
                    rs.next()
                    assertEquals(2, rs.getInt(1))
                    assertEquals(4, rs.getInt(2))
                    assertEquals(5, rs.getInt(3))
                }
            }
        }
    }

    @Test
    fun transaction_commit_rollback_shouldRespectAutoCommitMode() {
        val dbPath = temp.resolve("tx-test.db").toString()

        openConnection(dbPath).use { connection ->
            connection.createStatement().use { st ->
                st.execute("DROP TABLE IF EXISTS tx_test")
                st.execute("CREATE TABLE tx_test(id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
            }

            assertFailsWith<Exception> {
                connection.commit()
            }

            connection.autoCommit = false
            connection.createStatement().use { st ->
                st.execute("INSERT INTO tx_test(value) VALUES ('first')")
            }
            connection.rollback()

            assertEquals(0, queryCount(connection, "tx_test"))

            connection.createStatement().use { st ->
                st.execute("INSERT INTO tx_test(value) VALUES ('second')")
            }
            connection.commit()

            assertEquals(1, queryCount(connection, "tx_test"))

            connection.autoCommit = true
            connection.createStatement().use { st ->
                st.execute("INSERT INTO tx_test(value) VALUES ('third')")
            }

            assertEquals(2, queryCount(connection, "tx_test"))
        }
    }

    @Test
    fun transaction_savepoints_shouldWork_whenAutoCommitDisabled() {
        val dbPath = temp.resolve("savepoint-test.db").toString()

        openConnection(dbPath).use { connection ->
            connection.createStatement().use { st ->
                st.execute("DROP TABLE IF EXISTS sp_test")
                st.execute("CREATE TABLE sp_test(id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
            }

            connection.autoCommit = false

            connection.createStatement().use { st ->
                st.execute("INSERT INTO sp_test(value) VALUES ('base')")
            }

            val sp = connection.setSavepoint("after_base")

            connection.createStatement().use { st ->
                st.execute("INSERT INTO sp_test(value) VALUES ('temp_1')")
                st.execute("INSERT INTO sp_test(value) VALUES ('temp_2')")
            }

            connection.rollback(sp)
            connection.releaseSavepoint(sp)
            connection.commit()

            assertEquals(1, queryCount(connection, "sp_test"))
        }
    }

    @Test
    fun resultSet_metadata_and_null_semantics_shouldWork() {
        val dbPath = temp.resolve("meta-null-test.db").toString()

        openConnection(dbPath).use { connection ->
            connection.createStatement().use { st ->
                st.execute("DROP TABLE IF EXISTS meta_test")
                st.execute("CREATE TABLE meta_test(id INTEGER PRIMARY KEY, note TEXT, amount REAL)")
                st.execute("INSERT INTO meta_test(id, note, amount) VALUES (1, NULL, 3.5)")
            }

            connection.createStatement().use { st ->
                st.executeQuery("SELECT id, note, amount FROM meta_test").use { rs ->
                    val md = rs.metaData
                    assertEquals(3, md.columnCount)
                    assertEquals("id", md.getColumnName(1))
                    assertEquals("note", md.getColumnLabel(2))
                    assertEquals("amount", md.getColumnName(3))

                    rs.next()
                    assertEquals(1, rs.getInt("id"))
                    assertEquals(null, rs.getString("note"))
                    assertEquals(true, rs.wasNull())
                    assertEquals(3.5, rs.getDouble("amount"))
                    assertEquals(false, rs.wasNull())
                }
            }
        }
    }

    @Test
    fun resultSet_blob_and_object_type_mapping_shouldWork() {
        val dbPath = temp.resolve("blob-object-test.db").toString()

        openConnection(dbPath).use { connection ->
            connection.createStatement().use { st ->
                st.execute("DROP TABLE IF EXISTS obj_test")
                st.execute("CREATE TABLE obj_test(id INTEGER PRIMARY KEY, score REAL, payload BLOB, note TEXT)")
            }

            connection.prepareStatement("INSERT INTO obj_test(id, score, payload, note) VALUES (?, ?, ?, ?)").use { ps ->
                ps.setInt(1, 1)
                ps.setDouble(2, 2.75)
                ps.setBytes(3, byteArrayOf(7, 8, 9))
                ps.setString(4, "hello")
                assertEquals(1, ps.executeUpdate())
            }

            connection.createStatement().use { st ->
                st.executeQuery("SELECT id, score, payload, note FROM obj_test").use { rs ->
                    val md = rs.metaData
                    assertEquals(4, md.columnCount)
                    assertEquals("id", md.getColumnName(1))
                    assertEquals("score", md.getColumnLabel(2))
                    assertEquals("payload", md.getColumnName(3))

                    rs.next()
                    assertEquals(1L, rs.getObject("id"))
                    assertEquals(2.75, rs.getObject("score"))
                    assertContentEquals(byteArrayOf(7, 8, 9), assertNotNull(rs.getBytes("payload")))
                    assertEquals("hello", rs.getObject("note"))
                }
            }
        }
    }

    @Test
    fun keyBytes_and_rekey_flow_shouldWork() {
        val dbPath = temp.resolve("rekey-test.db").toString()

        val oldKey = "phase2-old-secret".encodeToByteArray()
        val newKey = "phase2-new-secret".encodeToByteArray()

        openConnectionWithKeyBytes(dbPath, oldKey, create = true).use { connection ->
            connection.createStatement().use { st ->
                st.execute("CREATE TABLE IF NOT EXISTS secure_data(id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
                st.execute("INSERT INTO secure_data(value) VALUES ('row-1')")
            }

            assertFailsWith<SQLException> { SqlCipherDriver.rekey(dbPath, oldKey, newKey) }
        }

        val before = Files.readAllBytes(java.nio.file.Path.of(dbPath))
        assertFailsWith<SQLException> { SqlCipherDriver.rekey(dbPath, "wrong".encodeToByteArray(), newKey) }
        assertContentEquals(before, Files.readAllBytes(java.nio.file.Path.of(dbPath)))
        assertFailsWith<SQLException> { SqlCipherDriver.rekey(dbPath, oldKey, byteArrayOf()) }
        SqlCipherDriver.rekey(dbPath, oldKey, newKey)
        assertFailsWith<SQLException> { openConnectionWithKeyBytes(dbPath, oldKey) }

        openConnectionWithKeyBytes(dbPath, newKey).use { connection ->
            connection.createStatement().use { st ->
                st.executeQuery("SELECT COUNT(*) FROM secure_data").use { rs ->
                    rs.next()
                    assertEquals(1, rs.getInt(1))
                }
            }
        }
    }

    @Test
    fun keyBytes_property_shouldBeZeroized_afterConnect() {
        val dbPath = temp.resolve("key-bytes-zeroize.db").toString()

        val keyBytes = "phase2-zeroize-secret".encodeToByteArray()
        val props = Properties().apply {
            put(SqlCipherJdbcProperties.KEY_BYTES, keyBytes)
            put(SqlCipherJdbcProperties.CREATE, true)
        }

        DriverManager.getConnection("jdbc:sqlcipher:$dbPath", props).use { connection ->
            connection.createStatement().use { st ->
                st.execute("CREATE TABLE IF NOT EXISTS t(id INTEGER PRIMARY KEY)")
            }
        }

        assertTrue(keyBytes.all { it == 0.toByte() })
        assertEquals(null, props[SqlCipherJdbcProperties.KEY_BYTES])
        assertFailsWith<SQLException> { DriverManager.getConnection("jdbc:sqlcipher:${temp.resolve("reused.db")}", props) }
    }

    @Test
    fun keyBytes_property_shouldNotBeScrubbed_whenDisabled() {
        val dbPath = temp.resolve("key-bytes-no-scrub.db").toString()

        val keyBytes = "phase3-no-scrub-secret".encodeToByteArray()
        val keyBytesOriginal = keyBytes.copyOf()
        val props = Properties().apply {
            put(SqlCipherJdbcProperties.KEY_BYTES, keyBytes)
            put(SqlCipherJdbcProperties.CREATE, true)
            put(SqlCipherJdbcProperties.SCRUB_KEY_MATERIAL_AFTER_CONNECT, false)
        }

        DriverManager.getConnection("jdbc:sqlcipher:$dbPath", props).use { connection ->
            connection.createStatement().use { st ->
                st.execute("CREATE TABLE IF NOT EXISTS t(id INTEGER PRIMARY KEY)")
            }
        }

        assertContentEquals(keyBytesOriginal, keyBytes)
        assertContentEquals(keyBytesOriginal, props[SqlCipherJdbcProperties.KEY_BYTES] as ByteArray)
    }

    @Test
    fun legacyProfilesAndAmbiguousKeysAreRejected() {
        val dbPath = temp.resolve("pragma-overrides.db").toString()

        val props = Properties().apply {
            setProperty(SqlCipherJdbcProperties.KEY, "pragma-secret")
            put("create", true)
            setProperty("sqlcipher.pragma.cipherCompatibility", "3")
        }
        assertFailsWith<SQLException> { DriverManager.getConnection("jdbc:sqlcipher:$dbPath", props) }
        props.remove("sqlcipher.pragma.cipherCompatibility")
        props.setProperty("key", "ambiguous")
        props.put("keyBytes", byteArrayOf(65))
        assertFailsWith<SQLException> { DriverManager.getConnection("jdbc:sqlcipher:$dbPath", props) }
        assertTrue(Files.notExists(java.nio.file.Path.of(dbPath)))
    }

    @Test
    fun wrong_key_failure_shouldNotLeak_key_material_and_shouldHave_sqlstate() {
        val dbPath = temp.resolve("no-key-leak.db").toString()

        openConnectionWithKeyBytes(dbPath, "real-secret-value".encodeToByteArray(), create = true).use { connection ->
            connection.createStatement().use { st ->
                st.execute("CREATE TABLE IF NOT EXISTS t(id INTEGER PRIMARY KEY, value TEXT NOT NULL)")
                st.execute("INSERT INTO t(value) VALUES ('ok')")
            }
        }

        val wrongKey = "very-secret-user-input"
        val ex = assertFailsWith<SQLException> {
            openConnectionWithKeyBytes(dbPath, wrongKey.encodeToByteArray())
        }

        assertNull(ex.message?.takeIf { it.contains(wrongKey) })
        assertTrue(ex.sqlState.isNotBlank())
    }

    private fun openConnection(dbPath: String): Connection {
        val props = Properties().apply {
            setProperty("key", "integration-secret")
            put("create", true)
        }

        return DriverManager.getConnection("jdbc:sqlcipher:$dbPath", props)
    }

    private fun queryCount(connection: Connection, table: String): Int {
        connection.createStatement().use { st ->
            st.executeQuery("SELECT COUNT(*) FROM $table").use { rs ->
                rs.next()
                return rs.getInt(1)
            }
        }
    }

    private fun openConnectionWithKeyBytes(dbPath: String, key: ByteArray, create: Boolean = false): Connection {
        val keyCopy = key.copyOf()
        val props = Properties().apply {
            put(SqlCipherJdbcProperties.KEY_BYTES, keyCopy)
            put(SqlCipherJdbcProperties.CREATE, create)
        }

        return DriverManager.getConnection("jdbc:sqlcipher:$dbPath", props)
    }
}
