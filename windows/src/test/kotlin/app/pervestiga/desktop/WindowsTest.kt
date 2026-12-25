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
        val bare = object : Computer by Windows { override val path get() = "" }
        val code = kotlinx.coroutines.runBlocking {
            val shown = kotlinx.coroutines.CompletableDeferred<String>()
            val asking = launch { try { GitHubAsk(dir, bare).ask { shown.complete(it) } } catch (e: app.pervestiga.core.FriendlyException) { shown.completeExceptionally(e) } }
            kotlinx.coroutines.withTimeout(120_000) { shown.await() }.also { asking.cancel(); asking.join() }
        }
        assertTrue(code, Regex("[A-Z0-9]{4}-[A-Z0-9]{4}").matches(code))
        assertTrue(dir.walk().any { it.name == "gh.exe" })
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
