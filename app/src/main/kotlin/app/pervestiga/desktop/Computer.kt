package app.pervestiga.desktop

import java.io.File

/** How a terminal's shell is started: the command, and what it has in its environment besides the user's own. */
class ShellStart(val command: List<String>, val env: Map<String, String> = emptyMap())

/**
 * What differs between Windows, Mac and Linux: there is one of these in each one's folder, and nothing else in the
 * app asks what system it is on.
 */
interface Computer {
    /** Where the app keeps its own records, apart from the notes. */
    val own: File

    /** GitHub's own program for this system, brought when the user connects GitHub and hasn't got it; null: only theirs is used. */
    val gh: Packed? get() = null

    /** What it knows of each note that the note's folder doesn't say (the cells' order and last runs, the Assistant's chats, what synced). */
    val records: File get() = own

    /** Where the notes are: real folders, in plain sight. */
    val notes: File get() = File(System.getProperty("user.home"), "Pervestiga")

    /** The folder with the programs of a Python environment, and Python's name there. */
    val programs: String get() = "bin"
    val python: String get() = "$programs/python3"

    /** The name of a bundled program. */
    fun program(name: String): String = name

    /** Where programs are looked for, as in the user's own terminal: an app started from its icon isn't told. */
    val path: String get() = System.getenv("PATH").orEmpty()

    /** The user's own shell. [environment] is the note's Python environment, to be in use when it is ready to type in; [work]: a folder for what the shell reads as it starts. */
    fun shell(environment: File?, work: File): ShellStart

    /** What the system is called, and the shell the Assistant's commands are written for. */
    val system: String get() = System.getProperty("os.name")
    val shellName: String get() = File(sh).name

    /**
     * One command of the Assistant's, in a process of its own. [work]: a folder for it alone, in which "folder" says
     * afterwards where the command ended. [typed]: it runs in a terminal, and can be typed to.
     */
    fun command(text: String, work: File, typed: Boolean = false): ShellStart {
        val script = File(work, "command").apply { writeText("trap 'pwd > \"\$PV_END\"' EXIT\n$text\n") }
        return ShellStart(listOf(sh, script.path), mapOf("PV_END" to File(work, "folder").path))
    }

    /** What only this user may read, on the disk: sealed so that nobody else, and no copy of the file elsewhere, can open it, where the system can. */
    fun sealed(bytes: ByteArray): ByteArray = bytes
    fun unsealed(bytes: ByteArray): ByteArray = bytes

    /** Shows a file or a folder in the system's own file manager. */
    fun reveal(file: File)

    /** Gives the frame the system draws around a window the window's own colours, as 0xRRGGBB. */
    fun frame(window: java.awt.Window, ground: Int, ink: Int, dark: Boolean) {}

    /** Only the app itself gets into its installed folder: what comes with it is run from a copy. */
    val closed: Boolean get() = false

    /** Where this system's app is released, once it is. */
    val release: Release? get() = null

    /** The connection is one the user pays for by the amount, as far as the system knows. */
    fun metered(): Boolean = false

    /** Starts [setup], which installs [version] once this app has ended, and opens it. Where that fails, [failed] says so and what is there is opened. */
    fun install(setup: File, version: String, failed: File) {}

    /** What the system calls the place deleted files go to. */
    val bin: String get() = "Trash"

    /** Puts a folder where the user can still take it back from. False when it can't be put there. */
    fun trash(file: File): Boolean = runCatching { java.awt.Desktop.getDesktop().moveToTrash(file) }.getOrDefault(false)
}

private val sh = listOf("/bin/bash", "/usr/bin/bash").firstOrNull { File(it).canExecute() } ?: "/bin/sh"

/** A folder on the way to a program, before the ones that are there. */
internal fun Computer.pathWith(environment: File?): String =
    if (environment == null) path else File(environment, programs).path + File.pathSeparator + path

/** The environment variables that say a Python environment is in use, as its own `activate` does. */
fun Computer.using(environment: File?): Map<String, String> =
    if (environment == null) mapOf("PATH" to path) else mapOf("PATH" to pathWith(environment), "VIRTUAL_ENV" to environment.path)
