package app.pervestiga.desktop

import app.pervestiga.core.BackgroundRun
import app.pervestiga.core.Chunk
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.PlaceKind
import app.pervestiga.core.ServerOutputs
import app.pervestiga.core.backgroundResult
import app.pervestiga.core.pollDelay
import app.pervestiga.core.readPlace
import app.pervestiga.core.runsOnServer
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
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
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/** A cell's run while it goes: what it is doing, and what it has printed. */
data class Going(val status: String, val since: Long? = null, val printed: List<Chunk> = emptyList(), val cloud: Boolean = false)

/**
 * Runs the cells, each in the note's folder with the note's own Python, as one started in its terminal would. A note's
 * cells take turns, as they work on the same files; different notes run at the same time. The run is the cell's, not a
 * screen's: it goes on wherever the user is, and what it made is kept. In the cloud a cell has a machine of its own,
 * without the note's folder; that run goes on with the app closed, and is found again when it is opened.
 */
class Cells(private val computer: Computer, private val library: Library, private val environments: Environments, private val cloud: Cloud, private val own: File, private val scope: CoroutineScope) {
    private val running = MutableStateFlow<Map<String, Going>>(emptyMap())
    val going: StateFlow<Map<String, Going>> = running
    private val jobs = ConcurrentHashMap<String, Job>()
    private val turns = ConcurrentHashMap<String, Mutex>()
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** What runs a cell, put where Python can read it. */
    private val runner: File by lazy {
        val dir = File(own, "python").apply { mkdirs() }
        for (name in listOf("cell.py", "pv_capture.py", "pv_lacking.py", "pv_desktop.py")) File(dir, name).writeBytes(Cells::class.java.getResourceAsStream("/python/$name")!!.use { it.readBytes() })
        File(dir, "pv_desktop.py")
    }

    /** Told of the note and the cell when someone runs it. */
    internal var asked: (String, String) -> Unit = { _, _ -> }
    /** Told when a run of a cell has ended, before it is saved as the one of that time. */
    internal var ended: (String, String, String?) -> Unit = { _, _, _ -> }

    /** Has what the code names where it runs. */
    internal var place: suspend (String, File, (String) -> Unit) -> Unit = { _, _, _ -> }
    /** Told of a run that is its cell's last now, with the code it was of. */
    internal var kept: suspend (String, String, String, LastRun) -> Unit = { _, _, _, _ -> }

    fun stop(cellId: String) { jobs[cellId]?.cancel() }

    /** Starts a cell; one that is going is left to it. The job ends once the run is the cell's last. [away]: in the cloud, whatever the cell says. [gpuOk]: the Assistant starts it, and whether the user agreed to a GPU. [auto]: nobody asked for it (AutoRuns.kt). */
    fun run(noteId: String, cellId: String, away: Boolean = false, gpuOk: Boolean? = null, auto: Boolean = false): Job = synchronized(jobs) {
        if (!auto) asked(noteId, cellId)
        jobs[cellId]?.takeIf { it.isActive } ?: scope.launch {
            try {
                refused.update { it - cellId }
                val cell = library.data.value.cells[cellId]
                if (cell != null && (away || inCloud(cell.language, cell.content))) carryAway(noteId, cellId, gpuOk) else carryOut(noteId, cellId)
            } finally { withContext(NonCancellable) { running.update { it - cellId } } }
        }.also { jobs[cellId] = it }
    }

    /** The notes whose cells are being run one after the other: the one it is at, and how many there are. */
    val rounds: StateFlow<Map<String, Pair<Int, Int>>> get() = round
    private val round = MutableStateFlow<Map<String, Pair<Int, Int>>>(emptyMap())
    private val whole = ConcurrentHashMap<String, Job>()

    /** Whether a cell in this language runs at all, here or in the cloud. */
    fun runs(language: String) = language == "python" || runsOnServer(language)
    /** Whether this cell is for the cloud: it says so itself, or its language only runs there. */
    fun inCloud(language: String, code: String) = runsOnServer(language) && (language != "python" || readPlace(language, code).kind != PlaceKind.Auto)

