plugins {
    `java-library`
    id("org.jetbrains.kotlin.jvm")
    id("org.jetbrains.kotlin.plugin.serialization")
}

kotlin { jvmToolchain(21) }

dependencies {
    // `SwiftJson` and the serializers are part of core's API.
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    // Foundation's `AttributedString(markdown:)` counterpart for pasted Markdown, with GFM tables, strikethrough and bare-address links.
    implementation("org.commonmark:commonmark:0.33.0")
    implementation("org.commonmark:commonmark-ext-gfm-tables:0.33.0")
    implementation("org.commonmark:commonmark-ext-gfm-strikethrough:0.33.0")
    implementation("org.commonmark:commonmark-ext-autolink:0.33.0")
    testImplementation(kotlin("test"))
}

// The Swift package's fixtures are the shared contract; read them in place rather than copying.
sourceSets["test"].resources.srcDir("../../../Packages/SimplifyKit/Tests/SimplifyKitTests/Fixtures")

tasks.test { useJUnitPlatform() }
