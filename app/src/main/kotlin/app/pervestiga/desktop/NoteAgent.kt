package app.pervestiga.desktop

import app.pervestiga.core.AgentCall
import app.pervestiga.core.AgentData
import app.pervestiga.core.AgentModels
import app.pervestiga.core.AgentNote
import app.pervestiga.core.Cell
import app.pervestiga.core.CellNoteSide
import app.pervestiga.core.ComputerAccess
import app.pervestiga.core.DatasetFind
import app.pervestiga.core.FoundModel
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.LabEntry
import app.pervestiga.core.Machines
import app.pervestiga.core.Op
import app.pervestiga.core.OtherNote
import app.pervestiga.core.OtherNoteRow
import app.pervestiga.core.OtherNotes
import app.pervestiga.core.PaperFind
import app.pervestiga.core.SavedNote
import app.pervestiga.core.SearchFrom
import app.pervestiga.core.cellsOf
import app.pervestiga.core.endPosition
import app.pervestiga.core.liveNotes
import app.pervestiga.core.rankOtherNotes
import app.pervestiga.core.runsOnServer
import app.pervestiga.core.search
import app.pervestiga.core.searchTerms
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.time.Instant
import java.util.UUID

/** The file in a note's folder that says what the Assistant is to know of it: the one other agents read too. */
const val MEMORY_FILE = "AGENTS.md"
private const val MEMORY_MOST = 12_000

/** What the Assistant wants to do on this computer, as the user is asked about it. */
data class Wish(val kind: Kind, val what: String, val about: String = "", val language: String = "", val cell: Int = 0) {
    enum class Kind { Command, Typing, Cell, Reading, Writing }
}

/**
 * A note's folder as the Assistant works in it: the same one the user's cells, terminal and page use. [typed]: what is
 * written in the window is the note's first. [may]: the user is asked, and says whether.
 */
class NoteAgent(private val bench: Workbench, val noteId: String, val machine: LocalMachine, private val typed: suspend () -> Unit, private val may: suspend (Wish) -> Boolean) : AgentNote {
    private val library get() = bench.library
    private val data0 get() = library.data.value
    private val folder: File get() = if (noteId in data0.notes) library.folder(noteId) else throw FriendlyException("The note’s folder is gone.")

    private suspend fun change(op: Op) { typed(); folder; library.change(op); library.inStep(noteId) }
    private fun patch(cell: String, field: String, text: String) = Op.PatchCell(cell, JsonObject(mapOf(field to JsonPrimitive(text))))

    override suspend fun read(): Triple<String, String, List<Cell>> {
        typed()
        folder
        library.inStep(noteId)
        val d = data0
        val note = d.notes[noteId] ?: throw FriendlyException("The note is gone.")
        return Triple(note.title, note.notes, d.cellsOf(noteId))
    }
    override suspend fun outcome(): String? = data0.notes[noteId]?.outcome
    override suspend fun add(language: String, code: String): String {
        typed()
        val now = Instant.now().toString()
        val new = Cell(UUID.randomUUID().toString(), Library.ME, noteId, language = language, content = code, position = endPosition(data0.cellsOf(noteId)), createdAt = now, updatedAt = now)
        change(Op.CreateCells(listOf(new)))
        return new.id
    }
    override suspend fun setCode(id: String, code: String) = change(patch(id, "content", code))
    override suspend fun remove(id: String) { bench.cells.stop(id); change(Op.DeleteCell(id)) }
    override suspend fun setBody(text: String) = change(Op.PatchNote(noteId, JsonObject(mapOf("notes" to JsonPrimitive(text)))))
    override val writesCellNotes get() = true
    override suspend fun setCellNote(id: String, side: CellNoteSide, text: String) = change(patch(id, if (side == CellNoteSide.Before) "note_before" else "note_after", text))

    override fun runsWhere(language: String, code: String, asked: String?, again: Boolean): String? =
        if (!again && runsOnServer(language) && (asked == "server" || bench.cells.inCloud(language, code))) "server" else null
    override suspend fun run(id: String, where: String?, gpuOk: Boolean) {
        typed()
        val job = bench.cells.run(noteId, id, away = where == "server", gpuOk = gpuOk)
        try { job.join() } catch (e: CancellationException) { bench.cells.stop(id); throw e }
        // It never got to run: the reason is the server's, not the code's.
        bench.cells.refusals.value[id]?.let { throw FriendlyException(it) }
    }
    override val elsewhere get() = "in the cloud"

