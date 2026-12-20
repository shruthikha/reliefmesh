// The sync engine: a plain Kotlin/JVM library with no Android, AWS or I/O code.
plugins {
    alias(libs.plugins.kotlin.jvm)
    // Generates the code that turns @Serializable classes into bytes and back.
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    // Compile for Java 21, the JDK installed on this machine.
    jvmToolchain(21)
    compilerOptions {
        // kotlinx.serialization marks its Protobuf support "experimental";
        // accept that once here instead of annotating every file.
        optIn.add("kotlinx.serialization.ExperimentalSerializationApi")
    }
}

dependencies {
    // Protobuf encoding for records (ADR-005).
    implementation(libs.kotlinx.serialization.protobuf)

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
        // Show println output, used by the record size report.
        showStandardStreams = true
    }
}
