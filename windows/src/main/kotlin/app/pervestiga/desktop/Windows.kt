package app.pervestiga.desktop

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.WString
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Crypt32Util
import com.sun.jna.platform.win32.WinReg
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.ptr.IntByReference
import com.sun.jna.win32.StdCallLibrary
import java.io.File

fun main(args: Array<String>) {
    if (args.isEmpty() && Windows.reopened()) return
    if (Windows.closed) Windows.settleIn()
    pervestiga(Windows, args)
}

object Windows : Computer {
    private val local = File(System.getenv("LOCALAPPDATA") ?: (System.getProperty("user.home") + "\\AppData\\Local"))
    /** The app's name as a package, where it came from the Microsoft Store. */
    private val packaged: String? = runCatching {
        val size = IntByReference(256)
        val name = CharArray(size.value)
        if (Native.load("kernel32", Kernel::class.java).GetCurrentPackageFamilyName(size, name) == 0) Native.toString(name) else null
    }.getOrNull()
    /**
     * What a packaged app writes in AppData is seen by nobody else, and so not by the cells and terminals it starts. The
     * folder Windows keeps for its package is a real one.
     */
    override val own = if (packaged != null) File(local, "Packages\\$packaged\\LocalState\\Pervestiga") else File(local, "Pervestiga")
    /** With the notes for a packaged app: Windows deletes its own folder when it is uninstalled, and installed again it is to have everything. */
    override val records = if (packaged != null) File(notes, ".pervestiga") else own
    override val closed get() = packaged != null

    /** The packaged app's first start: temporary files are where its programs see them, and what the downloaded app knew comes along. */
    internal fun settleIn() {
        val temp = File(own.parentFile, "temp").apply { mkdirs() }
        temp.listFiles().orEmpty().filter { it.lastModified() < System.currentTimeMillis() - 2 * 86_400_000L }.forEach { it.deleteRecursively() }
        System.setProperty("java.io.tmpdir", temp.path)
        // Java's connections (HttpClient, any Selector) begin with one to itself, through a file in the temporary folder that a
        // packaged app can make but not reach. Where it can't be made, Java takes 127.0.0.1 for it.
        System.setProperty("jdk.net.unixdomain.tmpdir", File(temp, "none").path)
        if (own.exists()) return
        val coming = File(own.parentFile, "coming").apply { deleteRecursively() }
        File(local, "Pervestiga").listFiles().orEmpty().filter { it.name !in setOf("python", "programs", "tools", "updates", "commands", "jobs") }.forEach { it.copyRecursively(File(coming, it.name), overwrite = true) { _, _ -> OnErrorAction.SKIP } }
        if (coming.exists()) coming.renameTo(own)
        // Unless it was installed before: what it knew then is newer.
        if (!records.exists()) for (part in listOf("notes", "sync")) File(own, part).takeIf { it.exists() }?.let { from -> if (from.copyRecursively(File(records, part), overwrite = true) { _, _ -> OnErrorAction.SKIP }) from.deleteRecursively() }
    }
    /**
     * Windows' installer follows no link that a person made (RedirectionGuard), nor does any program it starts: an app it
     * opened, and with it every cell and terminal, couldn't use a Python or a package that is reached by one. Such an app
     * is opened again by the desktop, as from its icon. True: this one is to end.
     */
    internal fun reopened(): Boolean = runCatching {
        val app = System.getProperty("jpackage.app-path")
        if (packaged != null || app == null || !guarded) return false
        val mark = File(own, "reopened")
        if (System.currentTimeMillis() - mark.lastModified() < 60_000) return false // it didn't help: once is enough
        own.mkdirs(); mark.writeText("")
        ProcessBuilder(File(System.getenv("SystemRoot"), "explorer.exe").path, app).start()
        true
    }.getOrDefault(false)
    internal val guarded: Boolean get() {
        val flags = IntByReference()
        val kernel = Native.load("kernel32", Kernel::class.java)
        return kernel.GetProcessMitigationPolicy(kernel.GetCurrentProcess(), 16, flags, com.sun.jna.platform.win32.BaseTSD.SIZE_T(4)) && flags.value and 1 != 0
    }

    private val arm = System.getenv("PROCESSOR_ARCHITECTURE").orEmpty().startsWith("ARM", ignoreCase = true)
    override val after by lazy { Brought(File(own, "tools"), arm).folders() + File(System.getenv("APPDATA").orEmpty(), "npm").path + File(System.getProperty("user.home"), ".local\\bin").path }

