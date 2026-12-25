package app.pervestiga.desktop

import app.pervestiga.core.ChangeKind
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.JobEnd
import app.pervestiga.core.MachineEdited
import app.pervestiga.core.MachineFileChange
import app.pervestiga.core.MachineLimits
import app.pervestiga.core.MachineText
import app.pervestiga.core.MachineWrote
import app.pervestiga.core.OwnComputer
import app.pervestiga.core.ShellOutput
import app.pervestiga.core.Stamp
import app.pervestiga.core.TerminalJob
import app.pervestiga.core.TerminalNow
import app.pervestiga.core.Tty
import app.pervestiga.core.Workspace
import app.pervestiga.core.editPart
import app.pervestiga.core.leftOut
import app.pervestiga.core.isJunction
import app.pervestiga.core.readPage
import app.pervestiga.core.real
import app.pervestiga.core.writeWhole
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.future.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/** A command left running, as the user is shown it. */
data class Running(val job: String, val command: String, val since: Long)

/**
 * The user's own computer as the Assistant works on it in one note: each command is a process of its own, begun where
 * the last one ended, with the note's Python in use. A program that is to be typed to opens in the note's terminal,
 * where the user sees it and can type too. What commands and cells change in the note's folder can be taken back;
 * what the user or the app changes meanwhile is never counted as theirs. [typed]: what is written in the window is the
 * note's, before its files are looked at.
 */
