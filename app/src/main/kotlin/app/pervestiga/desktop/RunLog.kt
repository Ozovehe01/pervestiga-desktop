package app.pervestiga.desktop

import app.pervestiga.core.AttemptFacts
import app.pervestiga.core.AttemptRun
import app.pervestiga.core.ExperimentRun
import app.pervestiga.core.LastRun
import app.pervestiga.core.RanCode
import app.pervestiga.core.RanCodes
import app.pervestiga.core.cellsOf
import app.pervestiga.core.codeHash
import app.pervestiga.core.outcomeWord
import app.pervestiga.core.putInPlace
import app.pervestiga.core.runRow
import app.pervestiga.core.sameRun
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * What the runs of each note's cells were: the numbers they logged, and the exact code of every one. It is kept beside the
 * note on this computer; of a note that syncs the account has it too, so the runs of every device are seen on each.
 */
class RunLog(private val library: Library, private val account: Account, private val sync: Sync, private val scope: CoroutineScope) : RanCodes {
    /** [sent]: the account has it. */
    @Serializable private data class Row(val run: ExperimentRun, val sent: Boolean = false)
    @Serializable private data class Code(val ran: RanCode, val code: String)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val shown = ConcurrentHashMap<String, MutableStateFlow<List<ExperimentRun>>>()
    private val one = Mutex()
    /** Codes that ran in a note that syncs, until the account has them. */
    private val owed = ConcurrentHashMap<String, List<Pair<String, String>>>()

    /** The note's runs that logged something, newest first. */
    fun runs(noteId: String): StateFlow<List<ExperimentRun>> = shown.getOrPut(noteId) { MutableStateFlow(rows(noteId).map { it.run }) }

    private fun history(noteId: String) = File(library.kept(noteId), "history.json")
    private fun codes(noteId: String, cellId: String) = File(library.kept(noteId), "code/$cellId.json")
    private fun <T> read(f: File, of: KSerializer<T>): List<T> = runCatching { json.decodeFromString(ListSerializer(of), f.readText()) }.getOrDefault(emptyList())
    private fun <T> write(f: File, of: KSerializer<T>, all: List<T>) {
        f.parentFile.mkdirs()
        putInPlace(File.createTempFile("saving", null, f.parentFile).apply { writeText(json.encodeToString(ListSerializer(of), all)) }, f)
    }
    private fun rows(noteId: String) = read(history(noteId), Row.serializer())
    private fun rows(noteId: String, all: List<Row>) {
        val sorted = all.sortedByDescending { runCatching { java.time.OffsetDateTime.parse(it.run.ranAt).toInstant() }.getOrDefault(Instant.EPOCH) }.take(MOST_RUNS)
        write(history(noteId), Row.serializer(), sorted)
        shown.getOrPut(noteId) { MutableStateFlow(emptyList()) }.value = sorted.map { it.run }
    }

    /** What was made while the account couldn't be told goes once the note is in step with it. */
    fun begin() { scope.launch { sync.notes.collect { all -> for (id in owed.keys + waiting) if (all[id] == Sync.State.Synced) launch { refresh(id) } } } }
    private val waiting: MutableSet<String> = ConcurrentHashMap.newKeySet()

    /** Keeps a run that has ended. A run is no less one because this can't be written. */
    suspend fun keep(noteId: String, cellId: String, code: String, run: LastRun) {
        try {
            one.withLock {
                withContext(Dispatchers.IO) {
                    val f = codes(noteId, cellId)
                    val had = read(f, Code.serializer())
                    val hash = codeHash(code)
                    if (code.isNotBlank()) write(f, Code.serializer(), (listOf(Code(RanCode(hash, run.ranAt, (had.firstOrNull { it.ran.hash == hash }?.ran?.runs ?: 0) + 1), code)) + had.filter { it.ran.hash != hash }).take(MOST_CODES))
                    // The word the account has for a device of the user's own.
                    run.logged?.let { rows(noteId, rows(noteId) + Row(ExperimentRun(UUID.randomUUID().toString(), cellId, run.ranAt, outcomeWord(run.outcome), run.ms, if (run.where == "server") "server" else "phone", run.codeHash ?: hash, it))) }
                }
            }
            if (noteId in sync.notes.value) { if (code.isNotBlank()) owed.merge(noteId, listOf(cellId to code)) { a, b -> a + b }; if (run.logged != null) waiting += noteId }
        } catch (e: java.io.IOException) { System.err.println("run not kept: $e") }
    }

    private fun there(noteId: String) = account.who.value != null && sync.notes.value[noteId] == Sync.State.Synced

