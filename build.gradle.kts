import org.gradle.api.plugins.JavaPluginExtension
import org.gradle.jvm.toolchain.JavaLanguageVersion
import org.gradle.api.file.DuplicatesStrategy
import com.vanniktech.maven.publish.DeploymentValidation
import java.io.File
import java.util.Properties
import java.util.zip.ZipFile
import org.gradle.api.publish.maven.tasks.GenerateMavenPom
import javax.xml.parsers.DocumentBuilderFactory
import java.security.MessageDigest

plugins {
    kotlin("multiplatform") version "2.3.20" apply false
    kotlin("jvm") version "2.3.20" apply false
    id("com.android.library") version "8.13.2" apply false
    id("com.google.devtools.ksp") version "2.3.16" apply false

    id("com.vanniktech.maven.publish") version "0.36.0" apply false
    base
}

allprojects {
    group = "io.github.s0d3s"
    version = (findProperty("releaseVersion") as String?) ?: "0.1.0-SNAPSHOT"
}

fun loadSimpleEnvFile(envFile: File): Map<String, String> {
    if (!envFile.exists()) return emptyMap()

    val keyRegex = Regex("^[A-Z_][A-Z0-9_]*$")
    val result = linkedMapOf<String, String>()

    envFile.forEachLine { rawLine ->
        val line = rawLine.trim()
        if (line.isEmpty() || line.startsWith("#")) return@forEachLine

        val separator = line.indexOf('=')
        if (separator <= 0) return@forEachLine

        val key = line.substring(0, separator).trim()
        if (!keyRegex.matches(key)) return@forEachLine

        val valueRaw = line.substring(separator + 1).trim()

        // Skip multiline quoted values (for example armored keys in publishing configs)
        if ((valueRaw.startsWith('"') && !valueRaw.endsWith('"')) ||
            (valueRaw.startsWith('\'') && !valueRaw.endsWith('\''))
        ) {
            return@forEachLine
        }

        val value = valueRaw.removeSurrounding("\"").removeSurrounding("'")
        result[key] = value
    }

    return result
}

val dotenv = loadSimpleEnvFile(rootProject.file(".env"))

fun envValue(name: String): String? =
    System.getenv(name)?.takeIf { it.isNotBlank() }
        ?: dotenv[name]?.takeIf { it.isNotBlank() }

subprojects {
    pluginManager.withPlugin("com.vanniktech.maven.publish") {
        val localOnly = gradle.startParameter.taskNames.all {
            it.endsWith("ToMavenLocal") || it.substringAfterLast(':') == "stageHostArtifacts"
        }
        extensions.configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
            publishToMavenCentral(automaticRelease = true, validateDeployment = DeploymentValidation.PUBLISHED)
            if (!localOnly) signAllPublications()
        }
    }
    tasks.withType<GenerateMavenPom>().configureEach {
        doLast {
            val pom = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(destination)
            val licenses = pom.getElementsByTagName("license")
            check(licenses.length == 1 && licenses.item(0).textContent.contains("Apache License, Version 2.0") &&
                licenses.item(0).textContent.contains("https://www.apache.org/licenses/LICENSE-2.0.txt")) {
                "Incorrect license metadata in $destination"
            }
        }
    }
    pluginManager.withPlugin("java-library") {
        extensions.configure<JavaPluginExtension>("java") {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
        }
    }
}

val isWindowsHost = System.getProperty("os.name").startsWith("Windows", ignoreCase = true)
val hostOs: String = run {
    val name = System.getProperty("os.name").lowercase()
    when {
        name.startsWith("windows") -> "windows"
        name.startsWith("mac") -> "macos"
        name.startsWith("linux") -> "linux"
        else -> "unknown"
    }
}
val hostArch: String = when (System.getProperty("os.arch").lowercase()) {
    "x86_64", "amd64" -> "x64"
    "aarch64", "arm64" -> "arm64"
    else -> System.getProperty("os.arch").lowercase()
}
val sqlcipherRef = providers.gradleProperty("sqlcipher.ref").orNull

fun detectHostNativeTargetId(): String? {
    if (hostOs == "unknown") return null
    val targetId = "$hostOs-$hostArch"
    return if (targetId in setOf("windows-x64", "linux-x64", "linux-arm64", "macos-x64", "macos-arm64")) targetId else null
}