class LocalMachine(
    private val computer: Computer, private val library: Library, private val environments: Environments, private val shells: Shells,
    private val noteId: String, private val own: File, private val scope: CoroutineScope, private val typed: suspend () -> Unit = {},
) : OwnComputer {
    /** What a command has printed. Only the last of it is held. */
    private class Printed {
        private val text = StringBuilder()
        private var gone = 0L
        @get:Synchronized val size get() = gone + text.length
        @Synchronized fun add(s: String) {
            text.append(s)
            if (text.length > 2 * HELD) (text.length - HELD).let { text.delete(0, it); gone += it }
        }
        @Synchronized fun from(at: Long): String = text.substring((at - gone).coerceIn(0, text.length.toLong()).toInt()).take(CHUNK)
        /** Where [from] stopped. */
        @Synchronized fun after(at: Long): Long = maxOf(at, gone).let { minOf(it + CHUNK, size) }
    }

    private class Task(val id: String, val command: String, val tty: Tty?) {
        val out = Printed()
        val began = System.currentTimeMillis()
        @Volatile var process: Process? = null
        @Volatile var shell: Shell? = null
        @Volatile var stopping = false
        @Volatile var end: JobEnd? = null
        @Volatile var ended = 0L
        /** What it changed in the note's folder. */
        @Volatile var changed: Set<String> = emptySet()
    }

    private val tasks = ConcurrentHashMap<String, Task>()
    private val count = AtomicInteger()
    private val going = MutableStateFlow<List<Running>>(emptyList())
    /** The commands that are running, oldest first. */
    val running: StateFlow<List<Running>> get() = going
    private fun tell() { going.value = tasks.values.filter { it.end == null }.sortedBy { it.began }.map { Running(it.id, it.command, it.began) } }

    private val folder: File get() = runCatching { library.folder(noteId) }.getOrNull()?.takeIf { it.isDirectory && noteId in library.data.value.notes } ?: throw FriendlyException("The note’s folder is gone.")
    @Volatile private var at: File? = null
    /** Where the next command starts. */
    private fun cwd(): File = at?.takeIf { it.isDirectory } ?: folder

    // ---------------------------------------------------------------- commands

    override suspend fun run(command: String, wait: Double, limit: Int?, mark: String?, tty: Tty?, tab: Int, gpuOk: Boolean?): ShellOutput {
        folder
        val t = Task("p${count.incrementAndGet()}", command, tty)
        tasks[t.id] = t
        tell()
        scope.launch(Dispatchers.IO) { carryOut(t, limit ?: MachineLimits.COMMAND_S) }
        // Until it is known by its number nobody else can stop it.
        return try { poll(t.id, 0, wait, mark) } catch (e: CancellationException) { withContext(NonCancellable) { stop(t.id) }; throw e }
    }

    private suspend fun carryOut(t: Task, limit: Int) {
        val work = File(own, "commands").apply { mkdirs() }.let { java.nio.file.Files.createTempDirectory(it.toPath(), "command").toFile() }
        var began = System.nanoTime()
        fun ended(exit: Int?, why: String = "") = JobEnd(exit, if (t.stopping) "stopped" else why, (System.nanoTime() - began) / 1e9)
        var end: JobEnd? = null
        var before: Look? = null
        try {
            typed()
            library.inStep(noteId)
            val dir = folder
            // Without the note's Python a command is still a command.
            val environment = try { environments.make(dir) } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            before = look()
            began = System.nanoTime()
            if (t.stopping) { end = ended(null); return }
            val start = computer.command(t.command, work, typed = t.tty != null)
            val more = computer.using(environment) + start.env + mapOf("PYTHONUNBUFFERED" to "1", "PYTHONUTF8" to "1")
            if (t.tty != null) {
                val shell = shells.run(noteId, Shell.Program(ShellStart(start.command, more), cwd(), t.command.trim().lines().first().take(40), t.out::add), t.tty)
                t.shell = shell
                val over = withTimeoutOrNull(limit * 1_000L) { shell.ended.first { it } } != null
                end = shell.problem.value?.let { ended(null, it) } ?: if (over) ended(shell.exit, if (shell.exit == null) "stopped" else "") else ended(null, "limit")
                shells.close(noteId, shell)
            } else {
                val p = ProcessBuilder(start.command).directory(cwd()).redirectErrorStream(true)
                p.environment().apply { keys.removeAll { it.equals("PATH", true) || it == "PYTHONHOME" || it == "VIRTUAL_ENV" }; putAll(more) }
                val run = p.start()
                t.process = run
                if (t.stopping) kill(run)
                run.outputStream.close()
                val reader = Thread { runCatching {
                    val from = run.inputStream.reader()
                    val part = CharArray(1 shl 14)
                    while (true) { val n = from.read(part); if (n < 0) break; t.out.add(String(part, 0, n)) }
                } }.apply { isDaemon = true; start() }
                val until = System.nanoTime() + limit * 1_000_000_000L
                var why = ""
                while (withTimeoutOrNull(500) { run.onExit().await() } == null) {
                    if (System.nanoTime() > until) why = "limit" else if (t.out.size > MOST) why = "output" else continue
                    kill(run)
                    break
                }
                run.onExit().await()
                // A program it left running may hold its output open: that one is not waited for.
                reader.join(2_000)
                end = ended(run.exitValue(), why)
            }
            File(work, "folder").takeIf { it.isFile }?.readText()?.trim()?.let(::File)?.takeIf { it.isDirectory }?.let { at = it }
        } catch (e: CancellationException) { t.stopping = true; end = ended(null); throw e } catch (e: Exception) {
            end = ended(null, e.message ?: "It couldn’t be started.")
        } finally {
            withContext(NonCancellable) {
                runCatching { library.inStep(noteId); before?.let { t.changed = changedSince(it, t) } }
                runCatching { work.deleteRecursively() }
                t.ended = System.currentTimeMillis()
                t.end = end ?: ended(null, "It couldn’t be started.")
                tasks.values.filter { it.end != null }.sortedBy { it.ended }.dropLast(KEPT).forEach { tasks -= it.id }
                tell()
            }
        }
    }

    /** It and all it started. */
    private fun kill(p: Process) { p.descendants().toList().forEach { it.destroyForcibly() }; p.destroyForcibly() }

    private fun task(job: String) = tasks[job] ?: throw FriendlyException("There is no job $job here any more.")

    override suspend fun poll(job: String, at: Long, wait: Double, mark: String?): ShellOutput = withContext(Dispatchers.IO) {
        val t = task(job)
        val began = System.nanoTime()
        fun waited() = (System.nanoTime() - began) / 1e9
        var had = -1L
        var grew = began
        var new: Long? = null
        while (true) {
            if (t.out.size != had) { had = t.out.size; grew = System.nanoTime() }
            val quiet = (System.nanoTime() - grew) / 1e9
            if (t.out.size > at && new == null) new = System.nanoTime()
            // A quick command answers whole; a long one once it has said something new, and paused. One that draws a screen: at once.
            val news = t.out.size > at && if (t.tty != null) quiet > 0.05 || (System.nanoTime() - (new ?: began)) / 1e9 > 0.15 else waited() > 1.5 && (quiet > 0.15 || waited() > 3)
            if (t.end != null || t.out.size - at >= CHUNK || waited() >= wait.coerceIn(0.0, 50.0) || news) break
            delay(if (t.tty == null) 40 else 15)
        }
        val end = t.end
        val text = t.out.from(at)
        val to = t.out.after(at)
        val done = end.takeIf { to >= t.out.size }
        val size = t.shell?.let { s -> synchronized(s.screen) { Tty(s.screen.columns, s.screen.lines) } }
        ShellOutput(job, text, to, done, cwd().path, tasks.values.filter { it.end == null }.map { it.id }.sorted(), if (done != null && mark != null) changes(mark, t.changed) else null, size?.columns, size?.lines)
    }

    override suspend fun stop(job: String): ShellOutput = withContext(Dispatchers.IO) {
        val t = task(job)
        t.stopping = true
        t.process?.let(::kill)
        t.shell?.close()
        withTimeoutOrNull(4_000) { while (t.end == null) delay(20) }
        ShellOutput(job, at = t.out.size, done = t.end, cwd = cwd().path)
    }

    override suspend fun type(job: String, text: String) {
        val t = task(job)
        if (t.end != null) return
        withTimeoutOrNull(3_000) { while (t.shell == null && t.end == null) delay(20) }
        (t.shell ?: throw FriendlyException("Job $job can’t be typed to: it wasn’t opened with interactive.")).type(text)
    }
    /** The terminal it is shown in does. */
    override val answers get() = true

    override suspend fun jobs() = TerminalNow(tasks.values.sortedBy { it.began }.map { TerminalJob(it.id, it.command, it.out.from(maxOf(0, it.out.size - 12_000)), done = it.end, size = it.out.size) }, cwd().path)

    /** The app closes, or the note is gone: nothing goes on. */
    fun close() = tasks.values.filter { it.end == null }.forEach { it.stopping = true; it.process?.let(::kill); it.shell?.close() }

    // ---------------------------------------------------------------- files

    /** A path as the Assistant gives it: from where its shell is, or whole. */
    fun place(path: String): File {
        val p = path.trim().ifEmpty { throw FriendlyException("Say which file.") }
        val f = if (p == "~" || p.startsWith("~/") || p.startsWith("~\\")) File(System.getProperty("user.home"), p.drop(2)) else File(p)
        return (if (f.isAbsolute) f else File(cwd(), p)).toPath().normalize().toFile()
    }

    override fun inside(path: String): String? {
        val home = real(folder).toPath()
        val f = real(place(path)).toPath()
        return if (f != home && f.startsWith(home)) home.relativize(f).joinToString("/") else null
    }
    /** What its folder calls it, or its whole path. */
    private fun named(f: File) = inside(f.path) ?: f.path

    private fun notOurs(path: String) {
        val p = inside(path) ?: return
        val instead = when { p == "note.md" -> "write_note or replace_note"; p.startsWith("cells/") -> "add_cell or edit_cell"; p.startsWith("results/") -> "a cell"; else -> return }
        throw FriendlyException("$p is written by the app: change it with $instead.")
    }

    override suspend fun read(path: String, line: Int?): MachineText = withContext(Dispatchers.IO) {
        typed()
        library.inStep(noteId)
        place(path).let { readPage(named(it), path, it, line) }
    }
    override suspend fun write(path: String, text: String): MachineWrote = withContext(Dispatchers.IO) { notOurs(path); place(path).let { writeWhole(named(it), path, it, text) } }
    override suspend fun edit(path: String, find: String, replace: String, all: Boolean): MachineEdited = withContext(Dispatchers.IO) { notOurs(path); place(path).let { editPart(named(it), path, it, find, replace, all) } }

    // ---------------------------------------------------------------- what changed, and taking it back

    private var space: Pair<File, Workspace>? = null
    @Synchronized private fun workspace(): Workspace = folder.let { f ->
        space?.takeIf { it.first == f }?.second ?: Workspace(File(own, "kept"), maxKept = 50L shl 20, maxPoint = 300L shl 20, files = f, leaves = ::left).also { space = f to it }
    }
    /** Rebuilt by tools, or kept by the app another way. */
    private fun left(path: String) = leftOut(path) || path.substringBefore('/').let { it == "results" || it == "kept" || it in subs }
    /** The folders of its sub-notes: what is in them is theirs. */
    private val subs get() = library.subFolders(noteId)
    private fun apps(path: String) = path == "note.md" || path == "cells" || path.startsWith("cells/")

    /** The folder as it is now, to tell later what has changed. */
    private class Look(val files: Map<String, Stamp>, val outside: Int)
    private fun look(): Look {
        val home = folder
        val out = HashMap<String, Stamp>()
        fun walk(dir: File, at: String) {
            for (f in dir.listFiles().orEmpty()) {
                val path = if (at.isEmpty()) f.name else "$at/${f.name}"
                if (left(path) || f.isDirectory && isJunction(f)) continue
                if (f.isDirectory && !java.nio.file.Files.isSymbolicLink(f.toPath())) walk(f, path) else out[path] = Stamp(f.length(), f.lastModified())
            }
        }
        walk(home, "")
        return Look(out, library.outside(noteId))
    }

    /**
     * What has changed since [before]. The app writes the note's own files itself: they count only when something else
     * did. Of a command that went on for long, only the files it made: a file that was there may have been changed by
     * the user meanwhile, and their work isn't undone.
     */
    private fun changedSince(before: Look, by: Task? = null): Set<String> {
        val now = look()
        val long = by != null && System.currentTimeMillis() - by.began > LONG_MS
        return (before.files.keys + now.files.keys).filterTo(HashSet()) { p -> before.files[p] != now.files[p] && !(long && p in before.files) && !(apps(p) && now.outside == before.outside) }
    }

    /** Since each mark: what commands and cells changed. */
    private val theirs = ConcurrentHashMap<String, MutableSet<String>>()
    private fun changes(mark: String, new: Set<String>): List<MachineFileChange> {
        val all = theirs.getOrPut(mark) { ConcurrentHashMap.newKeySet() }.apply { addAll(new) }
        if (all.isEmpty()) return emptyList()
        return workspace().changedSince(mark.toLongOrNull() ?: return emptyList()).filter { it.path in all }.take(400)
            .map { MachineFileChange(it.path, when (it.kind) { ChangeKind.Added -> "added"; ChangeKind.Changed -> "changed"; ChangeKind.Deleted -> "deleted" }) }
    }

    override suspend fun during(mark: String?, run: suspend () -> Unit): List<MachineFileChange> {
        typed()
        library.inStep(noteId)
        val before = withContext(Dispatchers.IO) { look() }
        run()
        library.inStep(noteId)
        return withContext(Dispatchers.IO) { changedSince(before).let { if (mark == null) emptyList() else changes(mark, it) } }
    }

    override suspend fun mark(label: String): String = withContext(Dispatchers.IO) {
        typed()
        library.inStep(noteId)
        workspace().checkpoint(label).id.toString()
    }

    override suspend fun undo(mark: String, only: List<String>) = withContext(Dispatchers.IO) {
        typed()
        library.inStep(noteId)
        val stay = try {
            workspace().putBack(mark.toLongOrNull() ?: throw IOException(), only.toSet())
        } catch (e: IOException) { throw FriendlyException("What it changed can’t be put back: ${e.message ?: "it isn’t kept any more"}.") }
        library.inStep(noteId)
        if (stay.isNotEmpty()) library.say(noteId, "Too large to put back, so left as they are now: ${stay.joinToString(", ")}.")
    }

    private companion object {
        const val CHUNK = 60_000
        const val HELD = 4_000_000
        const val MOST = 50_000_000L
        const val KEPT = 40
        const val LONG_MS = 250_000L
    }
}
