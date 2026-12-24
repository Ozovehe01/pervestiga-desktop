package app.pervestiga.desktop

import app.pervestiga.core.Chunk
import app.pervestiga.core.LastRun
import app.pervestiga.core.Manifest
import app.pervestiga.core.NoteBook
import app.pervestiga.core.Op
import app.pervestiga.core.OutputBuffer
import app.pervestiga.core.RunError
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.RunResult
import app.pervestiga.core.SavedOutputs
import app.pervestiga.core.Stream
import app.pervestiga.core.builtInPackages
import app.pervestiga.core.cellsOf
import app.pervestiga.core.checkManifest
import app.pervestiga.core.cleanLogged
import app.pervestiga.core.deviceError
import app.pervestiga.core.deviceTimeoutMs
import app.pervestiga.core.isOwnModule
import app.pervestiga.core.needsShell
import app.pervestiga.core.notBuiltIn
import app.pervestiga.core.resultFiles
import app.pervestiga.core.toLastRun
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** A cell's run while it goes: what it is doing, and what it has printed. */
data class Going(val status: String, val since: Long? = null, val printed: List<Chunk> = emptyList())

/**
 * Runs the cells, each in the note's folder with the note's own Python, as one started in its terminal would. A note's
 * cells take turns, as they work on the same files; different notes run at the same time. The run is the cell's, not a
 * screen's: it goes on wherever the user is, and what it made is kept.
 */
class Cells(private val computer: Computer, private val library: Library, private val environments: Environments, private val own: File, private val scope: CoroutineScope) {
    private val running = MutableStateFlow<Map<String, Going>>(emptyMap())
    val going: StateFlow<Map<String, Going>> = running
    private val jobs = ConcurrentHashMap<String, Job>()
    private val turns = ConcurrentHashMap<String, Mutex>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** What runs a cell, put where Python can read it. */
    private val runner: File by lazy {
        val dir = File(own, "python").apply { mkdirs() }
        for (name in listOf("cell.py", "pv_capture.py", "pv_desktop.py")) File(dir, name).writeBytes(Cells::class.java.getResourceAsStream("/python/$name")!!.use { it.readBytes() })
        File(dir, "pv_desktop.py")
    }

    fun stop(cellId: String) { jobs[cellId]?.cancel() }

    /** Starts a cell; one that is going is left to it. The job ends once the run is the cell's last. */
    fun run(noteId: String, cellId: String): Job = synchronized(jobs) {
        jobs[cellId]?.takeIf { it.isActive } ?: scope.launch {
            try { carryOut(noteId, cellId) } finally { withContext(NonCancellable) { running.update { it - cellId } } }
        }.also { jobs[cellId] = it }
    }

    /** The notes whose cells are being run one after the other: the one it is at, and how many there are. */
    val rounds: StateFlow<Map<String, Pair<Int, Int>>> get() = round
    private val round = MutableStateFlow<Map<String, Pair<Int, Int>>>(emptyMap())
    private val whole = ConcurrentHashMap<String, Job>()

    /** Whether a cell in this language runs here. */
    fun runs(language: String) = language == "python"

    /** Runs the note's cells from first to last, until one fails. */
    fun runAll(noteId: String): Job = synchronized(whole) {
        whole[noteId]?.takeIf { it.isActive } ?: scope.launch {
            try {
                val ids = library.data.value.cellsOf(noteId).filter { runs(it.language) }.map { it.id }
                for ((i, id) in ids.withIndex()) {
                    round.update { it + (noteId to (i + 1 to ids.size)) }
                    run(noteId, id).join()
                    if (library.data.value.cells[id]?.lastRun?.outcome != RunOutcome.Ok) break
                }
            } finally { round.update { it - noteId } }
        }.also { whole[noteId] = it }
    }

    /** Stops every cell of the note. */
    fun stopAll(noteId: String) {
        whole[noteId]?.cancel()
        library.data.value.cellsOf(noteId).forEach { stop(it.id) }
    }

    private fun now(cellId: String, change: (Going) -> Going) = running.update { it + (cellId to change(it[cellId] ?: Going(""))) }

    private suspend fun carryOut(noteId: String, cellId: String) {
        now(cellId) { Going("Queued") }
        turns.getOrPut(noteId) { Mutex() }.withLock {
            now(cellId) { Going("Starting") }
            library.inStep(noteId) // what a program has just written in the cell's file is what runs
            val cell = library.data.value.cells[cellId] ?: return
            val dir = library.folder(noteId)
            val out = library.run(noteId, cellId, UUID.randomUUID().toString())
            val printed = OutputBuffer { chunk -> now(cellId) { it.copy(printed = it.printed + chunk) } }
            val began = System.currentTimeMillis()
            val result = try {
                if (!runs(cell.language)) throw NoPython("Only Python cells run on this computer so far. In the terminal you can run any language that is installed.")
                val environment = environments.make(dir) { status -> now(cellId) { it.copy(status = status) } }
                now(cellId) { it.copy(status = "Running", since = System.currentTimeMillis()) }
                process(cell.content, dir, environment, out, printed)
            } catch (e: kotlinx.coroutines.CancellationException) {
                RunResult(RunOutcome.Stopped, null, System.currentTimeMillis() - began)
            } catch (e: Exception) {
                RunResult(RunOutcome.Error, RunError(e.message ?: "The cell couldn’t be run.", null), System.currentTimeMillis() - began)
            }
            withContext(NonCancellable) { keep(noteId, cellId, cell.content, printed.chunks, result, out) }
        }
    }

