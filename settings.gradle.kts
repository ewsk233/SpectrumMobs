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

rootProject.name = "SpectrumMobs"

include(":core")
include(":api")
include(":script")
include(":plugin")