    /** Has the note's runs as every device knows them. Without the account they stay as they are here. */
    suspend fun refresh(noteId: String) = one.withLock {
        withContext(Dispatchers.IO) {
            val mine = rows(noteId)
            // It isn't kept there any more: should it be again, these go with it.
            if (noteId !in sync.notes.value) { if (mine.any { it.sent }) rows(noteId, mine.map { it.copy(sent = false) }); owed -= noteId; waiting -= noteId; return@withContext }
            if (!there(noteId)) return@withContext
            var codes = owed.remove(noteId).orEmpty()
            try {
                val cells = library.data.value.cellsOf(noteId).mapTo(HashSet()) { it.id }
                for ((cell, code) in codes) {
                    if (cell in cells) account.rows("POST", "/rest/v1/rpc/keep_run_code", buildJsonObject { put("cell", cell); put("hash", codeHash(code)); put("ran", code) })
                    codes = codes.drop(1)
                }
                val theirs = runsIn(account.rows("GET", "/rest/v1/experiment_runs?select=$FIELDS&note_id=eq.$noteId&order=ran_at.desc&limit=$MOST_RUNS"))
                val (known, new) = mine.filter { !it.sent }.partition { r -> theirs.any { sameRun(it, r.run) } }
                // A run of a cell that has gone has no place there.
                val (go, stay) = new.partition { it.run.cellId in cells }
                val sent = if (go.isEmpty()) emptyList() else runsIn(account.rows("POST", "/rest/v1/experiment_runs?select=$FIELDS", JsonArray(go.map { runRow(noteId, it.run) }), mapOf("prefer" to "return=representation")))
                waiting -= noteId
                val all = (theirs + sent).map { Row(it, true) } + stay
                if (all.toSet() != mine.toSet() || known.isNotEmpty()) rows(noteId, all)
            } catch (e: CancellationException) { throw e } catch (e: Exception) { System.err.println("runs of $noteId: $e"); if (codes.isNotEmpty()) owed.merge(noteId, codes) { a, b -> b + a }; if (mine.any { !it.sent }) waiting += noteId }
        }
    }
    private fun runsIn(text: String) = json.decodeFromString(ListSerializer(ExperimentRun.serializer()), text)

    /** Removes a run from the table: from the account first, or it would come back. */
    suspend fun remove(noteId: String, id: String) = one.withLock {
        withContext(Dispatchers.IO) {
            val all = rows(noteId)
            if (all.firstOrNull { it.run.id == id }?.sent == true && noteId in sync.notes.value) account.rows("DELETE", "/rest/v1/experiment_runs?id=eq.$id")
            rows(noteId, all.filter { it.run.id != id })
        }
    }

    // ---------------------------------------------------------------- the code that ran

    override suspend fun list(cellId: String): List<RanCode> {
        val noteId = library.data.value.cells[cellId]?.noteId ?: return emptyList()
        val mine = withContext(Dispatchers.IO) { read(codes(noteId, cellId), Code.serializer()) }.map { it.ran }
        if (!there(noteId)) return mine
        val theirs = try { json.decodeFromString(ListSerializer(RanCode.serializer()), account.rows("GET", "/rest/v1/run_code?select=code_hash,last_ran_at,runs&cell_id=eq.$cellId&order=last_ran_at.desc&limit=200")) }
            catch (e: CancellationException) { throw e } catch (e: Exception) { if (mine.isEmpty()) throw e else return mine }
        return (theirs + mine.filter { m -> theirs.none { it.hash == m.hash } }).sortedByDescending { runCatching { java.time.OffsetDateTime.parse(it.lastRanAt).toInstant() }.getOrDefault(Instant.EPOCH) }
    }

    @Serializable private data class Whole(val code: String)
    override suspend fun read(cellId: String, hash: String): String? {
        val noteId = library.data.value.cells[cellId]?.noteId ?: return null
        withContext(Dispatchers.IO) { read(codes(noteId, cellId), Code.serializer()) }.firstOrNull { it.ran.hash == hash }?.let { return it.code }
        if (!there(noteId)) return null
        return json.decodeFromString(ListSerializer(Whole.serializer()), account.rows("GET", "/rest/v1/run_code?select=code&cell_id=eq.$cellId&code_hash=eq.$hash")).firstOrNull()?.code
    }

    /** What the attempts of an experiment are told apart by. */
    suspend fun facts(notes: List<String>): AttemptFacts = withContext(Dispatchers.IO) {
        val d = library.data.value
        AttemptFacts(
            notes.mapNotNull { id -> d.notes[id]?.let { id to it.notes } }.toMap(), notes.associateWith { id -> d.cellsOf(id).map { it.content } }.filterValues { it.isNotEmpty() },
            notes.flatMap { id -> rows(id).map { AttemptRun(id, it.run.ranAt, it.run.outcome, it.run.logged) } },
        )
    }

    private companion object { const val MOST_RUNS = 500; const val MOST_CODES = 50; const val FIELDS = "id,cell_id,ran_at,outcome,ms,where,code_hash,logged" }
}
