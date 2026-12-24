package app.pervestiga.desktop

import app.pervestiga.core.ExportCell
import app.pervestiga.core.ExportFormat
import app.pervestiga.core.ExportNote
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.cellsOf
import app.pervestiga.core.exportBaseName
import app.pervestiga.core.markdownToHtml
import app.pervestiga.core.toMarkdownZip
import app.pervestiga.core.toNotebook
import app.pervestiga.core.toWebPage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant

/** The whole note as one file for elsewhere, with what its cells' last runs printed and made. What a run made and is no longer there is left out. */
suspend fun Library.exported(noteId: String, format: ExportFormat): ByteArray = withContext(Dispatchers.IO) {
    val d = data.value
    val note = d.notes[noteId] ?: throw FriendlyException("That note is gone.")
    val cells = d.cellsOf(noteId).map { c ->
        val files = c.lastRun?.outputs?.let { o ->
            o.items.flatMap { it.files.values }.distinct().map { it to File(made(noteId, o.dir), it) }.filter { it.second.isFile }.associate { (name, f) -> name to f.readBytes() }
        }
        ExportCell(c.filename, c.language, c.content, c.noteBefore, c.noteAfter, c.lastRun, files.orEmpty())
    }
    val whole = ExportNote(note.title, note.notes, note.outcome, cells, Instant.now().toString())
    when (format) {
        ExportFormat.Ipynb -> toNotebook(whole).toByteArray()
        ExportFormat.Html -> toWebPage(whole, ::markdownToHtml).toByteArray()
        ExportFormat.Md -> toMarkdownZip(whole)
    }
}

/** What the file is called to begin with. */
fun Library.exportName(noteId: String, format: ExportFormat) = "${exportBaseName(data.value.notes[noteId]?.title.orEmpty())}.${format.ext}"

/** The file the user named, ending as its kind does. A name the user didn't see doesn't replace what has it. */
fun exportFile(chosen: File, format: ExportFormat): File {
    if (chosen.extension.equals(format.ext, ignoreCase = true)) return chosen
    return generateSequence(1) { it + 1 }.map { File(chosen.absoluteFile.parentFile, "${chosen.name}${if (it == 1) "" else " ($it)"}.${format.ext}") }.first { !it.exists() }
}
