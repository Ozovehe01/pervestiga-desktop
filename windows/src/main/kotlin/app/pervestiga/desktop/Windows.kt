package app.pervestiga.desktop

import java.io.File

fun main(args: Array<String>) = pervestiga(Windows, args)

object Windows : Computer {
    override val own = File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"), "Pervestiga")
    override val programs = "Scripts"
    override val python = "Scripts\\python.exe"
    override fun program(name: String) = "$name.exe"

    /** PowerShell: the new one where it is installed, else the one Windows has. It takes PATH as it is given, so nothing has to be run first. */
    override fun shell(environment: File?, work: File): ShellStart {
        val new = path.split(File.pathSeparator).filter { it.isNotBlank() }.map { File(it, "pwsh.exe") }.firstOrNull { it.isFile }
        return ShellStart(listOf(new?.path ?: "powershell.exe", "-NoLogo"), using(environment))
    }

    /** As in Jupyter on Windows. */
    override val command = listOf(System.getenv("ComSpec") ?: "cmd.exe", "/d", "/c")

    override fun reveal(file: File) {
        ProcessBuilder(if (file.isDirectory) listOf("explorer.exe", file.path) else listOf("explorer.exe", "/select,", file.path)).start()
    }
}