    // GitHub's release, with the checksums it published for it (gh_2.89.0_checksums.txt).
    override val gh get() = if (arm) Packed("https://github.com/cli/cli/releases/download/v2.89.0/gh_2.89.0_windows_arm64.zip", "dfffa1fba55ae9c1ba53c307038ddce26ace3db29c9af329e98d568eceae7d98", "bin/gh.exe")
        else Packed("https://github.com/cli/cli/releases/download/v2.89.0/gh_2.89.0_windows_amd64.zip", "f3326f6406c98c99701b257d77e2b040eedf83d0176c2c2e9809aa339ceb467e", "bin/gh.exe")
    override val ghSettings get() = System.getenv("GH_CONFIG_DIR")?.ifBlank { null }?.let(::File) ?: System.getenv("XDG_CONFIG_HOME")?.ifBlank { null }?.let { File(it, "gh") } ?: File(System.getenv("APPDATA"), "GitHub CLI")
    override fun remember(name: String, user: String, secret: String): Boolean {
        val bytes = secret.toByteArray()
        val c = Credentials.Credential().apply {
            Type = 1 // generic
            TargetName = WString(name); UserName = WString(user)
            CredentialBlobSize = bytes.size; CredentialBlob = Memory(bytes.size.toLong()).apply { write(0, bytes, 0, bytes.size) }
            Persist = 2 // on this computer
        }
        return Credentials.api.CredWriteW(c, 0)
    }
    /** What a packaged app writes in AppData only it sees; a program it starts writes there for all. */
    override fun hand(part: File, to: File) {
        if (!closed) return super.hand(part, to)
        ProcessBuilder("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-Command", "${'$'}null = New-Item -ItemType Directory -Force (Split-Path ${'$'}env:PV_TO); Copy-Item -LiteralPath ${'$'}env:PV_FROM -Destination ${'$'}env:PV_TO -Force")
            .redirectErrorStream(true).apply { environment() += mapOf("PV_FROM" to part.path, "PV_TO" to to.path) }.start().let { p -> p.outputStream.close(); p.inputStream.use { it.readAllBytes() }; p.waitFor() }
    }
    override val programs = "Scripts"
    override val python = "Scripts\\python.exe"
    override fun program(name: String) = "$name.exe"
    override val bin = "Recycle Bin"
    /** The Store updates its own. */
    override val release = if (packaged != null) null else Release("https://github.com/Ozovehe01/pervestiga-desktop/releases/download/windows", "Pervestiga-Setup.exe")

    /** PowerShell: the new one where it is installed, else the one Windows has. It takes PATH as it is given, so nothing has to be run first. */
    override fun shell(environment: File?, work: File): ShellStart {
        hearsStop
        return ShellStart(listOf(powerShell?.path ?: "powershell.exe", "-NoLogo"), using(environment) + scripts(powerShell == null))
    }

    /**
     * As Windows has it now: what was installed since the app started is found in the next terminal, without the app
     * being opened again. What the app was started with comes first.
     */
    override val path: String get() {
        val now = listOf(WinReg.HKEY_LOCAL_MACHINE to "SYSTEM\\CurrentControlSet\\Control\\Session Manager\\Environment", WinReg.HKEY_CURRENT_USER to "Environment")
            .joinToString(File.pathSeparator) { (root, key) -> expanded(set(root, key, "Path").orEmpty()) }
        return (System.getenv("PATH").orEmpty() + File.pathSeparator + now).split(File.pathSeparator).filter { it.isNotBlank() }
            .distinctBy { it.trimEnd('\\').lowercase() }.joinToString(File.pathSeparator)
    }
    private fun set(root: WinReg.HKEY, key: String, name: String): String? =
        runCatching { if (Advapi32Util.registryValueExists(root, key, name)) Advapi32Util.registryGetStringValue(root, key, name) else null }.getOrNull()
    private fun expanded(text: String) = Regex("%([^%;]+)%").replace(text) { m -> System.getenv(m.groupValues[1]) ?: m.value }

