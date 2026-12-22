# Build SQLCipher Multiplatform and run the samples

[Quick start](../README.md#kotlin-quick-start) | [Room, SQLDelight and JDBC](integrations.md) | [Database guide](database-guide.md)

The commands below run from the repository root. Use `./gradlew` on Linux and macOS or `.\gradlew.bat` in Windows PowerShell. The native build tools are for building this repository, not for consuming a published library.

## Prerequisites

- JDK 17 with `JAVA_HOME` set, Android SDK platform 36 and build tools 35.0.0. Set `ANDROID_HOME` to the SDK directory.
- CMake 3.20+, Python, Conan 2 and a host C compiler: MSVC on Windows, Xcode command line tools on macOS, or GCC/Clang on Linux.
- A Conan profile for your host. If you are setting up Conan for the first time:

```bash
python -m pip install "conan>=2,<3"
conan profile detect
```

Initialize the pinned upstream source for the bundled license. On Linux and macOS, also run `chmod +x gradlew` if needed.

```bash
git submodule update --init --recursive third_party/sqlcipher/upstream
```

The [native bridge](../native-bridge/) builds the checked-in SQLCipher amalgamation. Regenerate it only when updating SQLCipher; see the [source guide](../third_party/sqlcipher/README.md).

## Install the development build

Run this task on its own to publish the KMP library, Android and JVM variants, JDBC core and the current host's native payload to Maven Local:

```bash
./gradlew stageHostArtifacts "-PreleaseVersion=0.0.0-local" "-Pnative.buildType=Release"
```

`0.0.0-local` is a version assigned by this command, not a Maven Central release. For a different JVM host, build on that host too. To consume this build, put the local repository first in your application's `settings.gradle.kts`:

```kotlin
dependencyResolutionManagement {
    repositories {
        mavenLocal { content { includeGroup("io.github.s0d3s") } }
        google()
        mavenCentral()
    }
}
```

Then use the [KMP dependency](../README.md#install) or a [single-host JDBC artifact](integrations.md#jdbc-artifacts). For a published build, use the version and examples from the same [release](https://github.com/s0d3s/SQLCipherMultiplatform/releases) and resolve from Google and Maven Central.

## Run the samples

By default the three KMP samples build against local projects. Run `./gradlew verifySamples` for all three JVM checks, or select an individual task:

| Sample | Gradle task | What it checks |
| --- | --- | --- |
| [Direct Kotlin API](../samples/kmp-basic-app/) | `:samples:kmp-basic-app:verifySample` | Write, read and reopen an encrypted file |
| [Room 3](../samples/kmp-room-app/) | `:samples:kmp-room-app:verifySample` | Generated DAOs, Flow, rollback, migration and rotation |
| [SQLDelight](../samples/kmp-sqldelight-app/) | `:samples:kmp-sqldelight-app:verifySample` | Gradle migration verification, shared queries, runtime migration and an encrypted fixture for Android |

To test the installed artifacts instead of project dependencies, run these after staging. Replace `windows-x64` with your [host ID](integrations.md#jdbc-artifacts).

```bash
./gradlew verifySamples -PstagedConsumer "-Psqlcipher.useLocal=false" "-Psqlcipher.version=0.0.0-local"
./gradlew -p samples/java-consumer run "-Ptarget=windows-x64" "-PreleaseVersion=0.0.0-local"
```

The [standalone Java consumer](../samples/java-consumer/) resolves the platform POM and prints the loaded SQLCipher, OpenSSL and SQLite versions. For an isolated Maven Local repository, pass the same `"-Dmaven.repo.local=ABSOLUTE_PATH"` to staging and each consumer invocation.

## Platform checks

The [CI workflow](../.github/workflows/ci.yml) defines these checks. Use the [run for your revision](https://github.com/s0d3s/SQLCipherMultiplatform/actions/workflows/ci.yml) for results.

- **Windows x64, Linux x64/arm64, macOS x64/arm64:** run `./gradlew verifyNativeArtifactsGuardrails "-Pnative.buildType=Release"` on the target host. The checks cover native JAR contents and notices, JDBC integration and the KMP JVM API.
- **Android:** the instrumentation matrix uses x86_64 emulators on API 24 with 4 KB memory pages and API 36 with 16 KB pages. The Room test checks the process page size with `Os.sysconf` against the `expectedPageSize` instrumentation argument. CI checks APK alignment and exchanges encrypted SQLDelight files in both directions with JVM. OS memory page size is separate from SQLCipher database page size.

The API 36 Google APIs emulator gets 4 GiB of guest RAM. If instrumentation fails, check `memory.log` and the process exit details (API 30+) in the `android-diagnostics-api-*` artifact. `LOW_MEMORY` means Android killed the process under memory pressure. The [verification script](../scripts/verify-android-samples.sh) also captures runner output, the crash buffer and filtered logcat before the emulator shuts down.

With a device or emulator connected, generate the JVM fixture before building the Android test APK:

```bash
./gradlew :samples:kmp-sqldelight-app:verifySample
./gradlew :samples:kmp-sqldelight-app:connectedDebugAndroidTest :samples:kmp-room-app:connectedDebugAndroidTest
```

The first command generates a disposable test file. The [CI exchange steps](../.github/workflows/ci.yml) also retrieve the Android-created file for verification on JVM.
