package app.pervestiga.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.io.File

fun main(args: Array<String>) = pervestiga(Windows, args)

object Windows : Computer {
    override val own = File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"), "Pervestiga")
    override val programs = "Scripts"
    override val python = "Scripts\\python.exe"
    override fun program(name: String) = "$name.exe"
    override val bin = "Recycle Bin"

    /** PowerShell: the new one where it is installed, else the one Windows has. It takes PATH as it is given, so nothing has to be run first. */
    override fun shell(environment: File?, work: File): ShellStart {
        hearsStop
        val new = path.split(File.pathSeparator).filter { it.isNotBlank() }.map { File(it, "pwsh.exe") }.firstOrNull { it.isFile }
        return ShellStart(listOf(new?.path ?: "powershell.exe", "-NoLogo"), using(environment))
    }

    /**
     * Ctrl C stops what runs in a terminal. Whoever started the app may have had it, and with it all that it starts,
     * take no notice of that (a launcher, a program that began it in the background): that is undone, once.
     */
    private val hearsStop by lazy { runCatching { Native.load("kernel32", Kernel::class.java).SetConsoleCtrlHandler(null, false) } }

    @Suppress("FunctionName")
    private interface Kernel : Library { fun SetConsoleCtrlHandler(handler: Pointer?, add: Boolean): Boolean }

    override fun reveal(file: File) {
        ProcessBuilder(if (file.isDirectory) listOf("explorer.exe", file.path) else listOf("explorer.exe", "/select,", file.path)).start()
    }
}
