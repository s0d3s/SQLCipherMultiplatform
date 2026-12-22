package io.github.s0d3s.sqlcipher.multiplatform.samplesqldelight

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherDatabaseFactory
import io.github.s0d3s.sqlcipher_multiplatform_jdbc.SqlCipherJdbcProperties
import java.io.File
import java.sql.DriverManager
import java.sql.SQLException
import java.util.Properties

fun main(args: Array<String>) {
    verifyPlaintextIsPreserved()
    val file = File(args.first())
    file.parentFile.mkdirs()
    if (file.exists()) check(file.delete())
    val path = file.absolutePath
    SqlCipherDatabaseFactory.create(path, FIXTURE_KEY).close()
    val bytes = FIXTURE_KEY.encodeToByteArray()
    try {
        val props = Properties().apply {
            put(SqlCipherJdbcProperties.KEY_BYTES, bytes)
            put(SqlCipherJdbcProperties.SCRUB_KEY_MATERIAL_AFTER_CONNECT, false)
        }
        JdbcSqliteDriver("jdbc:sqlcipher:$path", props).use { migrateAndCheck(it) }
    } finally {
        bytes.fill(0)
    }
    verifyFixture(path, FIXTURE_KEY)
    SqlCipherDatabaseFactory.rekey(path, FIXTURE_KEY, ROTATED_KEY)
    verifyFixture(path, ROTATED_KEY)
    try {
        SqlCipherDatabaseFactory.open(path, FIXTURE_KEY).close()
        error("Old passphrase was accepted")
    } catch (e: SQLException) {
        check(e.errorCode == 26) { "Unexpected open failure: ${e.sqlState}" }
    }
    check(!file.readBytes().decodeToString().contains(MARKER))
    java.nio.file.Files.deleteIfExists(File("$path.sqlcipher-lock").toPath())
    args.getOrNull(1)?.let { androidPath ->
        verifyFixture(androidPath, ROTATED_KEY)
        SqlCipherDatabaseFactory.rekey(androidPath, ROTATED_KEY, FIXTURE_KEY)
        verifyFixture(androidPath, FIXTURE_KEY)
    }
    println("SQLDelight migration, transaction and encrypted fixture checks passed")
}

private fun verifyPlaintextIsPreserved() {
    val dir = kotlin.io.path.createTempDirectory("sqlcipher-plaintext")
    val file = dir.resolve("control.db")
    try {
        DriverManager.getConnection("jdbc:sqlite:$file").use { db ->
            db.createStatement().use { it.execute("CREATE TABLE control(id INTEGER)") }
        }
        val original = java.nio.file.Files.readAllBytes(file)
        try {
            SqlCipherDatabaseFactory.open(file.toString(), FIXTURE_KEY).close()
            error("Plain SQLite database accepted")
        } catch (error: SQLException) {
            check(error.errorCode == 26)
        }
        check(original.contentEquals(java.nio.file.Files.readAllBytes(file)))
    } finally {
        java.nio.file.Files.deleteIfExists(file)
        java.nio.file.Files.deleteIfExists(dir.resolve("control.db.sqlcipher-lock"))
        java.nio.file.Files.delete(dir)
    }
}
