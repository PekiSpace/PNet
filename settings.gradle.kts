pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }

// Pokusná verze nad GeckoView se sestavuje jen s -Pgecko (CoGo ani hlavní sestavení se jí netýká)
val gecko = providers.gradleProperty("gecko").isPresent

dependencyResolutionManagement {
    repositories {
        google()
        mavenCentral()
        if (gecko) {
            maven("https://maven.mozilla.org/maven2/") {
                content { includeGroupByRegex("org\\.mozilla(\\..*)?") }
            }
        }
    }
}
rootProject.name = "PBrowser"
include(":app")
if (gecko) include(":gecko")
