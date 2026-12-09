pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // FFmpeg audio decoders for Media3 (NextLib), for formats the phone has no decoder for.
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\.anilbeesetti.*") } }
    }
}

rootProject.name = "WiseTV-mobile"
include(":app")
