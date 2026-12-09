plugins {
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    testImplementation(kotlin("test"))
}

// The Swift package's fixtures are the shared contract; read them in place rather than copying.
sourceSets["test"].resources.srcDir("../../../Packages/SimplifyKit/Tests/SimplifyKitTests/Fixtures")

tasks.test { useJUnitPlatform() }