    /**
     * The PowerShell that Windows has runs no script until its user allows it, and npm and much else installed is one.
     * In the app's own terminals it follows the newer PowerShell: the user's scripts run, one from the internet has to
     * be signed. A choice made on this computer stands, and nothing outside the app changes.
     */
    private fun scripts(old: Boolean): Map<String, String> = if (old) scripts(System.getenv(SCRIPTS) ?: chosenForScripts) else emptyMap()
    internal fun scripts(chosen: String?) = if (chosen == null) mapOf(SCRIPTS to "RemoteSigned") else emptyMap()
    private val chosenForScripts: String? get() {
        val key = "SOFTWARE\\Microsoft\\PowerShell\\1\\ShellIds\\Microsoft.PowerShell"
        return listOf(WinReg.HKEY_CURRENT_USER, WinReg.HKEY_LOCAL_MACHINE).firstNotNullOfOrNull { set(it, key, "ExecutionPolicy")?.takeIf { p -> p.isNotBlank() && !p.equals("Undefined", true) } }
    }
    internal const val SCRIPTS = "PSExecutionPolicyPreference"
    private val powerShell get() = path.split(File.pathSeparator).filter { it.isNotBlank() }.map { File(it, "pwsh.exe") }.firstOrNull { it.isFile }

    override val system get() = if (System.getProperty("os.name").startsWith("Windows")) System.getProperty("os.name") else "Windows"
    override val shellName get() = if (powerShell != null) "PowerShell 7" else "Windows PowerShell 5.1"

    /**
     * The command is read from a file and run as if typed: its length has no limit, nothing in it needs quoting, and
     * it is no script file, which this computer may not allow. It ends as its last line did.
     */
    override fun command(text: String, work: File, typed: Boolean) = command(text, work, typed, powerShell?.path ?: "powershell.exe")
    internal fun command(text: String, work: File, typed: Boolean, program: String): ShellStart {
        File(work, "command").writeText("$BEFORE\n$text\n$AFTER")
        return ShellStart(
            listOfNotNull(program, "-NoLogo", "-NoProfile", "-NonInteractive".takeUnless { typed }, "-Command", ". ([scriptblock]::Create([IO.File]::ReadAllText(\$env:PV_COMMAND)))"),
            mapOf("PV_COMMAND" to File(work, "command").path, "PV_END" to File(work, "folder").path) + scripts(program.endsWith("powershell.exe")),
        )
    }
    /**
     * Words in UTF-8 both ways and in the files it writes, lines as wide as they are written, and no progress bars drawn
     * into the output. Where the command left off is kept however it ends: by its last line, by exit, or by an error.
     */
    private val BEFORE = """
        try { [Console]::OutputEncoding = New-Object Text.UTF8Encoding ${'$'}false } catch {}
        ${'$'}OutputEncoding = New-Object Text.UTF8Encoding ${'$'}false
        ${'$'}ProgressPreference = 'SilentlyContinue'
        if (${'$'}PSVersionTable.PSVersion.Major -lt 6) { foreach (${'$'}pvOne in 'Out-File', 'Set-Content', 'Add-Content', 'Get-Content', 'Export-Csv', 'Import-Csv', 'Select-String') { ${'$'}PSDefaultParameterValues["${'$'}{pvOne}:Encoding"] = 'utf8' } }
        ${'$'}null = Register-EngineEvent PowerShell.Exiting -SupportEvent -Action { try { [IO.File]::WriteAllText(${'$'}env:PV_END, (Get-Location -PSProvider FileSystem).ProviderPath) } catch {} }
        try { ${'$'}pvSize = ${'$'}Host.UI.RawUI.BufferSize; if (${'$'}pvSize.Width -lt 200 -and [Console]::IsOutputRedirected) { ${'$'}pvSize.Width = 200; ${'$'}Host.UI.RawUI.BufferSize = ${'$'}pvSize } } catch {}
        ${'$'}global:LASTEXITCODE = 0
    """.trimIndent()
    private val AFTER = """
        ${'$'}pvWell = ${'$'}?
        if (${'$'}pvWell) { exit 0 } elseif (${'$'}LASTEXITCODE) { exit ${'$'}LASTEXITCODE } else { exit 1 }
    """.trimIndent()

    /**
     * Ctrl C stops what runs in a terminal. Whoever started the app may have had it, and with it all that it starts,
     * take no notice of that (a launcher, a program that began it in the background): that is undone, once.
     */
    private val hearsStop by lazy { runCatching { Native.load("kernel32", Kernel::class.java).SetConsoleCtrlHandler(null, false) } }

    @Suppress("FunctionName")
    private interface Kernel : Library {
        fun SetConsoleCtrlHandler(handler: Pointer?, add: Boolean): Boolean
        fun GetCurrentProcess(): Pointer
        fun GetProcessMitigationPolicy(process: Pointer, policy: Int, to: IntByReference, size: com.sun.jna.platform.win32.BaseTSD.SIZE_T): Boolean
        fun GetCurrentPackageFamilyName(size: IntByReference, name: CharArray): Int
    }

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

