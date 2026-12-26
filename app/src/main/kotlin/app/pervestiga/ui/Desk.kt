package app.pervestiga.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.pervestiga.core.cellsOf
import app.pervestiga.core.displayTitle
import app.pervestiga.core.index
import app.pervestiga.desktop.Page
import app.pervestiga.desktop.Settings
import app.pervestiga.desktop.Shell
import app.pervestiga.desktop.Workbench
import app.pervestiga.desktop.exportName
import app.pervestiga.desktop.exported
import app.pervestiga.desktop.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the window shows, and what is done from it. [ui]: the window's own thread. */
class Desk(val bench: Workbench, val ui: CoroutineScope) {
    val library get() = bench.library

    var settings by mutableStateOf(bench.settings.read()); private set
    private var writing: Job? = null
    fun set(change: (Settings) -> Settings) {
        settings = change(settings)
        ThemePref.current.value = ThemeChoice.entries.firstOrNull { it.name == settings.theme } ?: ThemeChoice.System
        writing?.cancel()
        writing = ui.launch { delay(400); bench.settings.write(settings) }
    }

    /** The open note. */
    var page by mutableStateOf<Page?>(null); private set
    /** What is in front of the notes, or none of it: the open note is. */
    var over by mutableStateOf<Over?>(null); private set
    /** All that the notes hold, at once. */
    sealed interface Over {
        /** How the notes connect. [around]: the note it is about. */
        data class Map(val around: String? = null) : Over
        data object Figures : Over
        /** What the open note reads, and where to find more. */
        data object Data : Over
        data object Models : Over
    }
    fun show(o: Over) { page?.write(); told = null; over = o }
    fun back() { over = null }
    /** The cell the open note is to go to. */
    var toCell by mutableStateOf<String?>(null)
    fun openAt(noteId: String, cellId: String) { open(noteId); if (page?.id == noteId) toCell = cellId }

    /** What went wrong last, until it is read. */
    var problem by mutableStateOf<String?>(null)
    /** What was done, where that can't be seen by itself. */
    var told by mutableStateOf<String?>(null)
    /** The app closes for its new version, which is then installed and opened. */
    var restarting by mutableStateOf(false)
    /** The search is to have the keys. */
    var finding by mutableStateOf(false)
    /** A new note's title is there to be written at once. */
    var fresh by mutableStateOf<String?>(null)
    /** The terminal the user went to: it has the keys as soon as it is there. */
    var into by mutableStateOf<Shell?>(null)
    /** The keys go to a terminal now. */
    var typing = false
    /** The terminal in view, for each note. */
    var shown by mutableStateOf<Map<String, Shell>>(emptyMap())

    /** Signing in is in front: what for, and what waits for it. */
    var signingIn by mutableStateOf<SigningIn?>(null); private set
    class SigningIn(val why: String, val then: () -> Unit)

    /** Does what needs the account: at once, or once the user has signed in. Whoever turns back is left where they were. */
    fun withAccount(why: String, then: () -> Unit) { if (bench.account.who.value?.name != null) then() else signingIn = SigningIn(why, then) }
    fun signedIn(yes: Boolean) { val s = signingIn; signingIn = null; if (yes) { bench.cells.resume(); s?.then?.invoke() } }
    fun signOut() = tried { bench.assistants.leave(); bench.account.signOut() }
    /** The account goes, and all it holds in the cloud; the notes on this computer stay. */
    suspend fun deleteAccount(typed: String) {
        bench.cloud.deleteAccount(typed)
        bench.assistants.leave(); bench.account.signOut()
        told = "Your account was deleted. The notes on this computer are still here."
    }

