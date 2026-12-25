package app.pervestiga.desktop

import app.pervestiga.core.FriendlyException
import app.pervestiga.core.GITHUB_ASK
import app.pervestiga.core.gitHubCode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import java.util.zip.ZipInputStream

/** GitHub's own program as GitHub released it: where it is, what it has to be, and the program in it. */
class Packed(val address: String, val sha256: String, val program: String)

/**
 * The user's leave to read and write their repositories, asked for by GitHub's own program (gh): theirs, or one
 * brought into [folder] the first time. They allow it on GitHub's page, with the code [ask] shows.
 */
class GitHubAsk(private val folder: File, private val computer: Computer) {
    private fun installed() = computer.path.split(File.pathSeparator).filter { it.isNotBlank() }.flatMap { listOf(File(it, "gh.exe"), File(it, "gh")) }.firstOrNull { it.isFile && it.canExecute() }
    val can: Boolean get() = computer.gh != null || installed() != null

    private suspend fun program(): File {
        installed()?.let { return it }
        val packed = computer.gh ?: throw FriendlyException("GitHub’s sign-in isn’t available on this computer.")
        val at = File(folder, packed.sha256.take(12) + "/" + packed.program.substringAfterLast('/'))
        if (at.isFile) return at
        val zip = File(folder, "gh.zip")
        try {
            if (!Net.file(packed.address, emptyMap(), to = zip).ok) throw FriendlyException("GitHub can’t be reached. Check your connection and try again.")
            withContext(Dispatchers.IO) {
                val sum = MessageDigest.getInstance("SHA-256").digest(zip.readBytes()).joinToString("") { "%02x".format(it) }
                if (sum != packed.sha256) throw FriendlyException("The download from GitHub was damaged. Try again.")
                val part = File(at.path + ".part").apply { parentFile.mkdirs() }
                ZipInputStream(zip.inputStream()).use { z ->
                    generateSequence { z.nextEntry }.firstOrNull { it.name == packed.program } ?: throw FriendlyException("The download from GitHub was damaged. Try again.")
                    part.outputStream().use { z.copyTo(it) }
                }
                part.setExecutable(true)
                java.nio.file.Files.move(part.toPath(), at.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        } finally { zip.delete() }
        return at
    }

    /** The key GitHub gives. gh's own copy of it doesn't stay. */
    suspend fun ask(onCode: (String) -> Unit): String {
        val gh = program()
        return withContext(Dispatchers.IO) {
            val own = java.nio.file.Files.createTempDirectory("pervestiga-github").toFile()
            fun start(args: List<String>) = ProcessBuilder(listOf(gh.path) + args).redirectErrorStream(args[1] == "login").apply {
                environment() -= setOf("GH_TOKEN", "GITHUB_TOKEN")
                environment() += mapOf("GH_CONFIG_DIR" to own.path, "GH_PROMPT_DISABLED" to "1", "GH_NO_UPDATE_NOTIFIER" to "1")
            }.start().also { it.outputStream.close() }
            var p = start(GITHUB_ASK)
            try {
                val printed = StringBuilder()
                var code: String? = null
                runInterruptible {
                    // Leaving ends the program below, and so this reading.
                    while (p.isAlive || p.inputStream.available() > 0) {
                        val n = p.inputStream.available()
                        if (n == 0) { Thread.sleep(100); continue }
                        printed.append(p.inputStream.readNBytes(n).decodeToString())
                        if (code == null) gitHubCode(printed.toString())?.let { code = it; onCode(it) }
                    }
                }
                if (p.exitValue() != 0) throw FriendlyException(
                    if (code == null) "GitHub couldn’t be asked. Check your connection and try again." else if ("denied" in printed) "GitHub wasn’t connected: it was cancelled there." else "The code ran out before it was allowed. Try again.",
                )
                p = start(listOf("auth", "token", "--hostname", "github.com"))
                val key = runInterruptible { p.inputStream.readBytes().decodeToString().trim().also { p.waitFor(20, TimeUnit.SECONDS) } }
                key.ifEmpty { throw FriendlyException("GitHub didn’t answer. Try again.") }
            } finally { p.descendants().forEach { it.destroy() }; p.destroyForcibly().waitFor(5, TimeUnit.SECONDS); own.deleteRecursively() }
        }
    }
}