    /** Windows' own mark on a connection ("Set as metered connection", or a phone's hotspot). Only the PowerShell that comes with Windows can ask for it. */
    override fun metered() = runCatching {
        val p = ProcessBuilder(
            "powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-Command",
            "${'$'}n = [Windows.Networking.Connectivity.NetworkInformation, Windows.Networking.Connectivity, ContentType = WindowsRuntime]; [string]${'$'}n::GetInternetConnectionProfile().GetConnectionCost().NetworkCostType",
        ).redirectErrorStream(true).start()
        p.outputStream.close()
        val said = p.inputStream.use { it.readAllBytes() }.decodeToString().trim()
        said == "Fixed" || said == "Variable"
    }.getOrDefault(false)

    /**
     * By a PowerShell of Windows' own that goes on when this app ends. It isn't in the app's folder, which goes with the old
     * version. The installer shows how far it is, and opens the app (windows/build.gradle.kts).
     */
    override fun install(setup: File, version: String, failed: File) {
        val app = System.getProperty("jpackage.app-path") ?: return
        val page = release?.installer ?: return
        failed.delete()
        val p = ProcessBuilder("powershell.exe", "-NoLogo", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", ". ([scriptblock]::Create(${'$'}env:PV_UPDATE))")
        p.directory(setup.parentFile)
        p.redirectErrorStream(true).redirectOutput(File(setup.parentFile, "log.txt"))
        p.environment().keys.removeAll { it.startsWith("_JPACKAGE") } // what the app's starter leaves for itself
        p.environment() += mapOf("PV_UPDATE" to INSTALL, "PV_APP" to app, "PV_SETUP" to setup.path, "PV_FAILED" to failed.path, "PV_VERSION" to version, "PV_PAGE" to page, "PV_ID" to ProcessHandle.current().pid().toString())
        p.start()
    }
    private val INSTALL = """
        ${'$'}app = ${'$'}env:PV_APP; ${'$'}setup = ${'$'}env:PV_SETUP; ${'$'}failed = ${'$'}env:PV_FAILED; ${'$'}version = ${'$'}env:PV_VERSION; ${'$'}page = ${'$'}env:PV_PAGE; ${'$'}id = ${'$'}env:PV_ID
        Get-ChildItem env:PV_* | Remove-Item
        Wait-Process -Id ${'$'}id -Timeout 60 -ErrorAction SilentlyContinue
        ${'$'}code = -1
        try { ${'$'}i = Start-Process ${'$'}setup -ArgumentList '/passive', '/norestart' -PassThru; ${'$'}null = ${'$'}i.Handle; ${'$'}i.WaitForExit(); ${'$'}code = ${'$'}i.ExitCode } catch { ${'$'}_ }
        "The installer ended with ${'$'}code"
        if (${'$'}code -in 0, 3010) { foreach (${'$'}n in 1..15) { if (Get-Process Pervestiga -ErrorAction SilentlyContinue) { exit }; Start-Sleep 1 } }
        else { Set-Content ${'$'}failed "${'$'}version ${'$'}code" }
        if (Test-Path ${'$'}app) { Start-Process ${'$'}app -WorkingDirectory (Split-Path ${'$'}app) } else { Start-Process ${'$'}page }
    """.trimIndent()

    override fun reveal(file: File) {
        ProcessBuilder(if (file.isDirectory) listOf("explorer.exe", file.path) else listOf("explorer.exe", "/select,", file.path)).start()
    }
}

/** Windows' own store of sign-ins (Credential Manager), where git and gh keep theirs. */
internal interface Credentials : StdCallLibrary {
    @Structure.FieldOrder("Flags", "Type", "TargetName", "Comment", "LastWritten", "CredentialBlobSize", "CredentialBlob", "Persist", "AttributeCount", "Attributes", "TargetAlias", "UserName")
    open class Credential : Structure() {
        @JvmField var Flags = 0
        @JvmField var Type = 0
        @JvmField var TargetName: WString? = null
        @JvmField var Comment: WString? = null
        @JvmField var LastWritten = WinBase.FILETIME()
        @JvmField var CredentialBlobSize = 0
        @JvmField var CredentialBlob: Pointer? = null
        @JvmField var Persist = 0
        @JvmField var AttributeCount = 0
        @JvmField var Attributes: Pointer? = null
        @JvmField var TargetAlias: WString? = null
        @JvmField var UserName: WString? = null
    }
    fun CredWriteW(credential: Credential, flags: Int): Boolean
    companion object { val api: Credentials by lazy { Native.load("advapi32", Credentials::class.java) } }
}
