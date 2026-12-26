import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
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
extra["ruff"] = mapOf(
    "windows-x64" to listOf(
        "https://files.pythonhosted.org/packages/d0/a0/f08c1631bfd81faa6a90eaf70c37c786c11bed2046302b56bb506c25e1a0/ruff-0.17.3-py3-none-win_amd64.whl",
        "56b8ffb3f3b3cbccb8b76b71b38261b7ed982ef5d20f5b447b1b61a7f4949b24",
    ),
)
apply(from = rootProject.file("gradle/programs.gradle.kts"))

// The installer is jpackage's own, and does two things more: it asks an app that is open to close, before anything is replaced or
// removed, and opens the app when it is done (not where it was told to be silent). It asks as Windows does when a person signs out.
// By the desktop: what the installer starts itself follows no link that a person made (RedirectionGuard), and neither would its Python.
// A close message goes to every window of the app, and closed with it is the hidden one by which Java ends: the app then never does.
val template by tasks.registering {
    val to = layout.buildDirectory.dir("installer")
    outputs.dir(to)
    doLast {
        val own = Files.readString(Path.of(URI("jrt:/jdk.jpackage/jdk/jpackage/internal/resources/main.wxs")))
        val end = "</Product>"
        check(own.split(end).size == 2) { "jpackage's installer isn't as it was" }
        val more = """
            <util:CloseApplication Id="PvClose" Target="Pervestiga.exe" CloseMessage="no" EndSessionMessage="yes" RebootPrompt="no" Timeout="20" />
            <CustomAction Id="PvOpen" Directory="INSTALLDIR" ExeCommand="&quot;[WindowsFolder]explorer.exe&quot; &quot;[INSTALLDIR]Pervestiga.exe&quot;" Return="asyncNoWait" />
            <InstallExecuteSequence>
              <Custom Action="WixCloseApplications" Before="RemoveExistingProducts" />
              <Custom Action="PvOpen" After="InstallFinalize">NOT REMOVE AND UILevel &gt;= 3</Custom>
            </InstallExecuteSequence>
        """.trimIndent()
        to.get().file("main.wxs").asFile.writeText(own.replace(end, more + "\n" + end))
    }
}
// Made here and not by Compose's packageExe, which gives jpackage a template folder of its own.
val packageSetup by tasks.registering(Exec::class) {
    group = "compose desktop"
    description = "Makes the installer, build/compose/binaries/main/exe."
    dependsOn("createDistributable", template, ":unzipWix")
    val built = layout.buildDirectory.dir("compose/binaries/main")
    val wix = tasks.named<org.jetbrains.compose.desktop.application.tasks.AbstractJPackageTask>("packageExe").flatMap { it.wixToolsetDir }
    val from = layout.buildDirectory.dir("installer")
    commandLine(
        System.getProperty("java.home") + "/bin/jpackage.exe", "--type", "exe", "--verbose",
        "--app-image", built.get().dir("app/Pervestiga").asFile.path, "--dest", built.get().dir("exe").asFile.path, "--resource-dir", from.get().asFile.path,
        "--name", "Pervestiga", "--app-version", version(), "--vendor", "Pervestiga", "--description", ABOUT, "--icon", file("pervestiga.ico").path,
        // Beside what the app keeps for itself (%LOCALAPPDATA%\Pervestiga), never in it: a program's folder goes when it is removed. One
        // name, as jpackage can't make an installer for one person with a folder in a folder (ICE64); and no other to choose, so that
        // no folder with something else in it can be taken for the program's.
        "--install-dir", "PervestigaApp", "--win-per-user-install", "--win-menu", "--win-menu-group", "Pervestiga", "--win-shortcut",
        // The same for every version, so that a new one takes the place of the old.
        "--win-upgrade-uuid", "5d0f3c0e-6f0b-4a55-9d0c-2f8a5a1f7c11",
    )
    doFirst {
        built.get().dir("exe").asFile.deleteRecursively()
        val path = environment.keys.firstOrNull { it.equals("PATH", true) } ?: "PATH"
        environment(path, wix.get().asFile.path + File.pathSeparator + environment[path])
    }
}
fun version() = System.getenv("PV_VERSION") ?: "0.1.${System.getenv("GITHUB_RUN_NUMBER") ?: "0"}"
/** Windows shows this as the app's name, in the Task Manager and where a setup asks to close it. */
val ABOUT get() = "Pervestiga"

compose.desktop.application {
    mainClass = "app.pervestiga.desktop.WindowsKt"
    nativeDistributions {
        targetFormats(TargetFormat.Exe)
        packageName = "Pervestiga"
        packageVersion = version()
        vendor = "Pervestiga"
        modules("java.net.http", "java.management", "java.security.jgss", "java.sql") // Net.kt; the others are what git needs (jdeps says which)
        description = ABOUT
        @Suppress("UNCHECKED_CAST")
        appResourcesRootDir.set(extra["resources"] as Provider<Directory>)
        windows {
            iconFile = file("pervestiga.ico")
        }
    }
}
