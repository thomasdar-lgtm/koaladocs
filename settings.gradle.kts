pluginManagement {
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2") // miroir Google de Maven Central (évite les refus « 429 »)
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven("https://maven-central.storage-download.googleapis.com/maven2") // miroir Google de Maven Central (évite les refus « 429 »)
        mavenCentral()
    }
}
rootProject.name = "Koaladocs"
include(":app")
