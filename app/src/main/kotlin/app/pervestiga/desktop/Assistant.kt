package app.pervestiga.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pervestiga.core.AgentCheckpoint
import app.pervestiga.core.AgentFailure
import app.pervestiga.core.AgentReply
import app.pervestiga.core.AgentRequest
import app.pervestiga.core.AgentState
import app.pervestiga.core.AgentUndo
import app.pervestiga.core.AssistantHistory
import app.pervestiga.core.AssistantLimits
import app.pervestiga.core.AssistantReply
import app.pervestiga.core.HistoryTurn
import app.pervestiga.core.KeptRun
import app.pervestiga.core.RESUME_HOURS
import app.pervestiga.core.SavedHistory
import app.pervestiga.core.SavedTurn
import app.pervestiga.core.Steer
import app.pervestiga.core.assistantHistory
import app.pervestiga.core.keptChanges
import app.pervestiga.core.keptReply
import app.pervestiga.core.kept
import app.pervestiga.core.pastTurn
import app.pervestiga.core.runAgent
import app.pervestiga.core.shown
import app.pervestiga.core.undoAgent
import app.pervestiga.core.undoFromKept
import app.pervestiga.core.wholeRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

private val keptJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
private fun <T> File.kept(of: KSerializer<T>): T? = runCatching { if (isFile) keptJson.decodeFromString(of, readText()) else null }.getOrNull()
/** Whole or not at all. */
private fun <T> File.keep(of: KSerializer<T>, value: T) = runCatching {
    parentFile.mkdirs()
    val part = File("$path.part")
    part.writeText(keptJson.encodeToString(of, value))
    java.nio.file.Files.move(part.toPath(), toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
}

/** The models that can answer, as the user reads them. */
enum class AnswerModel(val id: String, val label: String, val what: String) {
    Sonnet("sonnet", "Sonnet", "Best answers. The default."),
    Haiku("haiku", "Haiku", "Faster, and uses far fewer credits."),
}

/** How the user has set the Assistant up on this computer. [freely]: the notes in which it runs without asking. */
@Serializable
data class AssistantChoices(val model: String = AnswerModel.Sonnet.id, val freely: Set<String> = emptySet()) {
    val answers get() = AnswerModel.entries.firstOrNull { it.id == model } ?: AnswerModel.Sonnet
}

/** The Assistants of the notes, one for each. They go on when another note is open. */
class Assistants(private val bench: Workbench) {
    private val file = File(bench.computer.own, "assistant.json")
    val choices: StateFlow<AssistantChoices> get() = chosen
    private val chosen = MutableStateFlow(file.kept(AssistantChoices.serializer()) ?: AssistantChoices())
    fun choose(change: (AssistantChoices) -> AssistantChoices) { chosen.update(change); file.keep(AssistantChoices.serializer(), chosen.value) }

    /** What is written in the window and not yet the note's: put there by whoever shows the note. */
    @Volatile var typed: suspend (noteId: String) -> Unit = {}
    /** A step is asked of the server. */
    var ask: suspend (AgentRequest) -> AgentReply = { bench.cloud.step(it, chosen.value.answers.id) }

    private val all = ConcurrentHashMap<String, Assistant>()
    fun of(noteId: String): Assistant = all.computeIfAbsent(noteId) { Assistant(bench, this, it) }
    /** It works in this note, or has left something running there. */
    fun busy(noteId: String) = all[noteId]?.let { it.working || it.note.machine.running.value.isNotEmpty() } == true
    /** It is answering in this note. */
    fun works(noteId: String) = all[noteId]?.working == true
    /** The note is gone. */
    fun gone(noteId: String) { all.remove(noteId)?.leave(); choose { it.copy(freely = it.freely - noteId) } }
    /** Signed out, or the app closes: requests under way are kept, to go on from the step they had reached. */
    fun leave() = all.values.forEach { it.leave() }
}

/** What the user is asked before something runs; the Assistant waits for the answer. */
class Asking(val wish: Wish) { internal val answer = CompletableDeferred<Boolean>() }

/** One request, and what came of it. */
class AgentItem(val key: Long, val request: String) {
    var state by mutableStateOf<AgentState>(AgentState.Working(emptyList(), "Reading the note…"))
    /** What the user wrote while it worked, as far as it has read. */
    val said = mutableStateListOf<String>()
    val asked get() = wholeRequest(request, said.toList())
    val startedAt = System.currentTimeMillis()
    var endedAt by mutableStateOf<Long?>(null)
    val undo = AgentUndo()
    /** null, "working", "done" or "failed". */
    var undone by mutableStateOf<String?>(null)
    /** How it is kept once it has ended. */
    var saved by mutableStateOf<SavedTurn?>(null)
}

/** The Assistant in one note: the conversation, which stays on this computer, and the request it works on. */
class Assistant(private val bench: Workbench, private val home: Assistants, val noteId: String) {
    private val dir get() = bench.library.kept(noteId)
    private val talk = File(dir, "assistant.json")
    private val left = File(dir, "assistant-run.json")
    private suspend fun typed() = home.typed(noteId)
    val note = NoteAgent(bench, noteId, LocalMachine(bench.computer, bench.library, bench.environments, bench.shells, noteId, File(dir, "machine"), bench.scope, ::typed), ::typed, ::may)

    /** The conversation as kept, without this session's own requests ([items]). */
    val turns = mutableStateListOf<SavedTurn>().apply { talk.kept(SavedHistory.serializer())?.let { addAll(it.turns) } }
    val items = mutableStateListOf<AgentItem>()
    val empty get() = turns.isEmpty() && items.isEmpty()
    /** Undo of a kept request, by its id: "working" or "failed". */
    var undoing by mutableStateOf<Map<String, String>>(emptyMap()); private set

    val working get() = items.any { it.state is AgentState.Working }
    /** Written while it works, not read yet, oldest first. */
    val waiting = mutableStateListOf<String>()
    /** The call it is making can be cut short, so that what is waiting is read at once. */
    var cuttable by mutableStateOf(false); private set
    private var cut: (() -> Unit)? = null
    /** What it ended without reading, for the box. */
    var unread by mutableStateOf("")
    /** What it waits for the user to say yes or no to. */
    var asking by mutableStateOf<Asking?>(null); private set

    private val keys = AtomicLong()
    private var job: Job? = null
    /** Stop was pressed: the request ends here. Otherwise one that is cancelled is kept to go on. */
    @Volatile private var stopping = false
    private var kept: KeptRun? = null

    private val steer = object : Steer {
        override fun waiting() = this@Assistant.waiting.isNotEmpty()
        override fun take(): List<String> = synchronized(this@Assistant.waiting) { this@Assistant.waiting.toList().also { this@Assistant.waiting.clear(); items.lastOrNull()?.said?.addAll(it) } }
        override fun call(cut: (() -> Unit)?) { this@Assistant.cut = cut; cuttable = cut != null }
    }

    // ---------------------------------------------------------------- yes or no

    private suspend fun may(wish: Wish): Boolean {
        val outside = wish.kind == Wish.Kind.Reading || wish.kind == Wish.Kind.Writing
        if (!outside && noteId in home.choices.value.freely) return true
        val a = Asking(wish)
        asking = a
        return try { a.answer.await() } finally { asking = null }
    }
    /** [always]: from now on nothing is asked before something runs in this note. */
    fun answer(yes: Boolean, always: Boolean = false) {
        if (yes && always) home.choose { it.copy(freely = it.freely + noteId) }
        asking?.answer?.complete(yes)
    }

    // ---------------------------------------------------------------- requests

    /** Sends a message: a new request or, while one is under way, words for it to read. */
    fun start(text: String) {
        val request = text.trim().take(AssistantLimits.MAX_REQUEST_CHARS)
        if (request.isEmpty()) return
        synchronized(waiting) { if (working) { waiting += request; keepAgain() } else begin(request) }
    }
    private fun begin(request: String) {
        val past = assistantHistory("", past())
        val item = AgentItem(keys.incrementAndGet(), request)
        items += item
        drive(item, past, ownCells())
    }
    private fun past(): List<HistoryTurn> = turns.map { pastTurn(it.task, it.request, it.answer) } + items.mapNotNull { i -> i.saved?.let { pastTurn("ask", i.asked, it.answer, i.undone == "done") } }
    /** The cells it wrote, and hasn't undone. */
    private fun ownCells(): Set<String> = (turns.filter { it.answer.undone != true }.flatMap { it.answer.changes?.added.orEmpty() } + items.filter { it.undone != "done" }.flatMap { it.undo.added }).toSet()

    fun takeBack(at: Int) = synchronized(waiting) { if (at in waiting.indices) { waiting.removeAt(at); keepAgain() } }
    /** What is waiting is read now: the call being made is cut short, a cell's run included. */
    fun readNow() { asking?.answer?.complete(false); cut?.invoke() }
    private fun keepAgain() { kept?.let { k -> k.copy(waiting = waiting.toList()).let { kept = it; left.keep(KeptRun.serializer(), it) } } }

    /** A request that was under way when the app was closed goes on from its last step. */
    fun resume() = synchronized(waiting) {
        if (working) return@synchronized
        val run = left.kept(KeptRun.serializer()) ?: return@synchronized
        if (System.currentTimeMillis() - run.savedAt > RESUME_HOURS * 3_600_000L) { left.delete(); return@synchronized }
        val at = run.checkpoint.shown()
        val item = AgentItem(keys.incrementAndGet(), run.request)
        item.said += at.said
        waiting.clear(); waiting += run.waiting
        undoFromKept(run.undo).let { u -> item.undo.added += u.added; item.undo.changed += u.changed; item.undo.note += u.note; item.undo.cellNotes += u.cellNotes; item.undo.machines += u.machines }
        item.state = AgentState.Working(at.shown, "Resuming…", at.sent.size + 1, at.plan)
        items += item
        drive(item, run.history, run.mine.toSet(), at)
    }

    private fun drive(item: AgentItem, history: AssistantHistory, mine: Set<String>, resume: AgentCheckpoint? = null) {
        stopping = false
        job = bench.scope.launch {
            var last: AgentState = item.state
            val end = try {
                runAgent(item.request, note, home.ask, { last = it; if (it is AgentState.Working) item.state = it }, item.undo, history, mine, resume = resume, onCheckpoint = { c ->
                    synchronized(waiting) { kept = KeptRun(item.request, false, "python", keptChanges(item.undo), history, mine.toList(), c.kept(), System.currentTimeMillis()); keepAgain() }
                }, steer = steer)
            } catch (e: CancellationException) {
                if (!stopping) { synchronized(waiting) { items.remove(item); waiting.clear() }; throw e }
                // What it did is kept all the same, so its Undo isn't lost.
                ended(item, last as? AgentState.Stopped ?: AgentState.Stopped(last.steps, last.plan))
                throw e
            } catch (e: AgentFailure) { AgentState.Failed(e.steps, said(e.cause, "agent"), e.plan) } catch (e: Exception) { AgentState.Failed(last.steps, said(e, "agent"), last.plan) }
            ended(item, end)
        }
    }

    /** It ended. What it didn't read is the next request when it finished, and goes back to the box when it didn't. */
    private fun ended(item: AgentItem, end: AgentState) = synchronized(waiting) {
        kept = null
        left.delete()
        item.endedAt = System.currentTimeMillis()
        if (end is AgentState.Done || !item.undo.isEmpty) {
            val reply = keptReply(end, item.undo, (item.endedAt!! - item.startedAt) / 1000, "python")
            item.saved = SavedTurn(UUID.randomUUID().toString(), "ask", item.asked, reply, Instant.now().toString())
            keepTalk()
        }
        cut = null
        cuttable = false
        val more = waiting.joinToString("\n\n").take(AssistantLimits.MAX_REQUEST_CHARS)
        waiting.clear()
        item.state = end
        // A title it was given meanwhile becomes the folder's name.
        bench.scope.launch { bench.settle(noteId) }
        if (more.isNotEmpty()) { if (end is AgentState.Done) begin(more) else unread = listOf(more, unread).filter { it.isNotEmpty() }.joinToString("\n\n") }
    }

    private fun keepTalk() = talk.keep(SavedHistory.serializer(), SavedHistory(turns = (turns + items.mapNotNull { it.saved }).takeLast(KEPT)))

    fun stop() { stopping = true; job?.cancel() }
    /** It stops here, and is kept as it is; so do the commands it left running. */
    fun leave() { job?.cancel(); note.machine.close() }

    // ---------------------------------------------------------------- afterwards

    fun undo(item: AgentItem) {
        item.undone = "working"
        bench.scope.launch {
            item.undone = if (runCatching { undoAgent(note, item.undo) }.isSuccess) "done" else "failed"
            if (item.undone == "done") synchronized(waiting) { item.saved = item.saved?.let { it.copy(answer = it.answer.copy(undone = true)) }; keepTalk() }
        }
    }
    /** Undo of a request from before: from what was kept with it. */
    fun undo(turn: SavedTurn) {
        val changes = turn.answer.changes ?: return
        undoing = undoing + (turn.id to "working")
        bench.scope.launch {
            val done = runCatching { undoAgent(note, undoFromKept(changes)) }.isSuccess
            synchronized(waiting) {
                undoing = if (done) undoing - turn.id else undoing + (turn.id to "failed")
                val at = turns.indexOfFirst { it.id == turn.id }
                if (done && at >= 0) { turns[at] = turn.copy(answer = turn.answer.copy(undone = true)); keepTalk() }
            }
        }
    }
    fun forget(item: AgentItem) = synchronized(waiting) { items.remove(item); keepTalk() }
    fun forget(turn: SavedTurn) = synchronized(waiting) { turns.removeAll { it.id == turn.id }; keepTalk() }
    fun clear() = synchronized(waiting) { if (!working) { turns.clear(); items.clear(); talk.delete() } }

    private companion object { const val KEPT = 100 }
}
