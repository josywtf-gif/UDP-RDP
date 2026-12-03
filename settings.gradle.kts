pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "UDP-RDP"
include(":common", ":sender", ":receiver")
// Standalone device experiment; never part of normal sender/receiver builds.
if (providers.gradleProperty("codecProbe").orNull == "true") include(":tools:codec-probe")