tasks.register<Exec>("initSqlcipherSubmodule") {
    group = "sqlcipher"
    description = "Initializes SQLCipher upstream git submodule"
    commandLine("git", "submodule", "update", "--init", "--recursive", "third_party/sqlcipher/upstream")
}

tasks.register<Exec>("updateSqlcipherAmalgamation") {
    group = "sqlcipher"
    description = "Regenerates third_party/sqlcipher/sqlite3.c and sqlite3.h from upstream submodule sources"
    dependsOn("initSqlcipherSubmodule")

    workingDir = rootDir

    if (isWindowsHost) {
        val command = mutableListOf(
            "powershell",
            "-NoProfile",
            "-ExecutionPolicy",
            "Bypass",
            "-File",
            "${rootDir.absolutePath}/scripts/update-sqlcipher-amalgamation.ps1"
        )

        if (!sqlcipherRef.isNullOrBlank()) {
            command += listOf("-Ref", sqlcipherRef)
        }

        commandLine(command)
    } else {
        val command = mutableListOf(
            "bash",
            "${rootDir.absolutePath}/scripts/update-sqlcipher-amalgamation.sh"
        )

        if (!sqlcipherRef.isNullOrBlank()) {
            command += sqlcipherRef
        }

        commandLine(command)
    }
}

tasks.register("verifySamples") {
    group = "verification"
    description = "Runs encrypted KMP, Room and SQLDelight sample verifications"
    dependsOn(
        ":samples:kmp-basic-app:verifySample",
        ":samples:kmp-room-app:verifySample",
        ":samples:kmp-sqldelight-app:verifySample"
    )
}

tasks.register("stageHostArtifacts") {
    group = "verification"
    val host = checkNotNull(detectHostNativeTargetId())
    dependsOn(
        ":sqlcipher-multiplatform-jdbc-core:publishToMavenLocal",
        ":native-artifacts:sqlcipher-multiplatform-jdbc-$host:publishToMavenLocal",
        ":sqlcipher-multiplatform:publishToMavenLocal"
    )
}

val nativeBuildType = providers.gradleProperty("native.buildType")
    .orElse(envValue("NATIVE_BUILD_TYPE") ?: if (hostOs == "windows") "Release" else "RelWithDebInfo")
val nativeLibBasename = providers.gradleProperty("native.lib.basename")
    .orElse(envValue("NATIVE_LIB_BASENAME") ?: "sqlcipher_jni")
    .get()

data class NativePlatformSpec(
    val targetId: String,
    val targetOs: String,
    val targetArch: String,
    val moduleName: String,
    val modulePath: String,
    val payloadProperty: String,
    val expectedJniLib: String,
    val integrationTestTask: String,
)

fun Project.resolvePayloadDir(pathValue: String): File {
    val trimmed = pathValue.trim()
    val asFile = File(trimmed)
    return if (asFile.isAbsolute) asFile else rootProject.file(trimmed)
}

fun manifestDependenciesFor(spec: NativePlatformSpec): List<String> {
    val manifestFile = rootProject.file(
        "native-artifacts/${spec.moduleName}/src/main/resources/META-INF/sqlcipher/native/${spec.targetId}/manifest.properties"
    )

    if (!manifestFile.exists()) return emptyList()

    val properties = Properties()
    manifestFile.inputStream().use { properties.load(it) }

    return properties.getProperty("dependencies")
        .orEmpty()
        .split(',')
        .map { it.trim() }
        .filter { it.isNotBlank() }
}

fun recursiveNativeIncludes(spec: NativePlatformSpec): List<String> {
    val dependencyIncludes = manifestDependenciesFor(spec).map { "**/$it" }
    val expectedJniInclude = "**/${spec.expectedJniLib}"
    return (dependencyIncludes + expectedJniInclude).distinct()
}

