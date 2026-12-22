package io.github.s0d3s.sqlcipher.multiplatform.samplesqldelight

import app.cash.sqldelight.db.SqlDriver
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherDatabaseFactory
import io.github.s0d3s.sqlcipher.multiplatform.samplesqldelight.db.SampleDatabase

internal const val FIXTURE_KEY = "test-\u00e9-\uD83D\uDE00"
internal const val ROTATED_KEY = "rotated-\u03bb"
internal const val MARKER = "fixture-\uD83D\uDE00"

internal fun migrateAndCheck(driver: SqlDriver) {
    driver.execute(null, "CREATE TABLE users(id INTEGER NOT NULL PRIMARY KEY, name TEXT NOT NULL, age INTEGER NOT NULL)", 0)
    SampleDatabase.Schema.migrate(driver, 1, SampleDatabase.Schema.version)
    val db = SampleDatabase(driver)
    val queries = db.crudSampleQueries
    db.transaction {
        queries.insertUser(1, MARKER, 30)
        queries.insertTask(1, "CREATE", 0)
        queries.insertTask(1, "DELETE", 0)
        queries.markTaskDoneByTitle("CREATE")
        queries.deleteTaskByTitle("DELETE")
    }
    db.transaction {
        queries.insertUser(2, "rolled-back", 1)
        rollback()
    }
    check(queries.usersCount().executeAsOne() == 1L)
    check(queries.doneTasksCount().executeAsOne() == 1L)
    check(queries.allTaskTitles().executeAsList() == listOf("CREATE"))
}

internal fun verifyFixture(path: String, key: String) {
    SqlCipherDatabaseFactory.open(path, key).use { db ->
        val row = db.query("SELECT name, age, ?, ?, NULL FROM users WHERE id=?", byteArrayOf(1, 2), 3.5, 1).single()
        check(row.string(0) == MARKER && row.long(1) == 30L)
        check(row.bytes(2)!!.contentEquals(byteArrayOf(1, 2)) && row.double(3) == 3.5 && row[4] == null)
        check(db.querySingleColumn("SELECT title FROM tasks") == listOf("CREATE"))
    }
}
