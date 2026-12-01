plugins {
    alias(libs.plugins.kotlin.jvm)
    application
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
}

repositories {
    mavenCentral()
}

dependencies {
    // Ktor Server
    implementation(libs.ktor.server.core)
    implementation(libs.ktor.server.netty)
    implementation(libs.ktor.server.content.negotiation)
    implementation(libs.ktor.serialization.kotlinx.json)
    implementation(libs.ktor.server.cors)
    implementation(libs.ktor.server.status.pages)

    // Logging
    implementation(libs.logback)

    // HTTP client & HTML Scraping
    implementation(libs.okhttp)
    implementation(libs.jsoup)

    // Word 97-2003 (.doc) reading, for DOC -> EPUB conversion
    implementation(libs.poi.scratchpad)
    runtimeOnly(libs.log4j.to.slf4j) // POI logs through log4j-api; route it to logback

    // Serialization
    implementation(libs.kotlinx.serialization.json)

    // Tests
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.ktor.server.test.host)
    testImplementation(libs.epubcheck)
    testImplementation(kotlin("test"))
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(21)
    }
}

application {
    mainClass = "com.joger.bookfetcher.ApplicationKt"
}

tasks.named<Test>("test") {
    useJUnitPlatform()
}

ktlint {
    // Keep in sync with the ktlint CLI used by the Claude Code format hook
    version = libs.versions.ktlint.tool.get()
}
