plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.ktlint)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    // implementation: no JsonElement in a public signature.
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
    // ModuleBoundaryTest reads the main sources and this build file (ADR-0196).
    systemProperty("kstep.rules.sources", file("src/main/kotlin").absolutePath)
    systemProperty("kstep.rules.build", file("build.gradle.kts").absolutePath)
}
