pluginManagement {
    repositories {
        maven { url = uri("/root/.m2-local") }
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        maven { url = uri("/root/.m2-local") }
        google()
        mavenCentral()
    }
}
rootProject.name = "My Radio"
include(":app")
