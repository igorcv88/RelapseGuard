pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "RelapseGuard"
include(":core", ":app", ":fixture")
project(":app").projectDir = file("android/app")
project(":fixture").projectDir = file("android/fixture")
