pluginManagement {
    val sqlDelightVersion: String by settings
    repositories {
        mavenCentral()
        google()
        gradlePluginPortal()
    }
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "app.cash.sqldelight") {
                useModule("app.cash.sqldelight:gradle-plugin:$sqlDelightVersion")
            }
        }
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        if (providers.gradleProperty("stagedConsumer").isPresent) {
            exclusiveContent {
                forRepository { mavenLocal() }
                filter { includeGroup("io.github.s0d3s") }
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "SQLCipherMultiplatform"

include(
    ":sqlcipher-multiplatform",
    ":sqlcipher-multiplatform-jdbc-core",
    ":native-bridge",
    ":native-artifacts:sqlcipher-multiplatform-jdbc-windows-x64",
    ":native-artifacts:sqlcipher-multiplatform-jdbc-linux-x64",
    ":native-artifacts:sqlcipher-multiplatform-jdbc-linux-arm64",
    ":native-artifacts:sqlcipher-multiplatform-jdbc-macos-x64",
    ":native-artifacts:sqlcipher-multiplatform-jdbc-macos-arm64",
    ":samples:kmp-basic-app",
    ":samples:kmp-room-app",
    ":samples:kmp-sqldelight-app"
)

project(":sqlcipher-multiplatform").projectDir = file("sqlcipher-multiplatform")
project(":sqlcipher-multiplatform-jdbc-core").projectDir = file("sqlcipher-multiplatform-jdbc-core")

project(":native-artifacts:sqlcipher-multiplatform-jdbc-windows-x64").projectDir =
    file("native-artifacts/sqlcipher-multiplatform-jdbc-windows-x64")
project(":native-artifacts:sqlcipher-multiplatform-jdbc-linux-x64").projectDir =
    file("native-artifacts/sqlcipher-multiplatform-jdbc-linux-x64")
project(":native-artifacts:sqlcipher-multiplatform-jdbc-linux-arm64").projectDir =
    file("native-artifacts/sqlcipher-multiplatform-jdbc-linux-arm64")
project(":native-artifacts:sqlcipher-multiplatform-jdbc-macos-x64").projectDir =
    file("native-artifacts/sqlcipher-multiplatform-jdbc-macos-x64")
project(":native-artifacts:sqlcipher-multiplatform-jdbc-macos-arm64").projectDir =
    file("native-artifacts/sqlcipher-multiplatform-jdbc-macos-arm64")
