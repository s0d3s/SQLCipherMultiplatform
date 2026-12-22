package io.github.s0d3s.sqlcipher.internal

import java.sql.SQLException

// SQLCipher handles certain PRAGMAs during prepare. Reject them before preparing any user SQL.
private val tokens = Regex("""--[^\n]*|/\*[\s\S]*?(?:\*/|\z)|'(?:''|[^'])*'|"(?:""|[^"])*"|`(?:``|[^`])*`|\[[^]]*]|[\w]+|[^\s\uFEFF]""")

internal fun validateSql(sql: String, android: Boolean = false) {
    if ('\u0000' in sql) throw SQLException("Embedded NUL in SQL")
    val parts = tokens.findAll(sql).map { it.value }
        .filterNot { it.startsWith("--") || it.startsWith("/*") }
        .iterator()
    fun next() = if (parts.hasNext()) parts.next() else null
    val first = next()?.uppercase() ?: throw SQLException("Empty SQL")
    if (first == "ATTACH" || first == "DETACH") throw SQLException("Only one encrypted database is supported")
    if (first == "PRAGMA") {
        var pragma = next()
        var op = next()
        if (op == ".") {
            pragma = next()
            op = next()
        }
        val name = pragma?.trim('\'', '"', '`', '[', ']')?.lowercase().orEmpty()
        if (name == "key" || name == "rekey" || name == "hexkey" || name == "hexrekey" ||
            name == "kdf_iter" || name.startsWith("cipher") && (op == "=" || op == "(" || name == "cipher_migrate")
        ) throw SQLException("Use the encrypted database factory for keying and rotation")
        if (op == ";" && parts.hasNext()) throw SQLException("SQL scripts are not supported")
    }
    if (first == ";") throw SQLException("Expected one SQL statement")
    if (android) {
        while (parts.hasNext()) {
            val part = parts.next()
            if (part == ";" && parts.hasNext()) throw SQLException("SQL scripts are not supported")
            if (part.equals("returning", true)) throw SQLException("RETURNING is not supported on Android")
        }
    }
}
