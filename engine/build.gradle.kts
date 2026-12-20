// The sync engine: a plain Kotlin/JVM library with no Android, AWS or I/O code.
plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    // Compile for Java 21, the JDK installed on this machine.
    jvmToolchain(21)
}

dependencies {
    testImplementation(platform(libs.junit.bom))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)

    // Property-based testing: state a rule, let Kotest try many random inputs.
    testImplementation(libs.kotest.property)
    testImplementation(libs.kotest.assertions.core)
    // Kotest's checkAll is a coroutine; runBlocking lets a plain JUnit test call it.
    testImplementation(libs.kotlinx.coroutines.core)
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
