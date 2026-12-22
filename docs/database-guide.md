# SQLCipher database guide

[Kotlin quick start](../README.md#kotlin-quick-start) | [Integration guides](integrations.md) | [Build and test](building.md)

## Create and reopen a database

Use `SqlCipherDatabaseFactory.create(path, passphrase)` for a new file in an existing directory. For normal launches use `open(path, passphrase)`. Both verify SQLCipher and read the schema before returning. Use a stable local filesystem path. On Android, relative names resolve through the application context's database directory.

SQLCipher protects database contents at rest. An application that has opened the file can read the data. Keep passphrases, query results and decrypted exports out of logs and crash reports.

## Manage passphrases

- Use a nonempty UTF-8 passphrase. The byte-array overload takes encoded text, not a raw encryption key. Embedded NULs, invalid UTF-8 and SQLCipher raw-key literals are rejected.
- Retrieve secrets from platform-protected storage. The library does not store a recoverable copy for you. Plan backup and recovery before creating user data.
- The direct Kotlin API leaves the caller's arrays intact. Wipe them with `fill(0)` in `finally` after their last use. Strings are immutable; clearing temporary arrays cannot erase all copies in a VM or native provider.
- The [Room driver](integrations.md#room-3) holds its own copy until closed. [JDBC](integrations.md#jdbc-connections) clears key properties by default.

## Queries and transactions

Use `use` to close a handle even on exceptions. Bind values with `?` parameters and keep SQL structure in trusted application code. Supply one statement per call.

| Operation | Contract |
| --- | --- |
| `execute` | DDL and writes without result columns |
| `query` | Materializes rows; read zero-based columns with `long`, `double`, `string`, `bytes` or indexed access. SQL NULL maps to Kotlin `null`. |
| `querySingleColumn` | Returns the first column of each row as a nullable string |
| `transaction` | Commits on normal return and rolls back on an exception. Use one thread, without nesting or manual transaction SQL. |

For portable SQL, keep reads and writes separate. The direct Android API rejects `RETURNING`. Use the factory for passphrase changes rather than SQL PRAGMAs. Use separate handles rather than `ATTACH`.

## Rotate a passphrase

1. Verify a restorable backup and keep both passphrases available.
2. Stop database work, including background queries. Close every handle, Room database and adapter that uses the file.
3. Call `SqlCipherDatabaseFactory.rekey(path, oldKey, newKey)`. It checks the existing database with the old key, rotates, then opens a fresh connection with the new key.
4. Reopen from the app and read a known record before retiring the old passphrase. Retain the keys required for any older backups.

The library coordinates access through a sibling `.sqlcipher-lock` file. Keep it in place while the database is in use. External SQLite tools do not participate in this locking protocol.
