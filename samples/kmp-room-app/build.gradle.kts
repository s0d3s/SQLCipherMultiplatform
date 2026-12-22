plugins {
    kotlin("multiplatform")
    id("com.android.library")
    id("com.google.devtools.ksp")
}

val roomVersion = "3.0.3"
val useLocal = providers.gradleProperty("sqlcipher.useLocal")
    .orElse(providers.gradleProperty("sqlcipher.useLocalJdbcPlatforms"))
    .orElse("true").get().toBoolean()

kotlin {
    jvm {
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
    androidTarget {
        compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
    sourceSets {
        commonMain.dependencies {
            if (useLocal) {
                implementation(project(":sqlcipher-multiplatform"))
            } else {
                val version = providers.gradleProperty("sqlcipher.version")
                    .orElse(providers.environmentVariable("SQLCIPHER_MULTIPLATFORM_VERSION"))
                    .orElse(rootProject.version.toString()).get()
                implementation("io.github.s0d3s:sqlcipher-multiplatform:$version")
            }
            implementation("androidx.room3:room3-runtime:$roomVersion")
            implementation("androidx.sqlite:sqlite-async:2.7.1")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
        }
        androidInstrumentedTest.dependencies {
            implementation("androidx.test:runner:1.7.0")
            implementation("androidx.test.ext:junit:1.3.0")
        }
    }
}

dependencies {
    add("kspJvm", "androidx.room3:room3-compiler:$roomVersion")
    add("kspAndroid", "androidx.room3:room3-compiler:$roomVersion")
}

android {
    namespace = "io.github.s0d3s.sqlcipher.room.sample"
    compileSdk = 36
    defaultConfig {
        minSdk = 24
        testApplicationId = "io.github.s0d3s.sqlcipher.room.sample.test"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

val jvmMain = kotlin.targets.getByName("jvm").compilations.getByName("main")
tasks.register<JavaExec>("verifySample") {
    group = "verification"
    description = "Checks Room-generated DAOs, transactions, migrations and SQLCipher key rotation."
    mainClass.set("io.github.s0d3s.sqlcipher.room.sample.MainKt")
    classpath(files(tasks.named("jvmJar"), jvmMain.runtimeDependencyFiles))
}
