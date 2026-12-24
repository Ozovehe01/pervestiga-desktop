package app.pervestiga.desktop

import java.io.File

fun main(args: Array<String>) = pervestiga(Mac, args)

object Mac : Computer {
    override val own = File(System.getProperty("user.home"), "Library/Application Support/Pervestiga")
    private val user = UnixShell(System.getenv("SHELL") ?: "/bin/zsh")
    /** An app opened from the Dock has only the system's own folders: the rest (Homebrew's) is asked of the user's shell. */
    override val path by lazy { user.path() ?: super.path }
    override fun shell(environment: File?, work: File) = user.start(environment, work, login = true)
    override val command = listOf("/bin/bash", "-c")

    override fun reveal(file: File) {
        ProcessBuilder(if (file.isDirectory) listOf("open", file.path) else listOf("open", "-R", file.path)).start()
    }
}
