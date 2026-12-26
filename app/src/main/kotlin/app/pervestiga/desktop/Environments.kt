package app.pervestiga.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Each note's own Python, in its folder where every tool looks for one (.venv): what is installed for one note is
 * there for its cells, its terminal and any program that opens the folder, and changes no other note. uv makes them:
 * it finds the computer's Python or gets one, and packages used by many notes take their room once.
 */
class Environments(private val computer: Computer, private val uv: File) {
    /** The app was started from its source without uv, or it was taken away. */
    val able get() = uv.canExecute()
    val program: String get() = if (able) uv.path else ""
    private val locks = ConcurrentHashMap<String, Mutex>()
    /** Those whose tools couldn't be had since the app was opened (no internet, say): not waited for again. */
    private val without = ConcurrentHashMap.newKeySet<String>()

    fun of(note: File) = File(note, NAME)
    private fun python(note: File) = File(of(note), computer.python)

    /** The note's Python; made when there is none. [say] is told what takes a while. */
    suspend fun make(note: File, say: (String) -> Unit = {}): File = locks.getOrPut(note.path) { Mutex() }.withLock {
        runInterruptible(Dispatchers.IO) {
            val mark = File(of(note), MARK)
            if (!python(note).exists()) {
                if (!able) throw NoPython("Python isn’t set up: a part of Pervestiga is missing. Install it again.")
                say(SETTING_UP)
                fun venv(python: String) = uv(note, say, "venv", "--no-project", "--allow-existing", "--relocatable", "--python", python, NAME)
                var made = venv(VERSIONS)
                // uv reaches a Python it got through a link, which some computers don't let a program follow. Asked for one exact version, it uses none.
                if (made.first != 0) got(note)?.let { made = venv(it) }
                if (made.first != 0 || !python(note).exists()) throw NoPython("Python couldn’t be set up. " + made.second.ifEmpty { "Check the internet connection and try again." })
                mark.writeText(of(note).path)
            }
            // One the user made is theirs: it is used as it is.
            if (mark.isFile) {
                val (at, tools) = mark.readText().split("\n").let { it[0] to (it.getOrNull(1) == TOOLS) }
                if (at != of(note).path) { moved(note, at); mark.writeText(of(note).path + if (tools) "\n$TOOLS" else "") }
                if (!tools && able && note.path !in without) {
                    say(SETTING_UP)
                    // pip, for !pip install; IPython, Jupyter's own engine, for a cell's ! and % lines.
                    if (uv(note, say, "pip", "install", "--python", python(note).path, "pip", "ipython").first == 0) mark.writeText(of(note).path + "\n$TOOLS") else without += note.path
                }
            }
            of(note)
        }
    }

    /** The version of the newest Python that uv has got. */
    private fun got(note: File): String? = File(uv(note, {}, "python", "dir").second.lines().last()).listFiles().orEmpty()
        .filter { File(it, "python.exe").isFile || File(it, "bin/python3").isFile }
        .mapNotNull { Regex("cpython-3\\.(1[0-4])\\.(\\d+)-.*").matchEntire(it.name)?.destructured?.let { (minor, patch) -> minor.toInt() to patch.toInt() } }
        .maxWithOrNull(compareBy({ it.first }, { it.second }))?.let { (minor, patch) -> "3.$minor.$patch" }

    private fun uv(note: File, say: (String) -> Unit, vararg args: String): Pair<Int, String> {
        val p = ProcessBuilder(listOf(uv.path, "--no-progress", "--color", "never") + args).directory(note).redirectErrorStream(true)
        p.environment().apply { put("PATH", computer.path); remove("VIRTUAL_ENV") }
        val run = p.start()
        run.outputStream.close()
        val said = mutableListOf<String>()
        try {
            run.inputStream.bufferedReader().forEachLine { line ->
                said += line
                if (line.startsWith("Downloading ")) say("$SETTING_UP · ${line.removePrefix("Downloading ")}")
            }
            return run.waitFor() to said.filter { it.isNotBlank() }.takeLast(4).joinToString("\n") { it.trim() }
        } finally {
            run.destroyForcibly()
        }
    }

    /** The folder has another name or place than when its programs were installed: those that say where their Python is are told. */
    private fun moved(note: File, from: String) {
        val to = of(note).path
        for (f in File(of(note), computer.programs).listFiles().orEmpty()) {
            if (!f.isFile || java.nio.file.Files.isSymbolicLink(f.toPath()) || f.length() > 1 shl 20) continue
            // Letter for byte, so that a Windows program with the path in it stays what it is around it.
            val was = f.readText(Charsets.ISO_8859_1)
            val now = was.replace(from.toByteArray().toString(Charsets.ISO_8859_1), to.toByteArray().toString(Charsets.ISO_8859_1))
            if (now != was) runCatching { f.writeText(now, Charsets.ISO_8859_1) }
        }
    }

    companion object {
        const val NAME = ".venv"
        private const val MARK = "pervestiga"
        private const val SETTING_UP = "Setting up Python for this note"
        private const val TOOLS = "ready"
        /** Those that what people install is made for. */
        private const val VERSIONS = ">=3.10,<3.15"
    }
}

/** Why there is no Python for a note, in words for the user. */
class NoPython(message: String) : Exception(message)
