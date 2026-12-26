package app.pervestiga.desktop

import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.launch
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class WindowsTest : ComputerTest(Windows) {
    /** npm is a script: the PowerShell that Windows has refuses it as Windows comes, and runs it in the app's terminals. */
    @Test fun aScriptOnPathRuns() {
        val dir = Files.createTempDirectory("scripts").toFile()
        File(dir, "pvtool.ps1").writeText("Write-Output 'it ran'")
        fun said(policy: Map<String, String>): String = ProcessBuilder("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", "pvtool").redirectErrorStream(true).apply {
            environment()["PATH"] = dir.path + File.pathSeparator + Windows.path
            environment() += policy
        }.start().let { p -> p.outputStream.close(); p.inputStream.bufferedReader().readText().also { p.waitFor() } }
        assertTrue("it ran" !in said(mapOf(Windows.SCRIPTS to "Restricted")))
        assertEquals("it ran", said(Windows.scripts(null)).trim())
        assertEquals(emptyMap<String, String>(), Windows.scripts("AllSigned")) // the user's own choice stands
        dir.deleteRecursively()
    }

    /** Without git or gh: GitHub's own program is brought, and GitHub gives a code. The user goes no further here. */
    @Test fun gitHubGivesACode() {
        val dir = Files.createTempDirectory("github").toFile()
        val bare = object : Computer by Windows { override val path get() = ""; override val own get() = dir }
        val code = kotlinx.coroutines.runBlocking {
            val shown = kotlinx.coroutines.CompletableDeferred<String>()
            val asking = launch { try { GitHubAsk(bare).ask { shown.complete(it) } } catch (e: app.pervestiga.core.FriendlyException) { shown.completeExceptionally(e) } }
            kotlinx.coroutines.withTimeout(120_000) { shown.await() }.also { asking.cancel(); asking.join() }
        }
        assertTrue(code, Regex("[A-Z0-9]{4}-[A-Z0-9]{4}").matches(code))
        assertTrue(dir.walk().any { it.name == "gh.exe" })
        dir.deleteRecursively()
    }

    /** gh, brought by the app, is signed in with the app's connection: it finds the key where its own sign-in puts it. */
    @Test fun ghIsSignedInWithTheApp() {
        val dir = Files.createTempDirectory("signed").toFile()
        val gitHub = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/user") { x -> val b = "{\"login\":\"pv-ada\",\"id\":7}".toByteArray(); x.sendResponseHeaders(200, b.size.toLong()); x.responseBody.use { it.write(b) } }
            start()
        }
        val computer = object : Computer by Windows { override val path get() = System.getenv("SystemRoot") + "\\System32"; override val own get() = dir; override val ghSettings get() = File(dir, "gh settings") }
        try {
            val app = GitHub(File(dir, "github"), computer, "http://127.0.0.1:${gitHub.address.port}")
            kotlinx.coroutines.runBlocking { assertTrue(app.accepted("gho_notARealOne123")); app.signInGh() }
            // As in the app's terminal: no path to it is given.
            fun gh(vararg args: String) = ProcessBuilder(listOf("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", "gh " + args.joinToString(" "))).redirectErrorStream(true).apply {
                environment() -= setOf("GH_TOKEN", "GITHUB_TOKEN")
                environment().keys.removeAll { it.equals("PATH", true) }
                environment() += computer.using(null) + ("GH_CONFIG_DIR" to computer.ghSettings.path)
            }.start().let { p -> p.outputStream.close(); p.inputStream.bufferedReader().readText().trim().also { p.waitFor() } }
            assertEquals("gho_notARealOne123", gh("auth", "token"))
            assertEquals("gho_notARealOne123", gh("auth", "token", "--user", "pv-ada"))
            assertTrue(File(dir, "gh settings/hosts.yml").readText().let { "pv-ada" in it && "gho_" !in it })
            // The way out is gh's own.
            gh("auth", "logout", "--hostname", "github.com").let { assertTrue(it, "Logged out" in it) }
        } finally { gitHub.stop(0); dir.deleteRecursively() }
    }

    /** Who has no Node and no git types npm and git: they are got, once, and what npm installs for everywhere is there at once. */
    @Test fun npmAndGitAreGotWhenTheyAreUsed() {
        val dir = Files.createTempDirectory("tools é").toFile()
        val bare = object : Computer by Windows { override val path get() = System.getenv("SystemRoot").let { "$it\\System32;$it;$it\\System32\\WindowsPowerShell\\v1.0" }; override val gh get() = null; override val after = Brought(dir, false).folders() + File(System.getenv("APPDATA"), "npm").path }
        fun said(program: String, command: String): Pair<Int, String> = ProcessBuilder(program, "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", "$command; exit ${'$'}LASTEXITCODE").directory(dir).redirectErrorStream(true).apply {
            environment().keys.removeAll { it.equals("PATH", true) || it.startsWith("npm_config_", true) } // the test machine keeps npm's programs elsewhere
            environment() += bare.using(null) + Windows.scripts(null)
        }.start().let { p -> p.outputStream.close(); val t = p.inputStream.bufferedReader().readText(); p.waitFor() to t }
        for (shell in listOfNotNull("powershell.exe", listOf("C:\\Program Files\\PowerShell\\7\\pwsh.exe").firstOrNull { File(it).isFile })) {
            dir.listFiles().orEmpty().filter { it.name.startsWith("node-") || it.name.startsWith("git-") }.forEach { it.deleteRecursively() }
            said(shell, "npm --version").let { (e, t) -> assertTrue("$e $t", e == 0 && "first time" in t && Regex("(?m)^\\d+\\.\\d+\\.\\d+").containsMatchIn(t)) }
            said(shell, "npm --version").let { (e, t) -> assertTrue("$e $t", e == 0 && "first time" !in t) }
            said(shell, "git --version").let { (e, t) -> assertTrue("$e $t", e == 0 && "git version" in t) }
            said(shell, "git clone --depth 1 https://github.com/Ozovehe01/pervestiga-desktop.git got").let { (e, t) -> assertTrue("$e $t", e == 0 && File(dir, "got/README.md").isFile) }
            File(dir, "got").deleteRecursively()
            said(shell, "npm install -g semver@7.7.2; semver 1.2.3 -i minor").let { (e, t) -> assertTrue("$e $t", e == 0 && "1.3.0" in t) }
            said(shell, "npm uninstall -g semver")
        }
        dir.deleteRecursively()
    }

    /** What is installed while the app is open is found by the next terminal. */
    @Test fun whatIsInstalledMeanwhileIsFound() {
        val was = if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, "Environment", "Path")) Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, "Environment", "Path") else null
        try {
            Advapi32Util.registrySetExpandableStringValue(WinReg.HKEY_CURRENT_USER, "Environment", "Path", was.orEmpty().trimEnd(';') + ";%USERPROFILE%\\pv-new-tool")
            val now = Windows.path.split(';')
            assertTrue(now.toString(), System.getenv("USERPROFILE") + "\\pv-new-tool" in now)
            assertEquals(now.first(), System.getenv("PATH").split(';').first { it.isNotBlank() })
        } finally {
            if (was == null) Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, "Environment", "Path") else Advapi32Util.registrySetExpandableStringValue(WinReg.HKEY_CURRENT_USER, "Environment", "Path", was)
        }
    }
}

class WindowsAssistantTest : AssistantTest(Windows)

/** The same with the PowerShell that every Windows has, where the new one isn't installed. */
private object OldPowerShell : Computer by Windows {
    override fun command(text: String, work: java.io.File, typed: Boolean) = Windows.command(text, work, typed, "powershell.exe")
    override val shellName get() = "Windows PowerShell 5.1"
}

class OldPowerShellTest : ComputerTest(OldPowerShell)

class OldPowerShellAssistantTest : AssistantTest(OldPowerShell)
