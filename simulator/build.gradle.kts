// The simulator: a JVM app that runs the engine for many virtual phones.
// It has no Android or AWS code; it only drives engine classes.
plugins {
    alias(libs.plugins.kotlin.jvm)
    // Adds the `run` task used by `./gradlew :simulator:run --args=...`.
    application
}

kotlin {
    jvmToolchain(21)
}

application {
    mainClass.set("reliefmesh.simulator.MainKt")
}

dependencies {
    implementation(project(":engine"))

    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}

// Run from the repository root, so `bench` writes to docs/bench by default.
tasks.named<JavaExec>("run") {
    workingDir = rootProject.projectDir
}
