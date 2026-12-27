pluginManagement {
    repositories {
        gradlePluginPortal()
        google()
        mavenCentral()
    }
}
dependencyResolutionManagement {
    // The ROG preview uses Android 7+ artifacts. Never raise the default APK's API 23 floor.
    val modern = providers.gradleProperty("localPreview").orNull.toBoolean() ||
        providers.gradleProperty("modernLibraries").orNull.toBoolean()
    if (!modern) {
        versionCatalogs {
            create("libs") {
                version("biometric", "1.4.0-alpha07")
                version("composeBom", "2026.09.00")
                version("coreKtx", "1.19.1")
                version("dhizukuApi", "2.7.0")
                version("navigationKtx", "2.9.8")
                version("workRuntimeKtx", "2.11.2")
            }
        }
    }
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "Hail"
include(":app", ":firewall")
