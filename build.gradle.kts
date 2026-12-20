// Root build file. It only declares plugins (without applying them) so every
// module uses the same plugin version from the version catalog.
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.serialization) apply false
}
