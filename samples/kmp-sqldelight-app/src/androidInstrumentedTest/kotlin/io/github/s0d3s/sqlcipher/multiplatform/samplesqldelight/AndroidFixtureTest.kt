package io.github.s0d3s.sqlcipher.multiplatform.samplesqldelight

import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherDatabaseFactory
import io.github.s0d3s.sqlcipher.multiplatform.api.supportDatabase
import org.junit.Assert.assertThrows
import org.junit.Test
import java.sql.SQLException

class AndroidFixtureTest {
    @Test
    fun exchangeEncryptedDatabases() {
        val context = InstrumentationRegistry.getInstrumentation().context
        val factory = SqlCipherDatabaseFactory
        factory.initialize(context)
        val imported = context.filesDir.resolve("jvm.db")
        context.assets.open("jvm.db").use { input -> imported.outputStream().use { input.copyTo(it) } }
        verifyFixture(imported.path, ROTATED_KEY)
        factory.rekey(imported.path, ROTATED_KEY, FIXTURE_KEY)
        verifyFixture(imported.path, FIXTURE_KEY)
        factory.open(imported.path, FIXTURE_KEY).use { db ->
            assertThrows(IllegalStateException::class.java) {
                db.transaction {
                    execute("UPDATE users SET name=? WHERE id=?", "rollback", 1)
                    error("rollback")
                }
            }
            check(db.query("SELECT name FROM users WHERE id=?", 1).single().string(0) == MARKER)
        }
        val damaged = context.filesDir.resolve("damaged.db")
        val invalid = ByteArray(4096) { 42 }
        damaged.writeBytes(invalid)
        assertThrows(android.database.sqlite.SQLiteException::class.java) { factory.open(damaged.path, FIXTURE_KEY) }
        check(damaged.readBytes().contentEquals(invalid))

        val file = context.filesDir.resolve("android.db")
        if (file.exists()) check(file.delete())
        val path = file.path
        assertThrows(SQLException::class.java) { factory.create(path, "") }
        assertThrows(SQLException::class.java) { factory.create(path, byteArrayOf(-1)) }
        assertThrows(SQLException::class.java) { factory.rekey(path, FIXTURE_KEY, ROTATED_KEY) }
        check(!file.exists())
        factory.create(path, FIXTURE_KEY).use { db ->
            assertThrows(SQLException::class.java) { factory.rekey(path, FIXTURE_KEY, ROTATED_KEY) }
            AndroidSqliteDriver(db.supportDatabase).use { migrateAndCheck(it) }
        }
        val original = file.readBytes()
        assertThrows(android.database.sqlite.SQLiteException::class.java) {
            factory.rekey(path, "wrong", ROTATED_KEY)
        }
        check(file.readBytes().contentEquals(original))
        factory.rekey(path, FIXTURE_KEY, ROTATED_KEY)
        assertThrows(android.database.sqlite.SQLiteException::class.java) { factory.open(path, FIXTURE_KEY) }
        verifyFixture(path, ROTATED_KEY)
    }
}