    /** The box of the Assistant is to have the keys. */
    var asking by mutableStateOf(false)
    /** Opens the Assistant beside the note. */
    fun assistant() = withAccount(ASSISTANT) { set { it.copy(assistant = true) }; asking = true; page?.let { bench.assistants.of(it.id).resume() } }
    fun stopCommand(a: app.pervestiga.desktop.Assistant, job: String) = tried { a.note.machine.stop(job) }
    /** Opens the file with what the Assistant knows of this note in the system's own editor for it. */
    fun memory(noteId: String) = tried {
        val file = java.io.File(library.folder(noteId), app.pervestiga.desktop.MEMORY_FILE)
        kotlinx.coroutines.withContext(Dispatchers.IO) {
            if (!file.exists()) file.writeText("# What the Assistant should know about this note\n\n")
            try { java.awt.Desktop.getDesktop().open(file) } catch (_: Exception) { bench.computer.reveal(file) }
        }
    }
    /** What the Assistant proposed for another note goes in it, once. */
    suspend fun apply(p: app.pervestiga.core.NoteProposal): String {
        val other = library.data.value.notes[p.noteId] ?: throw IllegalStateException("That note is gone.")
        if (p.text.trim() in other.notes) return "already"
        val text = app.pervestiga.core.placeNoteText(other.notes, app.pervestiga.core.NoteWrite(p.text, p.after)).first
        library.change(app.pervestiga.core.Op.PatchNote(p.noteId, kotlinx.serialization.json.JsonObject(mapOf("notes" to kotlinx.serialization.json.JsonPrimitive(text)))))
        library.inStep(p.noteId)
        return "applied"
    }

    init {
        set { it }
        bench.assistants.typed = { id -> kotlinx.coroutines.withContext(ui.coroutineContext) { page?.takeIf { it.id == id }?.write() } }
    }

    /** To the search in the list of notes, which opens for it. */
    fun find() { if (!settings.list) set { it.copy(list = true) }; finding = true }

    fun open(id: String) {
        over = null
        if (settings.alone) set { it.copy(alone = false) }
        if (page?.id == id || id !in library.data.value.notes) return
        leave()
        told = null
        page = Page(id, library)
        set { it.copy(note = id) }
        if (bench.account.who.value?.name != null) bench.assistants.of(id).resume()
    }

    /** The open note is put away: what was written is in its folder, and a terminal that was only looked at ends. */
    private fun leave() {
        val was = page ?: return
        was.write()
        page = null
        val shells = bench.shells.all.value[was.id].orEmpty()
        if (shells.none { it.used }) bench.shells.closeAll(was.id)
        bench.scope.launch { library.inStep(was.id); bench.settle(was.id) }
    }

    /** The first look at the notes. */
    suspend fun begin() {
        ui.launch { while (true) { bench.updates.look(settings.updates); delay(4 * 3_600_000L) } }
        library.open()
        bench.cells.resume()
        bench.sync.begin()
        bench.log.begin()
        bench.datasets.begin()
        val d = library.data.value
        (settings.note?.takeIf { it in d.notes } ?: d.index().firstOrNull()?.id)?.let(::open)
    }

    /** What came, went or moved in the notes' folder. */
    suspend fun look() {
        library.look()
        val p = page ?: return
        if (p.id !in library.data.value.notes) { page = null; bench.shells.closeAll(p.id); problem = "“${displayTitle(p.title)}” is no longer in the Pervestiga folder." }
    }

    private fun tried(what: suspend () -> Unit) = ui.launch {
        try { what() } catch (e: CancellationException) { throw e } catch (e: app.pervestiga.desktop.Refused) { problem = said(e) } catch (e: Exception) { problem = e.message ?: "That couldn’t be done." }
    }

