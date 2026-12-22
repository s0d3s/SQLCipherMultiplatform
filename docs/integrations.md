# Encrypted SQLite with Room, SQLDelight and JDBC

[Install the KMP library](../README.md#install) | [Build the samples](building.md) | [Keys and recovery](database-guide.md)

Use the same library version across all modules. The examples below use the [local build](building.md#install-the-development-build) from this revision. On Android, initialize `SqlCipherDatabaseFactory` with the application context before opening a database.

## Room 3

The KMP artifact exposes `io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherSQLiteDriver` through AndroidX SQLite 2.7.1. The application supplies Room and KSP. The [sample build](../samples/kmp-room-app/build.gradle.kts) uses Room 3.0.3 and KSP 2.3.16:

```kotlin
plugins {
    // Alongside your Kotlin Multiplatform and Android plugins
    id("com.google.devtools.ksp") version "2.3.16"
}

kotlin {
    sourceSets.commonMain.dependencies {
        implementation("androidx.room3:room3-runtime:3.0.3")
        implementation("androidx.sqlite:sqlite-async:2.7.1")
        implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    }
}

dependencies {
    add("kspJvm", "androidx.room3:room3-compiler:3.0.3")
    add("kspAndroid", "androidx.room3:room3-compiler:3.0.3")
}
```

1. Define the entity, DAO, `@Database` and `@ConstructedBy` constructor in shared code. See [NotesDatabase.kt](../samples/kmp-room-app/src/commonMain/kotlin/io/github/s0d3s/sqlcipher/room/sample/NotesDatabase.kt).
2. Create the builder with a persistent file path in the [JVM entry point](../samples/kmp-room-app/src/jvmMain/kotlin/io/github/s0d3s/sqlcipher/room/sample/Main.kt) or [Android entry point](../samples/kmp-room-app/src/androidInstrumentedTest/kotlin/io/github/s0d3s/sqlcipher/room/sample/RoomTest.kt).
3. Give the builder and driver to the sample's `buildDatabase` helper. It calls `setDriver`, configures the query context and registers the migration from schema 1 to 2.

For an existing notes database, this shared function scopes both resources to one operation:

```kotlin
import androidx.room3.RoomDatabase
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherSQLiteDriver

suspend fun readNotes(builder: RoomDatabase.Builder<NotesDatabase>, key: ByteArray): List<Note> =
    SqlCipherSQLiteDriver(key).use { driver ->
        val db = buildDatabase(builder, driver)
        try {
            db.notes().all()
        } finally {
            db.close()
        }
    }
```

For a long-lived app, keep one driver alongside the Room database rather than reopening for each query. Android uses the SQLCipher connection pool; Room manages JVM connections. The driver copies the passphrase, so clear the caller's bytes after construction when finished with them.

**First launch:** use `SqlCipherSQLiteDriver(key, createIfMissing = true)` to allow a new file. The default requires an existing encrypted file. Room opens lazily, so check a DAO read rather than treating `build()` as proof that the key worked. Schema migration and file encryption are separate operations.

**Rotation:** stop DAO work, close Room, close the driver, [rotate the key](database-guide.md#rotate-a-passphrase) and construct both objects again. The [shared smoke test](../samples/kmp-room-app/src/commonMain/kotlin/io/github/s0d3s/sqlcipher/room/sample/Smoke.kt) demonstrates the full sequence.

## SQLDelight

The [SQLDelight 2.4.1 sample](../samples/kmp-sqldelight-app/build.gradle.kts) shares its [schema and generated queries](../samples/kmp-sqldelight-app/src/commonMain/sqldelight/) and [migration and transaction checks](../samples/kmp-sqldelight-app/src/commonMain/kotlin/io/github/s0d3s/sqlcipher/multiplatform/samplesqldelight/Fixture.kt). Select the adapter in platform code.

### Android

Use `app.cash.sqldelight:android-driver:2.4.1`. Borrow `supportDatabase` from the owning encrypted handle. Keep the owner alive for the entire lifetime of the adapter.

```kotlin
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherDatabaseFactory
import io.github.s0d3s.sqlcipher.multiplatform.api.supportDatabase

SqlCipherDatabaseFactory.open(path, passphrase).use { db ->
    AndroidSqliteDriver(db.supportDatabase).use { driver ->
        // Pass driver to your generated database.
    }
}
```

See the [Android file exchange example](../samples/kmp-sqldelight-app/src/androidInstrumentedTest/kotlin/io/github/s0d3s/sqlcipher/multiplatform/samplesqldelight/AndroidFixtureTest.kt) for creation, opening and rotation.

### JVM

Use `app.cash.sqldelight:sqlite-driver:2.4.1`. The [JVM example](../samples/kmp-sqldelight-app/src/jvmMain/kotlin/io/github/s0d3s/sqlcipher/multiplatform/samplesqldelight/Main.kt) creates the encrypted file once, then opens `JdbcSqliteDriver` with `jdbc:sqlcipher:`. It also declares JDBC core for access to `SqlCipherJdbcProperties`.

SQLDelight can open multiple connections with the same properties. Give it a dedicated passphrase copy, set `scrubKeyMaterialAfterConnect=false` for those properties and wipe the copy in `finally` after closing the driver. The sample creates disposable fixtures; in an application, retain the existing file between launches.

## JDBC artifacts

For a Java or Kotlin/JVM application using just JDBC, choose **one** native module for the deployment host. The platform module brings in JDBC core and the Kotlin runtime. The full KMP JVM publication is designed to include all five native runtimes.

| Host ID | Gradle dependency for the local build |
| --- | --- |
| `windows-x64` | `io.github.s0d3s:sqlcipher-multiplatform-jdbc-windows-x64:0.0.0-local` |
| `linux-x64` | `io.github.s0d3s:sqlcipher-multiplatform-jdbc-linux-x64:0.0.0-local` |
| `linux-arm64` | `io.github.s0d3s:sqlcipher-multiplatform-jdbc-linux-arm64:0.0.0-local` |
| `macos-x64` | `io.github.s0d3s:sqlcipher-multiplatform-jdbc-macos-x64:0.0.0-local` |
| `macos-arm64` | `io.github.s0d3s:sqlcipher-multiplatform-jdbc-macos-arm64:0.0.0-local` |

For example, for a Windows x64 deployment:

```kotlin
dependencies {
    runtimeOnly("io.github.s0d3s:sqlcipher-multiplatform-jdbc-windows-x64:0.0.0-local")
}
```

Use `implementation` when importing driver-specific classes. The [standalone Java project](../samples/java-consumer/) demonstrates automatic discovery with only the platform dependency.

## JDBC connections

Use `DriverManager.getConnection("jdbc:sqlcipher:" + path, properties)` and pass exactly one of `keyBytes` (UTF-8 byte array) or `key` (string). For a new file, add `properties.setProperty("create", "true")`. Omit it when reopening. The driver clears supplied key properties and wipes the supplied key bytes by default, so use fresh properties for each connection.

The [JDBC example](../README.md#sqlcipher-jdbc-driver-for-java) uses a prepared query. JDBC column and parameter indices start at 1. Use `executeQuery` for rows, `executeUpdate` for non-row statements and `execute` when the shape varies, including `RETURNING`.

The driver supports forward-only results, prepared update batches, manual transactions and savepoints. When using manual transactions, commit or roll back before returning the connection. Integral getters reject fractional and out-of-range values. Unsupported features such as scrolling, generated keys and callable statements throw `SQLFeatureNotSupportedException`.
