<p align="center">
  <img src="assets/SQLCipherMultiplatform_banner.png" alt="SQLCipherMultiplatform" />
</p>

<h1 align="center">SQLCipherMultiplatform</h1>

<p align="center">
  <a href="https://central.sonatype.com/artifact/io.github.s0d3s/sqlcipher-multiplatform"><img alt="Maven Central release" src="https://img.shields.io/maven-central/v/io.github.s0d3s/sqlcipher-multiplatform?label=Maven%20Central"></a>
  <a href="https://github.com/s0d3s/SQLCipherMultiplatform/actions/workflows/ci.yml"><img alt="Build and tests" src="https://github.com/s0d3s/SQLCipherMultiplatform/actions/workflows/ci.yml/badge.svg"></a>
  <a href="LICENSE"><img alt="Apache License 2.0" src="https://img.shields.io/github/license/s0d3s/SQLCipherMultiplatform"></a>
</p>

**SQLCipherMultiplatform provides encrypted SQLite for Kotlin Multiplatform (KMP).** Share database code between Android apps and JVM applications running on [Windows, Linux and macOS](#platforms).

Keep your Room DAOs, SQLDelight schema or JDBC queries. [SQLCipher](https://www.zetetic.net/sqlcipher/) encrypts the database file at rest, so your application can still query, index and join columns using ordinary SQL.

[Kotlin quick start](#kotlin-quick-start) | [Choose an integration](#choose-an-integration) | [Key rotation](#passphrases-and-key-rotation) | [FAQ](#encrypted-sqlite-faq)

## Install

The examples use the **development build**. [Install this revision locally](docs/building.md#install-the-development-build), then add the dependency to `commonMain`:

```kotlin
kotlin {
    sourceSets.commonMain.dependencies {
        implementation("io.github.s0d3s:sqlcipher-multiplatform:0.0.0-local")
    }
}
```

For [Maven Central](https://central.sonatype.com/artifact/io.github.s0d3s/sqlcipher-multiplatform) packages, match the version to its [release notes](https://github.com/s0d3s/SQLCipherMultiplatform/releases).

## Choose an integration

| Start with | What you can do | Runnable example |
| --- | --- | --- |
| [Kotlin API](#kotlin-quick-start) | Bind values, read typed rows and rotate passphrases | [Encrypted CRUD](samples/kmp-basic-app/) |
| [Room 3](#encrypt-a-room-3-database-with-sqlcipher) | Add encryption through AndroidX `SQLiteDriver` | [DAOs, Flow and migrations](samples/kmp-room-app/) |
| [SQLDelight](#sqldelight-encryption-on-android-and-jvm) | Share generated queries between Android and JVM | [Encrypted file exchange](samples/kmp-sqldelight-app/) |
| [Java and JDBC](#sqlcipher-jdbc-driver-for-java) | Connect to encrypted SQLite from desktop and server apps | [Java 17 consumer](samples/java-consumer/) |

## Kotlin quick start

**Android:** initialize SQLCipher once in `Application.onCreate()`.

```kotlin
SqlCipherDatabaseFactory.initialize(applicationContext)
```

**Shared Kotlin code:** use a new file path and a nonempty UTF-8 passphrase from secure storage. This function creates an encrypted database, writes a note in a transaction, then reopens the file and returns **`Hello KMP`**.

```kotlin
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherDatabaseFactory

fun createAndReadNote(path: String, passphrase: ByteArray): String {
    SqlCipherDatabaseFactory.create(path, passphrase).use { db ->
        db.transaction {
            execute("CREATE TABLE notes(id INTEGER PRIMARY KEY, body TEXT NOT NULL)")
            execute("INSERT INTO notes(id, body) VALUES (?, ?)", 1, "Hello KMP")
        }
    }

    return SqlCipherDatabaseFactory.open(path, passphrase).use { db ->
        val row = db.query("SELECT body FROM notes WHERE id = ?", 1).single()
        checkNotNull(row.string(0))
    }
}
```

Use `create` once and `open` on subsequent launches. Each open verifies encryption and reads the schema before returning a handle.

To check CRUD, encryption at rest and wrong-key rejection, follow the [build prerequisites](docs/building.md#prerequisites) and run this command (`.\gradlew.bat` on Windows):

```bash
./gradlew :samples:kmp-basic-app:verifySample
```

## Encrypt a Room 3 database with SQLCipher

Pass `SqlCipherSQLiteDriver` to your Room builder for an encrypted database on Android or JVM. The KMP library includes the AndroidX SQLite driver. Room and KSP stay in your application.

```kotlin
import io.github.s0d3s.sqlcipher.multiplatform.api.SqlCipherSQLiteDriver

val driver = SqlCipherSQLiteDriver(passphrase)
val database = builder.setDriver(driver).build()
```

For first launch, opt into `createIfMissing = true`. Keep the driver alive while Room uses it, then close the database before the driver.

[Room 3.0.3 setup and migrations](docs/integrations.md#room-3) | [Shared DAO example](samples/kmp-room-app/src/commonMain/kotlin/io/github/s0d3s/sqlcipher/room/sample/NotesDatabase.kt)

## SQLDelight encryption on Android and JVM

Keep your SQLDelight schema and generated queries in `commonMain`. Only the driver setup changes by platform:

- **Android:** pass the encrypted connection's `supportDatabase` to `AndroidSqliteDriver`.
- **JVM:** pass the `jdbc:sqlcipher:` URL and key properties to `JdbcSqliteDriver`.

[SQLDelight setup](docs/integrations.md#sqldelight) | [Shared migration and rollback example](samples/kmp-sqldelight-app/src/commonMain/kotlin/io/github/s0d3s/sqlcipher/multiplatform/samplesqldelight/Fixture.kt)

## SQLCipher JDBC driver for Java

Choose the [JDBC artifact for your host](docs/integrations.md#jdbc-artifacts). Java's `DriverManager` discovers the driver from the classpath. Use the `jdbc:sqlcipher:` URL to read the note created in the [Kotlin quick start](#kotlin-quick-start):

```java
var properties = new java.util.Properties();
properties.put("keyBytes", passphrase.clone());
try (var db = java.sql.DriverManager.getConnection("jdbc:sqlcipher:" + path, properties);
     var query = db.prepareStatement("SELECT body FROM notes WHERE id = ?")) {
    query.setLong(1, 1);
    try (var rows = query.executeQuery()) {
        if (rows.next()) System.out.println(rows.getString(1));
    }
}
```

Set `create=true` for a new file. Use fresh properties per connection: the driver clears the supplied key bytes by default.

[JDBC bindings and transactions](docs/integrations.md#jdbc-connections) | [Standalone Java example](samples/java-consumer/src/main/java/Consumer.java)

## Platforms

| Runtime | Architectures | Setup |
| --- | --- | --- |
| Android API 24+ | arm64-v8a, armeabi-v7a, x86_64, x86 | Initialize once with the application context |
| Windows JVM | x64 | Java 17+ |
| Linux JVM | x64, arm64 | Java 17+ |
| macOS JVM | x64, arm64 | Java 17+ |

This build uses SQLCipher 4.22.0 with SQLite 3.55.0 and OpenSSL 3.5.10 on JVM. See [platform checks](docs/building.md#platform-checks) for Android 16 KB page sizes, native packaging and database exchange.

## Passphrases and key rotation

- Keep passphrases in platform-protected storage. Clear caller-owned byte arrays after their last use.
- If opening fails, preserve the file and check the path, passphrase and database settings.
- To rotate a passphrase, close all connections and call `SqlCipherDatabaseFactory.rekey(path, oldKey, newKey)`. Keep the old key until you reopen with the new one and read known data.

[Passphrase storage](docs/database-guide.md#manage-passphrases) | [Key rotation and backup checklist](docs/database-guide.md#rotate-a-passphrase)

## Encrypted SQLite FAQ

### How can I verify that SQLCipher encryption is active?

Run `PRAGMA cipher_status` on the open connection. A result of `1` indicates active encryption. The [Room sample](samples/kmp-room-app/src/commonMain/kotlin/io/github/s0d3s/sqlcipher/room/sample/Smoke.kt) also reads a known record, rotates the passphrase and checks that the old one is rejected.

### Can Android and JVM apps share an encrypted SQLite file?

Yes, with matching SQLCipher settings and the same passphrase bytes. The SQLDelight example shows how to [open a JVM-created database on Android](samples/kmp-sqldelight-app/src/androidInstrumentedTest/kotlin/io/github/s0d3s/sqlcipher/multiplatform/samplesqldelight/AndroidFixtureTest.kt) and [read an Android-created database on JVM](samples/kmp-sqldelight-app/src/jvmMain/kotlin/io/github/s0d3s/sqlcipher/multiplatform/samplesqldelight/Main.kt).

### When does Room verify the passphrase?

Room opens connections lazily. A successful `build()` creates the Room instance; run a DAO query to confirm that the passphrase opens the expected database.

### Do application users need to install SQLCipher separately?

No. Gradle pulls in `net.zetetic:sqlcipher-android` for Android, and JVM runtime artifacts bundle the native libraries. The [native build tools](docs/building.md#prerequisites) are for compiling this repository from source.

## Help and contributing

[Build and run the samples](docs/building.md) | [CI results](https://github.com/s0d3s/SQLCipherMultiplatform/actions/workflows/ci.yml) | [Report an issue](https://github.com/s0d3s/SQLCipherMultiplatform/issues)

Include the library version, OS, architecture and a redacted error message in reports. Keep passphrases and database files private.

## License

[Apache-2.0](LICENSE). SQLCipher is distributed under its [BSD-style license](https://github.com/sqlcipher/sqlcipher/blob/v4.22.0/LICENSE.md). See the [native component notices](native-bridge/NOTICE).
