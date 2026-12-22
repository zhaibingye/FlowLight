pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.google\\..*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("androidx\\..*")
                includeGroupByRegex("com\\.google\\.android.*")
                includeGroup("com.google.testing.platform")
            }
        }
        mavenCentral()
    }
}

check(JavaVersion.current() == JavaVersion.VERSION_25) {
    "FlowLight requires JDK 25 LTS. Gradle is using ${System.getProperty("java.home")}."
}
rootProject.name = "FlowLight"
include(":shared:core", ":shared:transport", ":shared:sender-ui", ":platform:android-media")
include(":apps:android-receiver", ":apps:android-sender", ":apps:desktop")