val nativePlatformSpecs = listOf(
    NativePlatformSpec(
        "windows-x64", "windows", "x64",
        "sqlcipher-multiplatform-jdbc-windows-x64",
        ":native-artifacts:sqlcipher-multiplatform-jdbc-windows-x64",
        "native.windowsPayloadDir", "${nativeLibBasename}.dll",
        "testIntegrationWindowsX64"
    ),
    NativePlatformSpec(
        "linux-x64", "linux", "x64",
        "sqlcipher-multiplatform-jdbc-linux-x64",
        ":native-artifacts:sqlcipher-multiplatform-jdbc-linux-x64",
        "native.linuxX64PayloadDir", "lib${nativeLibBasename}.so",
        "testIntegrationLinuxX64"
    ),
    NativePlatformSpec(
        "linux-arm64", "linux", "arm64",
        "sqlcipher-multiplatform-jdbc-linux-arm64",
        ":native-artifacts:sqlcipher-multiplatform-jdbc-linux-arm64",
        "native.linuxArm64PayloadDir", "lib${nativeLibBasename}.so",
        "testIntegrationLinuxArm64"
    ),
    NativePlatformSpec(
        "macos-x64", "macos", "x64",
        "sqlcipher-multiplatform-jdbc-macos-x64",
        ":native-artifacts:sqlcipher-multiplatform-jdbc-macos-x64",
        "native.macosX64PayloadDir", "lib${nativeLibBasename}.dylib",
        "testIntegrationMacosX64"
    ),
    NativePlatformSpec(
        "macos-arm64", "macos", "arm64",
        "sqlcipher-multiplatform-jdbc-macos-arm64",
        ":native-artifacts:sqlcipher-multiplatform-jdbc-macos-arm64",
        "native.macosArm64PayloadDir", "lib${nativeLibBasename}.dylib",
        "testIntegrationMacosArm64"
    ),
)

