pluginManagement {
    repositories {
        google()
        maven {
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        maven {
            url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
        }
        mavenCentral()
        maven {
            url = uri("https://maven.rikka.dev/releases")
            content {
                includeGroupByRegex("io\\.github\\.vvb2060.*")
                includeGroupByRegex("org\\.lsposed.*")
                includeGroupByRegex("dev\\.rikka.*")
            }
        }
    }
}

rootProject.name = "SillyGirl"
include(":app")
include(":flagsecure-demo")
project(":flagsecure-demo").projectDir = file("../tests/flagsecure-demo")
