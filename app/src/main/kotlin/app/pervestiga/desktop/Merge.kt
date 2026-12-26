package app.pervestiga.desktop

import app.pervestiga.core.Cell
import app.pervestiga.core.LastRun
import app.pervestiga.core.Note
import app.pervestiga.core.endPosition
import java.time.Instant

/** A note as this computer and the account last both had it. [note] null: they never had. [project]: its name, not its id. */
internal data class Both(val note: Note?, val cells: List<Cell>, val project: String?)

/** What a note here is once the account's changes are in it. */
internal class Merged(val note: Note, val cells: List<Cell>, val clash: Boolean, val runs: Map<String, LastRun>)

/**
 * The account's version [there] and [thereCells] taken into the one here, by what both last had ([both]). Each text is
 * told apart, so two people's or two devices' changes to different cells are simply both there. Where the same text was
 * written in both, the one here stays, and [Merged.clash] says that the other has to be kept too. Nothing written is
 * lost: a cell deleted in one place and changed in the other stays. [Merged.runs]: the runs that came, by cell.
 */
internal fun merge(both: Both, there: Note, thereCells: List<Cell>, here: Note, hereCells: List<Cell>, id: () -> String): Merged {
    var clash = false
    val runs = HashMap<String, LastRun>()

    fun <T> pick(h: T, t: T, b: T?, known: Boolean): T = if (h == t || (known && t == b)) h else if (known && h == b) t else h
    fun text(h: String, t: String, b: String?): String = when {
        h == t || t == b -> h
        h == b -> t
        // Never both here: an empty one has nothing to lose.
        b == null && h.isEmpty() -> t
        b == null && t.isEmpty() -> h
        else -> { clash = true; h }
    }

    fun cell(h: Cell, t: Cell, b: Cell?): Cell {
        val run = when {
            h.lastRun?.ranAt == t.lastRun?.ranAt -> h.lastRun
            b != null && t.lastRun?.ranAt == b.lastRun?.ranAt -> h.lastRun
            b != null && h.lastRun?.ranAt == b.lastRun?.ranAt -> t.lastRun
            else -> listOfNotNull(h.lastRun, t.lastRun).maxByOrNull { at(it.ranAt) }
        }
        if (run != null && run.ranAt != h.lastRun?.ranAt) runs[h.id] = run
        return h.copy(
            filename = pick(h.filename, t.filename, b?.filename, b != null), language = pick(h.language, t.language, b?.language, b != null),
            position = pick(h.position, t.position, b?.position, b != null), content = text(h.content, t.content, b?.content),
            noteBefore = text(h.noteBefore, t.noteBefore, b?.noteBefore), noteAfter = text(h.noteAfter, t.noteAfter, b?.noteAfter), lastRun = run,
        )
    }

    val before = both.cells.associateBy { it.id }
    val ours = hereCells.associateBy { it.id }
    val theirs = thereCells.associateBy { it.id }
    val cells = ArrayList<Cell>()
    for (h in hereCells) {
        val t = theirs[h.id]
        val b = before[h.id]
        if (t != null) cells += cell(h, t, b)
        else if (b == null) cells += h // new here
        // Deleted there, but changed here since: it stays, as a new cell, for its old one is gone for good.
        else if (!same(h, b)) cells += h.copy(id = id())
    }
    for (t in thereCells) if (t.id !in ours) {
        val b = before[t.id]
        if (b != null && same(t, b)) continue // deleted here
        t.lastRun?.let { runs[t.id] = it }
        cells += t.copy(userId = here.userId, noteId = here.id, position = if (cells.any { it.position == t.position }) endPosition(cells) else t.position)
    }

    val b = both.note
    val note = here.copy(
        title = text(here.title, there.title, b?.title), notes = text(here.notes, there.notes, b?.notes),
        outcome = if (b == null) here.outcome ?: there.outcome else pick(here.outcome, there.outcome, b.outcome, true),
        derivedFrom = here.derivedFrom ?: there.derivedFrom,
    )
    val changed = note != here || cells != hereCells
    return Merged(if (changed) note.copy(updatedAt = there.updatedAt) else here, cells, clash, runs)
}

private fun at(time: String): Instant = runCatching { Instant.parse(time) }.getOrDefault(Instant.EPOCH)

/** Whether two versions of a cell say the same, wherever they stand. */
internal fun same(a: Cell, b: Cell) =
    a.content == b.content && a.language == b.language && a.filename == b.filename && a.noteBefore == b.noteBefore && a.noteAfter == b.noteAfter && a.lastRun?.ranAt == b.lastRun?.ranAt
internal fun same(a: Note, b: Note) = a.title == b.title && a.notes == b.notes && a.outcome == b.outcome
