plugins {
    kotlin("jvm")
    `java-library`
    id("com.vanniktech.maven.publish")
}

kotlin {
    sourceSets.main { kotlin.srcDir(rootProject.file("shared/src/main/kotlin")) }
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(kotlin("stdlib"))
    testImplementation(kotlin("test-junit5"))
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    val basename = System.getProperty("sqlcipher.native.lib.basename")
        ?: providers.gradleProperty("native.lib.basename").orNull
    if (!basename.isNullOrBlank()) systemProperty("sqlcipher.native.lib.basename", basename)
}

tasks.test {
    for (name in listOf("sqlcipher.integration.enabled", "sqlcipher.native.path")) {
        System.getProperty(name)?.let { systemProperty(name, it) }
    }
}

mavenPublishing {
    coordinates(project.group.toString(), project.name, project.version.toString())
}
