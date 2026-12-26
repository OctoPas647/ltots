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
    }
}
rootProject.name = "LToTS"
include(":app")
// The parts that aren't Android's own, shared with iOS (Kotlin Multiplatform).
include(":shared")
// Makes the Baseline Profile on an emulator (CI: .github/workflows/baseline-profile.yml).
include(":baselineprofile")
