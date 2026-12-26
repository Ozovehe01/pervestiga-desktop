package app.pervestiga.desktop

import app.pervestiga.core.RuffProcess
import app.pervestiga.core.cellsOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Everything the app is made of on one computer, without a window. */
class Workbench(val computer: Computer, val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default), site: Site = Site.ours) {
    val library = Library(computer.notes, computer.records)
    val environments = Environments(computer, program(computer, "uv"))
    val account = Account(File(computer.own, "account"), computer, site) { address -> java.awt.Desktop.getDesktop().browse(java.net.URI(address)) }
    val cloud = Cloud(account, site)
    /** Checks and formats code. */
    val ruff = RuffProcess(program(computer, "ruff"))
    val cells = Cells(computer, library, environments, cloud, computer.own, scope)
    val shells = Shells(computer, library, environments, scope)
    val sync: Sync = Sync(account, library, File(computer.records, "sync"), scope) { id, project, parent, move ->
        // A terminal the user works in isn't closed for a change made elsewhere.
        if (!move) { settle(id); true }
        else with(id).let { all -> if (all.any(::busy) || all.any(::used)) false else away(all) { library.place(id, project, parent) } }
    }
    val datasets = Datasets(library, account, scope).also { cells.place = it::place }
    val log = RunLog(library, account, sync, scope).also { cells.kept = it::keep }
    val shares = Shares(account, cloud, sync, site)
    val github = GitHub(File(computer.own, "github"), computer, site.githubApi, site.github)
    // Connected by an earlier version, which left gh out.
    init { scope.launch { github.signInGh() } }
    val assistants = Assistants(this)
    val auto = AutoRuns(library, cells, computer.own, scope, assistants::works) { it in assistants.choices.value.freely }
    val updates = Updates(computer)
    val settings = SettingsFile(File(computer.own, "settings.json"))

    /** Notes whose folders are on their way to another name or place: no terminal is opened in them meanwhile. */
    val moving: StateFlow<Set<String>> get() = onTheWay
    private val onTheWay = MutableStateFlow<Set<String>>(emptySet())
    /** Notes with a new title whose folder is in use under the old one. */
    private val later = ConcurrentHashMap.newKeySet<String>()

    /** Something of this note's is going on in its folder: a program in a terminal, a cell. */
    fun busy(noteId: String): Boolean = noteId in github.saving.value || assistants.busy(noteId) || shells.all.value[noteId].orEmpty().any { it.busy } || library.data.value.cellsOf(noteId).any { cells.going.value[it.id]?.cloud == false }
    val busy: Boolean get() = library.data.value.notes.keys.any(::busy)

    /** The note and those in its folder: they go where it goes. */
    private fun with(noteId: String) = listOf(noteId) + library.under(noteId)
    private fun used(noteId: String) = shells.all.value[noteId].orEmpty().any { it.used }

    /** Leaves the folder alone (a folder that a program is in can't be moved on Windows) while [then] does something with it. */
    private suspend fun away(notes: Collection<String>, then: suspend () -> Boolean): Boolean {
        onTheWay.update { it + notes }
        try {
            notes.forEach(shells::closeAll)
            // A program that was told to end takes a moment to.
            repeat(20) { if (then()) return true; delay(100) }
            return false
        } finally { onTheWay.update { it - notes.toSet() } }
    }

    /** Gives the folder the note's title once nothing is lost by it: a terminal that was used stays open where it is. */
    suspend fun settle(noteId: String) {
        if (library.inPlace(noteId)) { later -= noteId; return }
        later += noteId
        val all = with(noteId)
        if (all.any(::busy) || all.any(::used)) return
        if (away(all) { library.place(noteId) }) later -= noteId
    }

    /** Closes a terminal, and does what waited for that. */
    suspend fun close(noteId: String, shell: Shell) {
        shells.close(noteId, shell)
        for (id in later.filter { it == noteId || noteId in library.under(it) }) settle(id)
    }

    /** What stands in the way of moving, renaming or deleting these notes' folders; null: nothing. */
    private fun held(notes: Collection<String>): String? =
        if (notes.none(::busy)) null else if (notes.size == 1) "Something is still running in this note. Stop it first." else "Something is still running in one of these notes. Stop it first."
    private val stuck = "The folder couldn’t be moved. Close any other program that uses it, and try again."

    // Each says what went wrong; null: done.
    suspend fun move(noteId: String, project: String?, parent: String? = null): String? = with(noteId).let { all -> held(all) ?: if (away(all) { library.place(noteId, project, parent) }) null else stuck }
    suspend fun delete(noteId: String): String? = with(noteId).let { all -> held(all) ?: if (away(all) { library.remove(noteId, computer::trash) }) { assistants.gone(noteId); sync.deleted(listOf(noteId)); null } else stuck }
    suspend fun renameProject(id: String, name: String): String? = notesIn(id).let { n -> held(n) ?: if (away(n) { library.renameProject(id, name) }) null else stuck }
    suspend fun deleteProject(id: String): String? = notesIn(id).let { n -> held(n) ?: if (away(n) { library.removeProject(id, computer::trash) }) { n.forEach(assistants::gone); sync.deleted(n); null } else stuck }
    private fun notesIn(project: String) = library.data.value.notes.values.filter { it.projectId == project }.map { it.id }

    /** The app closes: what runs ends, and folders that waited get their names. */
    suspend fun end() {
        assistants.leave()
        cells.close()
        shells.closeAll()
        sync.end()
        for (id in later) away(with(id)) { library.place(id) }
    }
}

/** A program that comes with the app. Where its installer doesn't keep what makes it one, or nothing else gets to it, it is run from the app's own folder. */
private fun program(computer: Computer, name: String): File {
    val came = File(System.getProperty("compose.application.resources.dir") ?: ".", computer.program(name))
    if (!came.isFile || came.canExecute() && !computer.closed) return came
    val to = File(computer.own, "programs/${came.name}")
    if (to.length() != came.length() || to.lastModified() != came.lastModified()) {
        to.parentFile.mkdirs()
        came.copyTo(to, overwrite = true)
        to.setExecutable(true)
        to.setLastModified(came.lastModified())
    }
    return to
}
