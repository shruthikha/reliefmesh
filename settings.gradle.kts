// Lists the modules that make up the project, and where to download libraries from.
rootProject.name = "reliefmesh"

pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

dependencyResolutionManagement {
    repositories {
        mavenCentral()
    }
}

include(":engine")
include(":simulator")
