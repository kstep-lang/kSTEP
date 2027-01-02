plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ktlint)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(project(":kstep-core"))
    implementation(project(":kstep-step21"))
    implementation(project(":kstep-geometry"))
    // api: VerifyReport is part of the public VerifyRunner signature (ADR-0199).
    api(project(":kstep-rules"))
    implementation(libs.mcp.kotlin.sdk.server)
    implementation(libs.kotlin.logging.jvm)
    // No SLF4J backend here: this library is published to Maven Central and must not force one on its users.
    // The application (kstep-cli) brings slf4j-simple.
    testImplementation(libs.kotest.runner.junit5)
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.mcp.kotlin.sdk.testing)
    testImplementation(libs.mcp.kotlin.sdk.client)
    testImplementation(libs.slf4j.simple)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

// The MCP server reports its version to clients; it reads it from the jar manifest so it can never drift
// from the project version (it used to be a hard-coded "0.1.0", also in the 0.1.1 release).
tasks.jar {
    manifest {
        attributes(
            "Implementation-Title" to "kstep-mcp",
            "Implementation-Version" to project.version.toString(),
        )
    }
}
