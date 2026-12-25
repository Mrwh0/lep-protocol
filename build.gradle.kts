plugins {
    kotlin("multiplatform") version "2.3.21"
    kotlin("plugin.serialization") version "2.3.21"
    `maven-publish`
}

group = "org.localpleb"
version = file("protocol.version").readText().trim()

// Ship the client sources and historical cross-platform vectors, never the checkout itself.
val clientSources = tasks.register<Zip>("clientSources") {
    archiveClassifier.set("kmp-sources")
    destinationDirectory.set(layout.buildDirectory.dir("distributions"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
    from(layout.projectDirectory) {
        include("LICENSE", "protocol.version")
        include("src/commonTest/kotlin/com/localpleb/shared/escrow/threeleaf/*.kt")
        for (sourceSet in listOf("commonMain", "nonWebMain", "wasmJsMain")) {
            include("src/$sourceSet/kotlin/**/*.kt")
        }
    }
}

tasks.register("localRelease") {
    group = "build"
    description = "Test and package the JVM library and the client source distribution."
    dependsOn("jvmTest", "jvmJar", clientSources)
}

kotlin {
    jvmToolchain(21)
    jvm()
    sourceSets {
        jvmMain.get().kotlin.srcDir("src/nonWebMain/kotlin")
        commonMain.dependencies {
            api("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
            api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.11.0")
            api("io.ktor:ktor-client-core:3.6.3")
            implementation("io.ktor:ktor-client-websockets:3.6.3")
            implementation("io.github.aakira:napier:2.7.1")
            implementation("io.github.g0dkar:qrcode-kotlin:4.5.0")
            implementation("io.eqoty.kryptools:secp256k1:1.0.0")
            implementation("com.ionspin.kotlin:bignum:0.3.10")
            implementation("dev.whyoleg.cryptography:cryptography-random:0.5.0")
            implementation("org.kotlincrypto.hash:sha2:0.8.0")
        }
        jvmMain.dependencies {
            implementation("fr.acinq.secp256k1:secp256k1-kmp:0.26.0")
            implementation("fr.acinq.bitcoin:bitcoin-kmp:0.34.1")
            runtimeOnly("fr.acinq.secp256k1:secp256k1-kmp-jni-jvm:0.26.0")
            implementation("io.ktor:ktor-client-cio:3.6.3")
        }
        commonTest.dependencies {
            implementation(kotlin("test"))
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
        }
    }
}
