package app.pervestiga.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.ptr.IntByReference
import java.io.File

fun main(args: Array<String>) = pervestiga(Windows, args)

object Windows : Computer {
    override val own = File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"), "Pervestiga")
    override val programs = "Scripts"
    override val python = "Scripts\\python.exe"
    override fun program(name: String) = "$name.exe"
    override val bin = "Recycle Bin"
    override val release = Release("https://github.com/Ozovehe01/pervestiga-desktop/releases/download/windows", "Pervestiga-Setup.exe")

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

    /** Windows 11 takes the colours; Windows 10 only whether they are dark. */
    override fun frame(window: java.awt.Window, ground: Int, ink: Int, dark: Boolean) {
        runCatching {
            val dwm = Native.load("dwmapi", Dwm::class.java)
            val at = Native.getComponentPointer(window)
            fun set(what: Int, to: Int) = dwm.DwmSetWindowAttribute(at, what, IntByReference(to), 4)
            fun bgr(c: Int) = (c and 0xff shl 16) or (c and 0xff00) or (c shr 16 and 0xff)
            set(20, if (dark) 1 else 0) // DWMWA_USE_IMMERSIVE_DARK_MODE
            set(35, bgr(ground)) // DWMWA_CAPTION_COLOR
            set(36, bgr(ink)) // DWMWA_TEXT_COLOR
        }
    }

    @Suppress("FunctionName")
    private interface Dwm : Library { fun DwmSetWindowAttribute(window: Pointer, what: Int, to: IntByReference, size: Int): Int }

    /** By Windows itself, with the user's own sign-in to it (DPAPI). */
    override fun sealed(bytes: ByteArray): ByteArray = Crypt32Util.cryptProtectData(bytes)
    override fun unsealed(bytes: ByteArray): ByteArray = Crypt32Util.cryptUnprotectData(bytes)

    override fun reveal(file: File) {
        ProcessBuilder(if (file.isDirectory) listOf("explorer.exe", file.path) else listOf("explorer.exe", "/select,", file.path)).start()
    }
}
