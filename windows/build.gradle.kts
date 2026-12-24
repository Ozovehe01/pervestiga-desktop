import org.jetbrains.compose.desktop.application.dsl.TargetFormat

// Pervestiga for Windows: an installer for one person's account, which needs no administrator.
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.compose)
    alias(desktop.plugins.compose)
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":app"))
    implementation(compose.desktop.windows_x64)
    implementation(desktop.jna)
    implementation(desktop.jna.platform)
    testImplementation(testFixtures(project(":app")))
}

extra["uv"] = mapOf(
    "windows-x64" to listOf(
        "https://files.pythonhosted.org/packages/59/e9/646732e4df8bf1bae092fc6ec6ba7342e761765e21be7abc9407d55d7212/uv-0.13.13-py3-none-win_amd64.whl",
        "1ea07f3b99c765389a9373b132d221da89fe592571a10c561a7f0571c5a2292f",
    ),
)
apply(from = rootProject.file("gradle/uv.gradle.kts"))

compose.desktop.application {
    mainClass = "app.pervestiga.desktop.WindowsKt"
    nativeDistributions {
        targetFormats(TargetFormat.Exe)
        packageName = "Pervestiga"
        packageVersion = "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
        vendor = "Pervestiga"
        modules("java.net.http", "java.management", "java.security.jgss", "java.sql") // Net.kt; the others are what git needs (jdeps says which)
        description = "A lab notebook on your own computer"
        @Suppress("UNCHECKED_CAST")
        appResourcesRootDir.set(extra["resources"] as Provider<Directory>)
        windows {
            iconFile = file("pervestiga.ico")
            // Beside what the app keeps for itself (%LOCALAPPDATA%\Pervestiga), never in it: a program's folder goes when it is
            // removed. One name, as jpackage can't make an installer for one person with a folder in a folder (ICE64); and
            // no other to choose, so that no folder with something else in it can be taken for the program's.
            perUserInstall = true
            installationPath = "PervestigaApp"
            dirChooser = false
            menu = true
            menuGroup = "Pervestiga"
            shortcut = true
            // The same for every version, so that a new one takes the place of the old.
            upgradeUuid = "5d0f3c0e-6f0b-4a55-9d0c-2f8a5a1f7c11"
        }
    }
}