    /** The note as a file where the user wants it: asked for with the system's own window. */
    fun export(noteId: String, format: app.pervestiga.core.ExportFormat) = tried {
        page?.takeIf { it.id == noteId }?.write()
        delay(60) // the menu it was chosen in goes first: nothing is drawn while the system asks
        val window = java.awt.Frame.getFrames().firstOrNull { it.isShowing }
        val ask = java.awt.FileDialog(window, "Export note", java.awt.FileDialog.SAVE).apply { file = library.exportName(noteId, format); isVisible = true }
        val file = app.pervestiga.desktop.exportFile(java.io.File(ask.directory ?: return@tried, ask.file ?: return@tried), format)
        val bytes = library.exported(noteId, format)
        try { kotlinx.coroutines.withContext(Dispatchers.IO) { file.writeBytes(bytes) } } catch (_: java.io.IOException) { throw app.pervestiga.core.FriendlyException("The file couldn’t be saved in ${file.parent}. Choose another folder.") }
        told = "Saved as ${file.path}"
    }

    /** Shows it in the system's file manager. */
    fun reveal(file: java.io.File) { bench.scope.launch(Dispatchers.IO) { try { bench.computer.reveal(file) } catch (_: Exception) { ui.launch { problem = "The folder is ${file.path}" } } } }

    /** [parent]: the note it is a sub-note of. */
    fun newNote(project: String? = null, parent: String? = null) = tried {
        page?.write()
        val id = library.create("Untitled", project, parent = parent)
        library.data.value.notes[id]?.projectId?.let { p -> set { it.copy(folded = it.folded - p) } }
        parent?.let { p -> set { it.copy(folded = it.folded - p) } }
        open(id)
        fresh = id
    }
    /** Makes a new attempt of the note and opens it. */
    suspend fun attempt(noteId: String, change: String) {
        page?.takeIf { it.id == noteId }?.write()
        open(library.attempt(noteId, change))
    }
    /** The files the user chooses, in the system's own window for it. */
    fun choose(title: String, then: suspend (List<java.io.File>) -> Unit) = tried {
        delay(60) // as for export
        val window = java.awt.Frame.getFrames().firstOrNull { it.isShowing }
        val files = java.awt.FileDialog(window, title, java.awt.FileDialog.LOAD).apply { isMultipleMode = true; isVisible = true }.files.toList()
        if (files.isNotEmpty()) then(files)
    }

