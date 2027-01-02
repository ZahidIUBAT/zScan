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
        // Tesseract4Android (cz.adaptech) is published via JitPack.
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "zScan"
include(":app")
