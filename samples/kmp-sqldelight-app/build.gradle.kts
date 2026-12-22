plugins {
    kotlin("multiplatform")
    id("com.android.library")
    id("app.cash.sqldelight")
}

val sqlDelightVersion: String by project

val useLocalDependencies = providers.gradleProperty("sqlcipher.useLocal")
    .orElse(providers.gradleProperty("sqlcipher.useLocalJdbcPlatforms"))
    .orElse("true")
    .map { it.equals("true", ignoreCase = true) }
    .get()

val sqlcipherMultiplatformVersion = providers.gradleProperty("sqlcipher.version")
    .orElse(providers.environmentVariable("SQLCIPHER_MULTIPLATFORM_VERSION"))
    .orElse("latest.release")

kotlin {
    androidTarget {
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
    jvm {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    sourceSets {
        val androidInstrumentedTest by getting {
            dependencies {
                implementation("androidx.test:runner:1.7.0")
                implementation("androidx.test.ext:junit:1.3.0")
                implementation("app.cash.sqldelight:android-driver:$sqlDelightVersion")
            }
        }
        val commonMain by getting {
            dependencies {
                if (useLocalDependencies) {
                    implementation(project(":sqlcipher-multiplatform"))
                } else {
                    implementation("io.github.s0d3s:sqlcipher-multiplatform:${sqlcipherMultiplatformVersion.get()}")
                }
                implementation("app.cash.sqldelight:runtime:$sqlDelightVersion")
            }
        }

        android {
            namespace = "io.github.s0d3s.sqlcipher.sample"
            compileSdk = 36
            defaultConfig {
                minSdk = 24
                testApplicationId = "io.github.s0d3s.sqlcipher.sample.test"
                testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
            }
            compileOptions {
                sourceCompatibility = JavaVersion.VERSION_17
                targetCompatibility = JavaVersion.VERSION_17
            }
            sourceSets["androidTest"].assets.srcDir(layout.buildDirectory.dir("fixture"))
        }

        val jvmMain by getting {
            dependencies {
                if (useLocalDependencies) {
                    implementation(project(":sqlcipher-multiplatform-jdbc-core"))
                } else {
                    implementation("io.github.s0d3s:sqlcipher-multiplatform-jdbc-core:${sqlcipherMultiplatformVersion.get()}")
                }
                implementation("app.cash.sqldelight:sqlite-driver:$sqlDelightVersion")
            }
        }
    }
}

sqldelight {
    databases {
        create("SampleDatabase") {
            packageName.set("io.github.s0d3s.sqlcipher.multiplatform.samplesqldelight.db")
        }
    }
}

val jvmMainCompilation = kotlin.targets.getByName("jvm").compilations.getByName("main")

tasks.register<JavaExec>("runJvmSample") {
    group = "application"
    description = "Runs KMP SQLDelight sample on top of JDBC SQLCipher wrapper"
    dependsOn("jvmJar")

    mainClass.set("io.github.s0d3s.sqlcipher.multiplatform.samplesqldelight.MainKt")
    classpath(files(tasks.named("jvmJar"), jvmMainCompilation.runtimeDependencyFiles))
    args(layout.buildDirectory.file("fixture/jvm.db").get().asFile.absolutePath)
    providers.gradleProperty("androidFixture").orNull?.let { args(it) }
}

tasks.register("verifySample") {
    group = "verification"
    description = "Verifies SQLDelight migrations and runs the encrypted JVM sample"
    dependsOn("verifySqlDelightMigration", "runJvmSample")
}