    /** Runs the note's cells from first to last, until one fails. */
    fun runAll(noteId: String): Job = synchronized(whole) {
        whole[noteId]?.takeIf { it.isActive } ?: scope.launch {
            try {
                val ids = library.data.value.cellsOf(noteId).filter { runs(it.language) && it.content.isNotBlank() }.map { it.id }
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
                val environment = environments.make(dir) { status -> now(cellId) { it.copy(status = status) } }
                place(cell.content, dir) { status -> now(cellId) { it.copy(status = status) } }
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

    // ---------------------------------------------------------------- in the cloud

    /** Why a cell didn't run in the cloud, where the reason isn't in its code. What it printed before is still there. */
    val refusals: StateFlow<Map<String, String>> get() = refused
    private val refused = MutableStateFlow<Map<String, String>>(emptyMap())
    fun read(cellId: String) = refused.update { it - cellId }

    /** A run that is going there, with the code it is a run of. */
    @Serializable private data class Away(val run: String, val note: String, val code: String, val began: Long)
    private val awayFile = File(own, "cloud.json")
    private val aways = MapSerializer(String.serializer(), Away.serializer())
    private fun away(): Map<String, Away> = runCatching { json.decodeFromString(aways, awayFile.readText()) }.getOrDefault(emptyMap())
    private fun away(change: (Map<String, Away>) -> Map<String, Away>) = synchronized(awayFile) { own.mkdirs(); awayFile.writeText(json.encodeToString(aways, change(away()))) }
    @Volatile private var closing = false

    /** The runs that went on while the app was closed. */
    fun resume() = if (away().isEmpty()) Unit else away().forEach { (cellId, a) ->
        if (cellId !in library.data.value.cells) away { it - cellId }
        else synchronized(jobs) {
            if (jobs[cellId]?.isActive != true) jobs[cellId] = scope.launch {
                try { watch(a.note, cellId, a, null) } catch (e: CancellationException) { throw e } catch (e: Exception) { refused.update { it + (cellId to said(e, "run_server")) } }
                finally { withContext(NonCancellable) { running.update { it - cellId } } }
            }
        }
    }

    /** The app closes: what runs here ends, what runs in the cloud goes on. */
    fun close() { closing = true; whole.values.forEach { it.cancel() }; jobs.values.forEach { it.cancel() } }

    private suspend fun carryAway(noteId: String, cellId: String, gpuOk: Boolean?) {
        now(cellId) { Going("Starting in the cloud", System.currentTimeMillis(), cloud = true) }
        try {
            library.inStep(noteId)
            val cell = library.data.value.cells[cellId] ?: return
            if (readPlace(cell.language, cell.content).kind == PlaceKind.Own) throw FriendlyException("Running on your own Hugging Face account isn’t in this app yet. Choose another machine under Run in cloud.")
            // Once asked for, it is known here before anything else can end this.
            val (run, a) = withContext(NonCancellable) {
                val r = cloud.start(cell.language, cell.content, gpuOk)
                r to Away(r.id, noteId, cell.content, System.currentTimeMillis()).also { a -> away { it + (cellId to a) } }
            }
            watch(noteId, cellId, a, run)
        } catch (e: CancellationException) {
            if (!closing) withContext(NonCancellable) { away()[cellId]?.let { end(noteId, cellId, it) } }
            throw e
        } catch (e: Exception) { refused.update { it + (cellId to said(e, "run_server")) } }
    }

    /** Stops it there, too. */
    private suspend fun end(noteId: String, cellId: String, a: Away) =
        came(noteId, cellId, a, runCatching { cloud.stop(a.run) }.getOrNull() ?: BackgroundRun(a.run, "stopped", Instant.ofEpochMilli(a.began).toString()))

    /** Follows a run in the cloud to its end. Stopping the cell stops it there. */
    private suspend fun watch(noteId: String, cellId: String, a: Away, first: BackgroundRun?) {
        now(cellId) { Going(if (first == null) "Checking the cloud" else "Starting in the cloud", a.began, cloud = true) }
        var run = first
        try {
            var failures = 0
            while (run == null || run.status == "running") {
                if (run != null || failures > 0) delay(maxOf(pollDelay(System.currentTimeMillis() - a.began), failures * 2_000L))
                try {
                    run = cloud.run(a.run) ?: throw Notice("This run is no longer in the cloud. Run the cell again.").also { away { it - cellId } }
                    failures = 0
                    val live = run.live
                    if (live != null) now(cellId) {
                        if (live.phase == "saving") it.copy(status = "Saving results", since = null)
                        else it.copy(status = "Running in the cloud" + live.line.trim().let { l -> if (l.isEmpty()) "" else " · ${if (l.length > 70) l.take(69) + "…" else l}" }, since = System.currentTimeMillis() - (live.elapsedSec * 1000).toLong())
                    }
                } catch (e: IOException) {
                    failures = minOf(failures + 1, 5)
                    now(cellId) { it.copy(status = "No connection. The run goes on in the cloud", since = null) }
                } catch (e: Refused) {
                    if (e.status < 500 && e.status != 429) throw e
                    failures = minOf(failures + 1, 5)
                }
            }
        } catch (e: CancellationException) {
            if (closing) throw e
            withContext(NonCancellable) { end(noteId, cellId, a) }
            throw e
        }
        withContext(NonCancellable) { came(noteId, cellId, a, run!!) }
    }

    /** What a run in the cloud ended with becomes the cell's last run, its files the note's. */
    private suspend fun came(noteId: String, cellId: String, a: Away, run: BackgroundRun) {
        val result = run.result
        // It never got to the code: that is not the cell's doing.
        if (run.status == "failed" || (run.status != "stopped" && result == null)) refused.update { it + (cellId to (run.error ?: "The cloud run ended without a result. Run it again.")) }
        else if (cellId in library.data.value.cells) {
            val out = library.run(noteId, cellId, UUID.randomUUID().toString())
            // A figure that can't be read doesn't take the text with it.
            result?.outputs?.let { o -> withContext(Dispatchers.IO) { try { unpack(o, out) } catch (e: Exception) { out.deleteRecursively(); refused.update { it + (cellId to said(e, "load_figures")) } } } }
            val (chunks, r) = backgroundResult(run)
            // How it was set up is ours to say, not the code's.
            keep(noteId, cellId, a.code, chunks.map { it.copy(text = it.text.lineSequence().filterNot { l -> l.startsWith("[Pervestiga] Startup") }.joinToString("\n")) }, if (result != null) r.copy(ms = result.ms) else r, out, "server")
        }
        away { it - cellId }
        if (result != null) runCatching { cloud.forget(a.run) }
    }

    private fun unpack(o: ServerOutputs, out: File) {
        val m = checkManifest(o.manifest)
        out.mkdirs()
        File(out, "manifest.json").writeText(json.encodeToString(Manifest.serializer(), m))
        for (name in m.items.flatMap { it.files.values }) o.files[name]?.let { File(out, name).writeBytes(Base64.getDecoder().decode(it)) }
    }

    // ---------------------------------------------------------------- here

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
    private suspend fun keep(noteId: String, cellId: String, code: String, chunks: List<Chunk>, result: RunResult, out: File, where: String = "computer") {
        val manifest = withContext(Dispatchers.IO) { runCatching { checkManifest(json.decodeFromString(Manifest.serializer(), File(out, "manifest.json").readText())) }.getOrNull() }
        // Another cell's results, put there while this one ran, are not this one's.
        val items = manifest?.items.orEmpty().filterNot { i -> where == "computer" && i.source == "file" && i.name?.let { library.ours(noteId, it) } == true }
        val outputs = if (items.isEmpty()) null else SavedOutputs(items = items, notes = manifest?.notes.orEmpty(), dir = "$cellId/${out.name}")
        val last = toLastRun(chunks, result, where, code, outputs = outputs, logged = manifest?.logged?.let(::cleanLogged))
        ended(noteId, cellId, last.ranAt)
        library.change(Op.PatchCell(cellId, JsonObject(mapOf("last_run" to json.encodeToJsonElement(LastRun.serializer(), last)))))
        kept(noteId, cellId, code, last)
        library.keepResults(noteId, cellId, last.ranAt, resultFiles(items, here = true).map { (name, file) -> NoteBook.Result(name, File(out, file)) })
    }
}