    /** What is in the note's folder is the note's. Anything else on the computer is the user's, and asked for. */
    override suspend fun allows(call: AgentCall, cell: Cell?, away: Boolean): Boolean = when {
        cell != null -> away || may(Wish(Wish.Kind.Cell, cell.content, language = cell.language, cell = call.cell ?: 0))
        call.tool == "shell" -> may(Wish(Wish.Kind.Command, call.command.orEmpty(), call.about.orEmpty()))
        call.tool == "shell_type" -> may(Wish(Wish.Kind.Typing, (listOfNotNull(call.text?.takeIf { it.isNotEmpty() }) + call.keys.orEmpty()).joinToString("  ")))
        call.tool in setOf("read_file", "write_file", "edit_file") -> withContext(Dispatchers.IO) { machine.inside(call.path.orEmpty()) } != null ||
            may(Wish(if (call.tool == "read_file") Wish.Kind.Reading else Wish.Kind.Writing, machine.place(call.path.orEmpty()).path))
        else -> true
    }

    override val machines = Machines(cloud = null, phone = machine)
    override suspend fun computer(): ComputerAccess = withContext(Dispatchers.IO) {
        ComputerAccess(bench.computer.system, bench.computer.shellName, runCatching { File(folder, MEMORY_FILE).takeIf { it.isFile }?.readText()?.trim()?.take(MEMORY_MOST) }.getOrNull()?.ifEmpty { null })
    }
    /** What the Referee found to hold here goes in the note's memory, in place of what it found before. */
    override suspend fun standards(card: String) = withContext(Dispatchers.IO) {
        val file = File(folder, MEMORY_FILE)
        val was = runCatching { file.takeIf { it.isFile }?.readText() }.getOrNull().orEmpty()
        file.writeText(withStandards(was, card))
    }

    // ---------------------------------------------------------------- beyond the note

    /** What went wrong on the way to the server, in words. */
    private suspend fun <T> asked(what: suspend () -> T): T = try { what() } catch (e: CancellationException) { throw e } catch (e: FriendlyException) { throw e } catch (e: Exception) { throw FriendlyException(said(e, "load")) }

    override val others = object : OtherNotes {
        override suspend fun find(query: String, from: SearchFrom?): List<OtherNote> {
            val d = data0
            val at = d.notes[from?.id ?: noteId]
            val terms = searchTerms(query)
            val rows = if (terms.isEmpty()) d.liveNotes().sortedByDescending { it.updatedAt }.map { OtherNoteRow(it.id, it.title, it.outcome, it.updatedAt, it.parentId) }.toList()
            else d.search(terms, null, false, null).map { OtherNoteRow(it.id, it.title, it.outcome, it.updatedAt, it.parentId, true) }
            return rankOtherNotes(from?.id ?: noteId, from?.parentId ?: at?.parentId, from?.body ?: at?.notes.orEmpty(), rows.filter { it.id != noteId }, matched = terms.isNotEmpty())
        }
        override suspend fun open(id: String): SavedNote? = data0.let { d -> d.notes[id]?.let { SavedNote(it.title, it.notes, d.cellsOf(id), it.outcome, it.parentId) } }
    }

    override val data = object : AgentData {
        override val folder = "data"
        override suspend fun list(): List<Pair<String, Long>> = withContext(Dispatchers.IO) { File(this@NoteAgent.folder, folder).listFiles().orEmpty().filter { it.isFile }.sortedBy { it.name }.map { it.name to it.length() } }
        override suspend fun save(url: String, name: String?): Pair<String, Long> = asked { Net.download(url, name, File(this@NoteAgent.folder, folder)).let { it.name to it.length() } }
        override suspend fun find(query: String): DatasetFind = asked { bench.cloud.datasets(query) }
    }
    override val papers: suspend (String, Int?) -> PaperFind = { words, since -> asked { bench.cloud.papers(words, since) } }
    override val models = object : AgentModels {
        private fun none(): Nothing = throw FriendlyException("There is no model lab on this computer.")
        override val lab = false
        override suspend fun find(query: String, task: String?): List<FoundModel> = asked { bench.cloud.models(query, task) }
        override suspend fun list(): List<LabEntry> = emptyList()
        override suspend fun get(repo: String) = none()
        override suspend fun tryModel(e: LabEntry, prompt: String) = none()
        override suspend fun download(e: LabEntry) = none()
        override suspend fun push(e: LabEntry, repo: String, private: Boolean) = none()
    }
}

private const val STANDARDS = "## Standards (Referee research)"
/** [memory] with [card] as what the Referee found, in place of what was there under that heading. The rest is left as it is. */
internal fun withStandards(memory: String, card: String): String {
    val lines = memory.replace("\r\n", "\n").trimEnd().split("\n")
    val at = lines.indexOfFirst { it.trim() == STANDARDS }
    val end = if (at < 0) -1 else lines.drop(at + 1).indexOfFirst { it.startsWith("# ") || it.startsWith("## ") }.let { if (it < 0) lines.size else at + 1 + it }
    val new = "$STANDARDS\n\n${card.trim().lines().filterNot { it.trim() == STANDARDS }.joinToString("\n").trim()}"
    val rest = if (at < 0) lines.joinToString("\n") to "" else lines.take(at).joinToString("\n") to lines.drop(end).joinToString("\n")
    return listOf(rest.first.trimEnd(), new, rest.second.trim()).filter { it.isNotBlank() }.joinToString("\n\n") + "\n"
}
