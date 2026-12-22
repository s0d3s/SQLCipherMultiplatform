plugins { application }

repositories {
    exclusiveContent {
        forRepository { mavenLocal { metadataSources { mavenPom(); ignoreGradleMetadataRedirection() } } }
        filter { includeGroup("io.github.s0d3s") }
    }
    mavenCentral()
}

val target = providers.gradleProperty("target").get()
val release = providers.gradleProperty("releaseVersion").get()
dependencies {
    runtimeOnly("io.github.s0d3s:sqlcipher-multiplatform-jdbc-$target:$release")
}
application { mainClass.set("Consumer") }