    private suspend fun process(code: String, dir: File, environment: File, out: File, printed: OutputBuffer): RunResult = runInterruptible(Dispatchers.IO) {
        val job = java.nio.file.Files.createTempDirectory(File(own, "jobs").apply { mkdirs() }.toPath(), "cell").toFile()
        val began = System.currentTimeMillis()
        val theirs = { name: String -> isOwnModule(dir, name) }
        // A cell with commands may install what it imports, so nothing is asked of it first.
        File(job, "code").writeText(code)
        File(job, "needs").writeText(if (needsShell(code)) "" else notBuiltIn(code, theirs).joinToString("\n"))
        File(job, "get").writeText(builtInPackages(code).filterKeys { !theirs(it) }.filterValues { !Regex("\\binstall\\b.*\\b${Regex.escape(it)}\\b").containsMatchIn(code) }.entries.joinToString("\n") { (name, pkg) -> "$name $pkg" })
        File(job, "say").writeText("")
        out.mkdirs()
        val start = ProcessBuilder(File(environment, computer.python).path, runner.path, job.path, out.path).directory(dir)
        start.environment().apply {
            keys.removeAll { it.equals("PATH", true) || it == "PYTHONHOME" }
            putAll(computer.using(environment))
            putAll(mapOf("PYTHONUNBUFFERED" to "1", "PYTHONUTF8" to "1", "PV_UV" to environments.program, "MPLCONFIGDIR" to File(own, "matplotlib").path))
            putIfAbsent("KMP_AFFINITY", "none") // cell.py's own is the phone's
        }
        val run = start.start()
        run.outputStream.close()
        try {
            val readers = listOf(follow(run.inputStream) { printed.add(Stream.Stdout, it) }, follow(run.errorStream) { printed.add(Stream.Stderr, it) })
            val limit = deviceTimeoutMs(code)
            if (limit == null) run.waitFor()
            else if (!run.waitFor(limit, TimeUnit.MILLISECONDS)) return@runInterruptible RunResult(RunOutcome.Timeout, null, limit, limitMs = limit)
            // A program it left running may hold its output open: that one is not waited for.
            readers.forEach { it.join(2_000) }
            val ms = System.currentTimeMillis() - began
            val end = File(job, "end").takeIf { it.isFile }?.readText()
            when {
                end == null -> RunResult(RunOutcome.Error, RunError("Python stopped unexpectedly (exit ${run.exitValue()}).", null), ms)
                end.isEmpty() -> RunResult(RunOutcome.Ok, null, ms)
                else -> RunResult(RunOutcome.Error, deviceError("python", end), ms)
            }
        } finally {
            // Stopped or not, nothing of it goes on once the cell has ended.
            if (run.isAlive) run.descendants().forEach { it.destroyForcibly() }
            run.destroyForcibly()
            job.deleteRecursively()
        }
    }

    private fun follow(from: InputStream, to: (String) -> Unit) = Thread {
        runCatching {
            val text = from.reader()
            val part = CharArray(1 shl 14)
            var half = ""
            while (true) {
                val n = text.read(part)
                if (n < 0) break
                // Windows ends its lines with two letters; the second may come later.
                val s = half + String(part, 0, n)
                half = if (s.endsWith('\r')) "\r" else ""
                s.removeSuffix(half).replace("\r\n", "\n").takeIf { it.isNotEmpty() }?.let(to)
            }
            if (half.isNotEmpty()) to(half)
        }
    }.apply { isDaemon = true; start() }

    /** The run becomes the cell's last, and what it made goes in the note's results/. */
    private suspend fun keep(noteId: String, cellId: String, code: String, chunks: List<Chunk>, result: RunResult, out: File) {
        val manifest = withContext(Dispatchers.IO) { runCatching { checkManifest(json.decodeFromString(Manifest.serializer(), File(out, "manifest.json").readText())) }.getOrNull() }
        // Another cell's results, put there while this one ran, are not this one's.
        val items = manifest?.items.orEmpty().filterNot { i -> i.source == "file" && i.name?.let { library.ours(noteId, it) } == true }
        val outputs = if (items.isEmpty()) null else SavedOutputs(items = items, notes = manifest?.notes.orEmpty(), dir = "$cellId/${out.name}")
        val last = toLastRun(chunks, result, "computer", code, outputs = outputs, logged = manifest?.logged?.let(::cleanLogged))
        library.change(Op.PatchCell(cellId, JsonObject(mapOf("last_run" to json.encodeToJsonElement(LastRun.serializer(), last)))))
        library.keepResults(noteId, cellId, last.ranAt, resultFiles(items, here = true).map { (name, file) -> NoteBook.Result(name, File(out, file)) })
    }
}