    /** The notes other people share with the user. */
    var withMe by mutableStateOf<List<app.pervestiga.core.SharedWithMe>>(emptyList()); private set
    suspend fun lookWithMe() { withMe = if (bench.account.who.value == null) emptyList() else try { bench.shares.withMe() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { withMe } }
    fun respond(s: app.pervestiga.core.SharedWithMe, accept: Boolean) = tried { bench.shares.respond(s.noteId, accept); lookWithMe() }

    /** Hugging Face, connected in the user's browser. */
    var huggingFace by mutableStateOf<app.pervestiga.desktop.Cloud.HuggingFace?>(null); private set
    var connecting by mutableStateOf(false); private set
    suspend fun lookHuggingFace() { huggingFace = if (bench.account.who.value == null) null else try { bench.cloud.huggingFace() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { huggingFace } }
    fun connectHuggingFace() { if (!connecting) { connecting = true; tried { try { bench.cloud.connectHuggingFace(); lookHuggingFace() } finally { connecting = false } } } }
    fun leaveHuggingFace() = tried { bench.cloud.leaveHuggingFace(); lookHuggingFace() }

    /** Scripts and notebooks the user has become a note, each a cell of it. */
    fun import(project: String? = null) = choose("Import") { import(it, project) }
    suspend fun import(files: List<java.io.File>, project: String?) {
        val read = kotlinx.coroutines.withContext(Dispatchers.IO) { files.map { f -> if (f.length() > app.pervestiga.core.MAX_UPLOAD_BYTES) app.pervestiga.core.tooLarge(f.name) else app.pervestiga.core.prepareUpload(f.name, f.readBytes()) } }
        val no = read.filterIsInstance<app.pervestiga.core.UploadResult.Failed>()
        if (no.isNotEmpty()) problem = no.joinToString(" ") { it.error }
        val ok = read.filterIsInstance<app.pervestiga.core.UploadResult.Ok>().map { it.file }
        if (ok.isEmpty()) return
        page?.write()
        val id = library.create(ok.joinToString(", ") { it.filename }.take(200), project)
        val now = java.time.Instant.now().toString()
        library.change(app.pervestiga.core.Op.CreateCells(ok.mapIndexed { i, f -> app.pervestiga.core.Cell(java.util.UUID.randomUUID().toString(), app.pervestiga.desktop.Library.ME, id, f.filename, f.language, f.content, i, createdAt = now, updatedAt = now) }))
        library.inStep(id)
        open(id)
    }
    fun newProject(name: String) = tried { library.createProject(name) }
    fun rename(id: String, title: String) = tried { library.rename(id, title.trim()); library.inStep(id); bench.settle(id) }
    /** The title was written: the folder gets its name. */
    fun settle(p: Page) { p.write(); bench.scope.launch { library.inStep(p.id); bench.settle(p.id) } }
    fun move(id: String, project: String?, parent: String? = null) = tried { problem = bench.move(id, project, parent) }
    fun renameProject(id: String, name: String) = tried { problem = bench.renameProject(id, name) }
    fun delete(id: String) = tried {
        if (page?.id == id) page?.write()
        val open = page?.id == id
        if (open) page = null
        problem = bench.delete(id)
        if (open) (if (problem == null) library.data.value.index().firstOrNull()?.id else id)?.let(::open)
    }
    fun deleteProject(id: String) = tried {
        val open = page?.takeIf { p -> library.data.value.notes[p.id]?.projectId == id }?.also { it.write(); page = null }?.id
        problem = bench.deleteProject(id)
        if (open != null) (if (problem == null) library.data.value.index().firstOrNull()?.id else open)?.let(::open)
    }

    /** Files the user dropped on the note: copies of them are its data. */
    fun bring(files: List<java.io.File>) = tried {
        val id = page?.id ?: return@tried
        val names = library.bring(id, files)
        told = if (names.size == 1) "${names[0]} is in this note’s data folder. In a cell, it is “data/${names[0]}”." else "${names.joinToString(", ")} are in this note’s data folder."
    }

    /** The cell the user is asked about: whether it is to run in the cloud, and on what. */
    var clouding by mutableStateOf<String?>(null)
    var needsGpu = false; private set
    /** How many of the note's cells would run in the cloud, while the user is asked about all of them. */
    var cloudingAll by mutableStateOf<Int?>(null)

    fun run(cellId: String) {
        val p = page ?: return
        p.write()
        val cell = library.data.value.cells[cellId] ?: return
        val c = p.cell(cell)
        c.writing = false
        if (!bench.cells.inCloud(c.language, c.code.text)) bench.cells.run(p.id, cellId)
        else if (settings.askCloud) toCloud(cellId)
        else withAccount(CLOUD) { bench.cells.run(p.id, cellId, away = true) }
    }
    /** Offers the cloud for this cell. */
    fun toCloud(cellId: String, gpu: Boolean = false) { page?.write(); withAccount(CLOUD) { needsGpu = gpu; clouding = cellId } }
    /** What was chosen is in the cell, and it runs: in the cloud, or here again. */
    fun runAs(cellId: String, code: String, away: Boolean) {
        val p = page ?: return
        val c = p.cell(library.data.value.cells[cellId] ?: return)
        if (code != c.code.text) { c.code.replaceAll(code); c.edited() }
        c.writing = false
        p.write()
        bench.cells.run(p.id, cellId, away)
    }
    fun runAll(asked: Boolean = false) {
        val p = page ?: return
        p.write()
        val away = library.data.value.cellsOf(p.id).count { p.cell(it).let { c -> c.code.text.isNotBlank() && bench.cells.inCloud(c.language, c.code.text) } }
        if (away == 0) bench.cells.runAll(p.id)
        else withAccount(CLOUD) { if (asked || !settings.askCloud) bench.cells.runAll(p.id) else cloudingAll = away }
    }

    fun newShell(noteId: String): Shell = bench.shells.new(noteId).also { s -> show(noteId, s) }
    fun show(noteId: String, shell: Shell) { shown = shown + (noteId to shell); into = shell }
    /** The note has the room its terminal had. What runs there goes on. */
    fun fold() = set { it.copy(terminal = false, alone = false) }
    /** Closes a terminal. With the last one the note has the room: the pane is folded. */
    fun closeShell(noteId: String, shell: Shell) {
        val all = bench.shells.all.value[noteId].orEmpty()
        if (all == listOf(shell) && (shell.name == null || !shell.ended.value)) fold()
        if (shown[noteId] == shell) shown = all.getOrNull(all.indexOf(shell).let { if (it > 0) it - 1 else 1 })?.let { shown + (noteId to it) } ?: (shown - noteId)
        bench.scope.launch { bench.close(noteId, shell) }
    }
    /** Runs commands a cell was given by mistake where they belong: in a terminal that waits for one. */
    fun inTerminal(commands: String) {
        val id = page?.id ?: return
        set { it.copy(terminal = true) }
        val shell = bench.shells.all.value[id].orEmpty().let { all -> listOfNotNull(shown[id]?.takeIf { it in all }) + all }.firstOrNull { !it.busy && !it.ended.value } ?: newShell(id)
        show(id, shell)
        commands.trim().lines().forEach { shell.type(it + "\r") }
    }

    /** The note the user is asked about: whether it is to sync, or no longer. */
    var syncing by mutableStateOf<String?>(null)
    var unsyncing by mutableStateOf<String?>(null)
    /** Sync's own window is open. */
    var syncList by mutableStateOf(false)
    fun sync(noteId: String) = withAccount(STORE) { syncing = noteId }
    fun syncAll() = withAccount(STORE) { syncList = true }
    fun unsync(noteId: String, delete: Boolean) = tried { bench.sync.off(noteId, delete) }

    /** The note whose sharing is open, and whether it is to sync first. */
    var sharing by mutableStateOf<String?>(null)
    var syncsForSharing by mutableStateOf(false)
    fun share(noteId: String) = withAccount(SHARE) {
        page?.takeIf { it.id == noteId }?.write()
        syncsForSharing = noteId !in bench.sync.notes.value
        sharing = noteId
    }

    /** The note whose saving to GitHub is open. */
    var toGitHub by mutableStateOf<String?>(null)
    /** Goes on when its window is closed; how it ended is then said beside the note. */
    fun saveToGitHub(noteId: String, repo: String, private: Boolean, end: (app.pervestiga.desktop.GitHub.Saved?, String?) -> Unit) = tried {
        page?.takeIf { it.id == noteId }?.write()
        library.inStep(noteId)
        var saved: app.pervestiga.desktop.GitHub.Saved? = null
        var no: String? = null
        try { saved = bench.github.save(noteId, library.folder(noteId), repo, private, "Saved from Pervestiga") } catch (e: Exception) { no = said(e, "save") }
        // What was only on GitHub is in the folder now.
        library.inStep(noteId)
        if (toGitHub == noteId) end(saved, no) else { saved?.let { told = "Saved to github.com/${it.repo}" }; no?.let { problem = it } }
    }

    companion object { private const val CLOUD = "Sign in to run cells in the cloud."; const val ASSISTANT = "Sign in to use the Assistant."; const val STORE = "Projects and notes on every device. Free for now."; const val BACK = "Welcome back to Pervestiga cloud."; const val SHARE = "Sign in to share a note." }

    fun download(version: String) { ui.launch { try { bench.updates.bring(version) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { problem = "The update couldn’t be downloaded. Check your connection and try again." } } }

    /** What is written on the page, into its folder. */
    suspend fun save() { page?.write(); page?.let { library.inStep(it.id) } }
    /** The window closes. */
    suspend fun end() {
        save()
        writing?.cancel()
        bench.settings.write(settings)
        bench.end()
    }
}
