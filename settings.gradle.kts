// One app for three systems. app/ is all of it that is the same everywhere; windows/, mac/ and linux/ are each
// a program of their own around it, built, tested and released apart. The notebook itself is the Android app's
// (shared/, at a fixed version of its repository), so there is one copy of it.
pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
        google()
    }
}
// Another checkout of the Android repository, while something is changed in both: -Pshared=../pervestiga-android
val shared = file(providers.gradleProperty("shared").getOrElse("shared"))
if (!shared.resolve("core").isDirectory) throw GradleException("The Android repository is missing from shared/. Run: git submodule update --init")
gradle.extra["shared"] = shared
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenCentral()
        google()
    }
    versionCatalogs {
        create("libs") { from(files(shared.resolve("gradle/libs.versions.toml"))) }
        create("desktop") { from(files("gradle/desktop.versions.toml")) }
    }
}
rootProject.name = "pervestiga-desktop"
include(":core", ":app", ":windows", ":mac", ":linux")
project(":core").projectDir = shared.resolve("core")
