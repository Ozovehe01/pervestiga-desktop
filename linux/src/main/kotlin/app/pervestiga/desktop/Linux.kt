package app.pervestiga.desktop

import java.io.File
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    again(args)?.let { exitProcess(it) }
    pervestiga(Linux, args)
}

/**
 * Names of files are in UTF-8 on every Linux. Where the system's language isn't set, Java takes them for ASCII and
 * can't open "Année 1", and only its environment tells it otherwise: the installed app starts itself again with that.
 */
private fun again(args: Array<String>): Int? {
    if (System.getProperty("sun.jnu.encoding").equals("UTF-8", true) || System.getenv("LC_ALL") == UTF8) return null
    val p = ProcessBuilder(listOf(System.getProperty("jpackage.app-path") ?: return null) + args).inheritIO()
    p.environment()["LC_ALL"] = UTF8
    p.environment().keys.removeAll { it.startsWith("_JPACKAGE") } // what its starter leaves for itself
    return p.start().waitFor()
}
private const val UTF8 = "C.UTF-8"

object Linux : Computer {
    override val own = File(System.getenv("XDG_DATA_HOME")?.takeIf { it.startsWith("/") } ?: (System.getProperty("user.home") + "/.local/share"), "pervestiga")
    private val user = UnixShell(System.getenv("SHELL") ?: "/bin/bash")
    /** An app opened from the desktop's menu may not have what the user's shell adds. */
    override val path by lazy { user.path() ?: super.path }
    override fun shell(environment: File?, work: File) = user.start(environment, work, login = false)
    override val command = listOf("/bin/bash", "-c")

    /** Every desktop opens a folder; not every one can point at a file in it. */
    override fun reveal(file: File) {
        ProcessBuilder("xdg-open", (if (file.isDirectory) file else file.parentFile).path).start()
    }
}
