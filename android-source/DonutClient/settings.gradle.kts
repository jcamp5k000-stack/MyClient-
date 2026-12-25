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
        maven("https://maven.lenni0451.net/releases")
        maven("https://maven.lenni0451.net/everything")
        maven("https://repo.opencollab.dev/maven-releases")
        maven("https://repo.opencollab.dev/maven-snapshots")
        // Needed only if you pin a -SNAPSHOT protocol build (newest Minecraft versions)
        maven("https://central.sonatype.com/repository/maven-snapshots/")
    }
}

rootProject.name = "DonutClient"
include(":core", ":app")
