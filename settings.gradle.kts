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
        // GeckoView (Mozilla's browser engine) is published here, not on Maven Central
        maven { url = uri("https://maven.mozilla.org/maven2/") }
    }
}

rootProject.name = "YouTubeBrowser"
include(":app")
