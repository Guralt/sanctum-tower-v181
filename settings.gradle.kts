pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "Sanctum Tower"
include(
    ":app",
    ":terminal-emulator",
    ":terminal-view",
    ":shizuku-api",
    ":shizuku-provider",
    ":shizuku-server",
    ":shizuku-starter"
)
