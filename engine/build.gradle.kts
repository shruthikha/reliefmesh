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
}

tasks.test {
    useJUnitPlatform()
    testLogging {
        events("passed", "skipped", "failed")
    }
}