nativePlatformSpecs.forEach { spec ->
    project(":sqlcipher-multiplatform-jdbc-core") {
        tasks.register<Test>(spec.integrationTestTask) {
            group = "verification"
            description = "Runs JDBC integration tests using the packaged ${spec.targetId} runtime."
            val tests = project.extensions.getByType<SourceSetContainer>()["test"]
            testClassesDirs = tests.output.classesDirs
            classpath = tests.runtimeClasspath + files(project(spec.modulePath).tasks.named("jar"))
            systemProperty("sqlcipher.integration.enabled", "true")
            filter { includeTestsMatching("*SqlCipherIntegrationTest") }
        }
    }
    project(spec.modulePath) {
        // ---- Maven Publishing ----
        pluginManager.withPlugin("com.vanniktech.maven.publish") {
            extensions.configure<com.vanniktech.maven.publish.MavenPublishBaseExtension> {
                coordinates(project.group.toString(), spec.moduleName, project.version.toString())
            }
        }

        // ---- Native Resources ----
        val externalPayloadDir = providers.gradleProperty(spec.payloadProperty)
            .orNull
            ?.let { resolvePayloadDir(it) }
        val nativeBridgeBuildDir = project(":native-bridge").layout.buildDirectory
        val nativeOutDir = nativeBridgeBuildDir.dir(nativeBuildType.map { "cmake/out/$it" })
        val nativeConanDeployDir = nativeBridgeBuildDir.dir("conan/deploy")
        val generatedNativeResources = layout.buildDirectory.dir("generated/native-resources")
        val nativeIncludePatterns = recursiveNativeIncludes(spec)
        val useExternalPayload = externalPayloadDir?.exists() == true
        val useNativeBuildPayload = hostOs == spec.targetOs && hostArch == spec.targetArch
        val primaryNativeSource = when {
            useExternalPayload -> externalPayloadDir
            useNativeBuildPayload -> nativeOutDir
            else -> null
        }
        val conanNativeSource = if (useNativeBuildPayload) nativeConanDeployDir else null
        val expectedGeneratedJni = generatedNativeResources.map {
            it.file("META-INF/sqlcipher/native/${spec.targetId}/${spec.expectedJniLib}").asFile
        }

        val prepareNativeResources = tasks.register<Sync>("prepareNativeResources") {
            val copiedEntries = mutableListOf<String>()
            duplicatesStrategy = DuplicatesStrategy.INCLUDE

            into(generatedNativeResources.map { it.dir("META-INF/sqlcipher/native/${spec.targetId}") })

            if (useNativeBuildPayload) {
                dependsOn(":native-bridge:buildNative")
            }

            if (conanNativeSource != null) {
                from(conanNativeSource) {
                    nativeIncludePatterns.forEach { include(it) }
                }
            }

            if (primaryNativeSource != null) {
                from(primaryNativeSource) {
                    nativeIncludePatterns.forEach { include(it) }
                }
            }

            eachFile {
                copiedEntries += path
                path = name
            }

            includeEmptyDirs = false

            doFirst {
                val sourceMode = when {
                    useExternalPayload -> "externalPayloadDir"
                    useNativeBuildPayload -> "nativeOutDir"
                    else -> "none"
                }
                logger.lifecycle("[prepareNativeResources:${spec.targetId}] nativeIncludePatterns=${nativeIncludePatterns.joinToString()}")
                logger.lifecycle("[prepareNativeResources:${spec.targetId}] sourceMode=$sourceMode")
                logger.lifecycle("[prepareNativeResources:${spec.targetId}] nativeOutDir=${nativeOutDir.get().asFile.absolutePath}")
                logger.lifecycle("[prepareNativeResources:${spec.targetId}] nativeConanDeployDir=${nativeConanDeployDir.get().asFile.absolutePath}")
                logger.lifecycle("[prepareNativeResources:${spec.targetId}] externalPayloadDir=${externalPayloadDir?.absolutePath ?: "(not set)"}")
            }

            doLast {
                val copied = copiedEntries.distinct().sorted()
                logger.lifecycle("[prepareNativeResources:${spec.targetId}] copied entries (${copied.size}):")
                if (copied.isEmpty()) {
                    logger.lifecycle("  (none)")
                } else {
                    copied.forEach { logger.lifecycle("  - $it") }
                }

                val expectedJni = expectedGeneratedJni.get()
                if (expectedJni.isFile) {
                    val dir = expectedJni.parentFile
                    val files = (manifestDependenciesFor(spec) + spec.expectedJniLib).sorted()
                    dir.resolve("SHA256SUMS").writeText(files.joinToString("\n", postfix = "\n") { name ->
                        val hash = MessageDigest.getInstance("SHA-256").digest(dir.resolve(name).readBytes())
                        "${hash.joinToString("") { "%02x".format(it) }}  $name"
                    })
                }
                logger.lifecycle("[prepareNativeResources:${spec.targetId}] expected JNI resource path: ${expectedJni.absolutePath}")
                logger.lifecycle("[prepareNativeResources:${spec.targetId}] expected JNI resource exists: ${expectedJni.exists()}")
            }
        }

        pluginManager.withPlugin("java-library") {
            dependencies.add("api", project(":sqlcipher-multiplatform-jdbc-core"))

            tasks.named<ProcessResources>("processResources") {
                dependsOn(prepareNativeResources)
                from(generatedNativeResources)
            }

            tasks.named<Jar>("jar") {
                from(nativeConanDeployDir) {
                    include("full_deploy/host/openssl/**/licenses/LICENSE.txt", "full_deploy/host/zlib/**/licenses/LICENSE")
                    includeEmptyDirs = false
                    eachFile {
                        path = if (name == "LICENSE.txt") "META-INF/LICENSE-OpenSSL.txt" else "META-INF/LICENSE-zlib.txt"
                    }
                }
                into("META-INF") {
                    from(rootProject.file("LICENSE"))
                    from(rootProject.file("third_party/sqlcipher/upstream/LICENSE.md")) { rename { "LICENSE-SQLCipher.md" } }
                    from(rootProject.file("third_party/sqlcipher/AMALGAMATION_INFO.txt"))
                    from(rootProject.file("native-bridge/conanfile.txt"))
                    from(rootProject.file("native-bridge/NOTICE"))
                }
            }

            // ---- Verify Payload ----
            tasks.register("verifyNativePayload") {
                group = "verification"
                description = "Verifies ${spec.targetId} native artifact payload contains JNI binary"
                dependsOn("jar")
                doLast {
                    val jarFile = tasks.named<Jar>("jar").get().archiveFile.get().asFile

                    if (!jarFile.exists()) {
                        error("Missing ${spec.targetId} native JAR: $jarFile")
                    }

                    val nativePrefix = "META-INF/sqlcipher/native/"
                    ZipFile(jarFile).use { zip ->
                        val entryNames = zip.entries().asSequence()
                            .map { it.name }
                            .toList()
                        check(entryNames.none { it.endsWith(".class") }) { "Core classes duplicated in $jarFile" }
                        for (file in listOf("LICENSE", "LICENSE-SQLCipher.md", "LICENSE-OpenSSL.txt", "LICENSE-zlib.txt",
                            "NOTICE", "AMALGAMATION_INFO.txt", "conanfile.txt")) {
                            check("META-INF/$file" in entryNames) { "Missing $file in $jarFile" }
                        }
                        for (dependency in manifestDependenciesFor(spec) + "SHA256SUMS") {
                            check("$nativePrefix${spec.targetId}/$dependency" in entryNames) { "Missing $dependency in $jarFile" }
                        }

                        val topLevel = entryNames
                            .mapNotNull { entry ->
                                val trimmed = entry.trimEnd('/')
                                when {
                                    trimmed.isBlank() -> null
                                    '/' !in trimmed -> trimmed
                                    else -> trimmed.substringBefore('/')
                                }
                            }
                            .toSortedSet()

                        val nativeTree = entryNames
                            .filter { it.startsWith(nativePrefix) }
                            .map { it.trimEnd('/') }
                            .filter { it.isNotBlank() }
                            .toSortedSet()

                        logger.lifecycle("[verifyNativePayload] JAR: ${jarFile.absolutePath}")
                        logger.lifecycle("[verifyNativePayload] Top-level entries:")
                        if (topLevel.isEmpty()) {
                            logger.lifecycle("  (empty)")
                        } else {
                            topLevel.forEach { logger.lifecycle("  - $it") }
                        }

                        logger.lifecycle("[verifyNativePayload] Entries under $nativePrefix:")
                        if (nativeTree.isEmpty()) {
                            logger.lifecycle("  (none)")
                        } else {
                            nativeTree.forEach { logger.lifecycle("  - $it") }
                        }

                        val expectedEntry = "${nativePrefix}${spec.targetId}/${spec.expectedJniLib}"
                        val hasJniLib = expectedEntry in entryNames

                        check(hasJniLib) {
                            "${spec.targetId} native artifact does not contain $expectedEntry"
                        }
                    }
                }
            }
        }

        // ---- Guardrails ----
        val integrationTaskPath = ":sqlcipher-multiplatform-jdbc-core:${spec.integrationTestTask}"
        gradle.projectsEvaluated {
            rootProject.tasks.findByPath(integrationTaskPath)?.mustRunAfter("${spec.modulePath}:verifyNativePayload")
        }

        tasks.register("verifyNativeArtifactGuardrails") {
            group = "verification"
            description = "Verifies native payload packaging and runs shared JDBC integration tests for ${spec.targetId}."
            dependsOn("verifyNativePayload", integrationTaskPath, ":sqlcipher-multiplatform:jvmTest")
            doLast {
                logger.lifecycle("[PASS] Native artifact guardrails completed for ${spec.targetId}")
            }
        }
    }
}

tasks.register("verifyNativeArtifactsGuardrails") {
    group = "verification"
    description = "Runs guardrail verification for enabled native artifact targets."

    val enabledTargets = providers.gradleProperty("native.enabledTargets")
        .orNull
        ?.split(',')
        ?.map { it.trim() }
        ?.filter { it.isNotBlank() }
        ?.toSet()

    val hostTargetId = detectHostNativeTargetId()

    val selectedSpecs = if (enabledTargets.isNullOrEmpty()) {
        if (hostTargetId == null) {
            emptyList()
        } else {
            nativePlatformSpecs.filter { it.targetId == hostTargetId }
        }
    } else {
        nativePlatformSpecs.filter { it.targetId in enabledTargets }
    }

    check(selectedSpecs.isNotEmpty()) {
        "No native targets selected for verifyNativeArtifactsGuardrails. Provide -Pnative.enabledTargets=... or run on a supported host target."
    }

    selectedSpecs.forEach { spec ->
        dependsOn("${spec.modulePath}:verifyNativeArtifactGuardrails")
    }

    doLast {
        logger.lifecycle("[PASS] Native artifact guardrails aggregate completed for targets: ${selectedSpecs.joinToString { it.targetId }}")
    }
}
