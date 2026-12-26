package app.pervestiga.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pervestiga.core.Cell
import app.pervestiga.core.LocalData
import app.pervestiga.core.Op
import app.pervestiga.core.cellsOf
import app.pervestiga.core.detectLanguage
import app.pervestiga.core.endPosition
import app.pervestiga.core.isLanguageId
import app.pervestiga.core.languageChosen
import app.pervestiga.ui.CodeState
import app.pervestiga.ui.MarkdownBlockState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.time.Instant
import java.util.UUID

/**
 * One text that is written here and can also change elsewhere (a program that changes the note's files). [known] is
 * what both last had. What is typed is never written over: a change from elsewhere is taken in only where nothing was.
 */
private class Shared(private var known: String, private val text: () -> String, private val show: (String) -> Unit, private val save: (String) -> Unit) {
    fun write() { val now = text(); if (now != known) { known = now; save(now) } }
    fun take(there: String) { if (there != known && text() == known) { known = there; show(there) } }
}

/** A cell as it is being written. */
class CellText internal constructor(cell: Cell, library: Library) {
    val id = cell.id
    val code = CodeState(cell.content)
    val before = MarkdownBlockState(cell.noteBefore)
    val after = MarkdownBlockState(cell.noteAfter)
    private val first = if (isLanguageId(cell.language)) cell.language else "text"
    var language by mutableStateOf(first); private set
    /** The user's choice, or that of a cell that already had code: from then on it isn't guessed. */
    private var chosen = languageChosen(first, cell.content)

    /** It was changed since the note was opened: from then on it is checked as it is written. */
    var touched by mutableStateOf(false); private set
    /** The user is in the middle of the code: it isn't to run by itself. */
    var writing by mutableStateOf(false)

    fun choose(id: String) { language = id; chosen = true }
    /** Told of each change to the code. */
    fun edited() { writing = true; touched = true; if (!chosen) language = detectLanguage(code.text) ?: first }

    private val patch = { field: String -> { v: String -> library.change(Op.PatchCell(id, JsonObject(mapOf(field to JsonPrimitive(v))))) } }
    // The language first, for the file that the code is then written to.
    private val texts = listOf(
        Shared(cell.language, { language }, { if (isLanguageId(it)) choose(it) }, patch("language")),
        Shared(cell.content, { code.text }, { code.replaceAll(it); writing = false }, patch("content")),
        Shared(cell.noteBefore, { before.text }, { before.replace(it, it.length) }, patch("note_before")),
        Shared(cell.noteAfter, { after.text }, { after.replace(it, it.length) }, patch("note_after")),
    )
    internal fun write() = texts.forEach { it.write() }
    internal fun take(c: Cell) = listOf(c.language, c.content, c.noteBefore, c.noteAfter).forEachIndexed { i, v -> texts[i].take(v) }
}

/** The open note as it is being written, apart from what draws it. Used on the window's own thread. */
class Page(val id: String, private val library: Library) {
    private val note = library.data.value.notes.getValue(id)
    var title by mutableStateOf(note.title)
    val body = MarkdownBlockState(note.notes)
    private val texts = listOf(
        Shared(note.title, { title }, { title = it }, { library.rename(id, it) }),
        Shared(note.notes, { body.text }, { body.replace(it, it.length) }, { library.change(Op.PatchNote(id, JsonObject(mapOf("notes" to JsonPrimitive(it))))) }),
    )
    private val cells = HashMap<String, CellText>()
    fun cell(c: Cell): CellText = cells.getOrPut(c.id) { CellText(c, library) }

    /** The cells the user is in the middle of. */
    val writing: Set<String> get() = cells.values.filter { it.writing }.mapTo(HashSet()) { it.id }

    /** Whether everything written is in the note's folder. */
    var saved by mutableStateOf(true); private set
    private val wanted = Channel<Unit>(Channel.CONFLATED)

    /** Told after each change here. The app has it at once, the folder a moment later. */
    fun write() {
        val was = library.data.value
        texts.forEach { it.write() }
        cells.values.forEach { it.write() }
        if (library.data.value !== was) wake()
    }

    private var edits = 0
    private fun wake() { edits++; saved = false; wanted.trySend(Unit) }

    private fun take(d: LocalData) {
        val n = d.notes[id] ?: return
        texts[0].take(n.title)
        texts[1].take(n.notes)
        val here = d.cellsOf(id)
        here.forEach { cells[it.id]?.take(it) }
        if (cells.size > here.size) cells.keys.retainAll(here.mapTo(HashSet()) { it.id })
    }

    /** Keeps the note and its folder in step for as long as the note is open. */
    suspend fun follow() = coroutineScope {
        launch { library.data.collect(::take) }
        while (true) {
            write()
            while (wanted.tryReceive().isSuccess) Unit
            val at = edits
            val again = library.inStep(id)
            if (edits == at) saved = !again
            // Something was written: a short rest first, so that a file isn't written for every letter.
            if (withTimeoutOrNull(if (again) 400 else 1_500) { wanted.receive() } != null) delay(500)
        }
    }

    /** Everything written goes to the app and to the folder now. */
    suspend fun flush() { write(); library.inStep(id); saved = true }

    /** A new cell: after the one at [after] (-1: first), or last. Its id. */
    fun add(after: Int? = null, code: String = ""): String {
        write()
        val all = library.data.value.cellsOf(id)
        val now = Instant.now().toString()
        val new = Cell(UUID.randomUUID().toString(), Library.ME, id, language = "python", content = code, position = endPosition(all), createdAt = now, updatedAt = now)
        library.change(Op.CreateCells(listOf(new)))
        if (after != null) library.arrange(all.map { it.id }.toMutableList().apply { add(after + 1, new.id) })
        wake()
        return new.id
    }

    /** Moves a cell [by] places. */
    fun move(cellId: String, by: Int) {
        write()
        val all = library.data.value.cellsOf(id).map { it.id }
        val from = all.indexOf(cellId)
        if (from < 0 || from + by !in all.indices) return
        library.arrange(all.toMutableList().apply { add(from + by, removeAt(from)) })
        wake()
    }

    fun remove(cellId: String) { write(); library.change(Op.DeleteCell(cellId)); wake() }

    /** Puts [code] in a cell, as if it had been written there. */
    fun put(cellId: String, code: String) {
        val c = cell(library.data.value.cells[cellId] ?: return)
        if (code == c.code.text) return
        c.code.replaceAll(code); c.edited()
        write()
    }

    fun clear(cellId: String) { library.change(Op.PatchCell(cellId, JsonObject(mapOf("last_run" to JsonNull)))); wake() }

    fun outcome(value: String?) { library.change(Op.PatchNote(id, JsonObject(mapOf("outcome" to JsonPrimitive(value))))); wake() }
}
