pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        // GeckoView (jádro Firefoxu)
        maven("https://maven.mozilla.org/maven2/") {
            content { includeGroupByRegex("org\\.mozilla(\\..*)?") }
        }
    }
}
rootProject.name = "PNet"
include(":app", ":lite")
