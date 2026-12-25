package app.pervestiga.desktop

import app.pervestiga.core.AutoRun
import app.pervestiga.core.RanOn
import app.pervestiga.core.cellsOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Runs cells again when what they run on has changed, whoever changed it: the user here, or a program in the note's
 * folder. core's AutoRun.kt says which. Only the open note's; another catches up when it is opened.
 */
class AutoRuns(private val library: Library, private val cells: Cells, private val own: File, private val scope: CoroutineScope, private val assistant: (String) -> Boolean, private val freely: (String) -> Boolean) {
    private val json = Json { ignoreUnknownKeys = true }
    private val all = ConcurrentHashMap<String, AutoRun>()
    private fun file(noteId: String) = File(own, "auto/$noteId.json")

    /** Does something with what is known of the note, and keeps what came of it. */
    private fun <T> with(noteId: String, then: (AutoRun) -> T): T? {
        if (noteId !in library.data.value.notes) return null
        val a = all.getOrPut(noteId) { AutoRun(library.folder(noteId), runCatching { json.decodeFromString(RanOn.serializer(), file(noteId).readText()) }.getOrNull()) }
        return synchronized(a) {
            val was = a.kept
            a.dir = library.folder(noteId) // it may have been moved
            then(a).also { if (a.kept != was) runCatching { file(noteId).run { parentFile.mkdirs(); writeText(json.encodeToString(RanOn.serializer(), a.kept!!)) } } }
        }
    }

    init {
        cells.asked = { id, cell -> with(id) { it.asked(library.data.value.cellsOf(id), cell) } }
        cells.ended = { id, cell, at -> with(id) { it.ended(library.data.value.cellsOf(id), cell, at) } }
        // Written on another device: it runs there, not here at every letter.
        library.elsewhere = { id -> scope.launch(Dispatchers.IO) { library.inStep(id); hold(id) } }
    }

    private fun hold(noteId: String) = with(noteId) { it.hold(library.data.value.cellsOf(noteId)) }

    /** For as long as the note is open. [on]: the user wants it; [editing]: the cells being written in. */
    suspend fun follow(noteId: String, on: () -> Boolean, editing: () -> Set<String>) {
        var runs: Job? = null
        var helped = false
        while (true) {
            delay(LOOK)
            // The Assistant runs what it writes itself, once the user has said yes. Without that nothing of its runs for it.
            val works = assistant(noteId)
            if ((works || helped) && !freely(noteId)) withContext(Dispatchers.IO) { hold(noteId) }
            helped = works
            if (works || !on()) continue
            val written = editing()
            val step = withContext(Dispatchers.IO) {
                val here = library.data.value.cellsOf(noteId)
                val going = here.mapNotNullTo(HashSet()) { c -> c.id.takeIf { it in cells.going.value } }
                if (going.isEmpty() && runs?.isActive == true) return@withContext null // between one and the next
                with(noteId) { a -> a.look(library.data.value.cellsOf(noteId), going, written, library.written(noteId)) { it.language == "python" && !cells.inCloud(it.language, it.content) } }
            } ?: continue
            step.stop.forEach(cells::stop)
            // The run is the note's, not the screen's: it goes on when another note is opened.
            if (step.run.isNotEmpty()) runs = scope.launch { for (id in step.run) if (id in library.data.value.cells) cells.run(noteId, id, auto = true).join() }
        }
    }

    private companion object { const val LOOK = 1_000L }
}
