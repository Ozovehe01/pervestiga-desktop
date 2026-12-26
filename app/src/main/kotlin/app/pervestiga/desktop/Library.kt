package app.pervestiga.desktop

import app.pervestiga.core.attempt
import app.pervestiga.core.putInPlace
import app.pervestiga.core.CELLS_DIR
import app.pervestiga.core.Cell
import app.pervestiga.core.DATA_DIR
import app.pervestiga.core.LocalData
import app.pervestiga.core.KEPT_DIR
import app.pervestiga.core.NOTE_FILE
import app.pervestiga.core.Note
import app.pervestiga.core.NoteBook
import app.pervestiga.core.Op
import app.pervestiga.core.Project
import app.pervestiga.core.RESULTS_DIR
import app.pervestiga.core.apply
import app.pervestiga.core.cellsOf
import app.pervestiga.core.isJunction
import app.pervestiga.core.leftOut
import app.pervestiga.core.safeName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * The notes, as real folders in one that is the user's own ([root]):
 *
 *   Pervestiga/Steel/Annealing/note.md   a note in a project
 *   Pervestiga/Ideas/note.md             a note in none
 *   Pervestiga/Ideas/Second try/note.md  a sub-note: its folder is in that of the note it is under
 *
 * core's NoteBook.kt says what is in a note's folder and how it and the app are kept in step. The folders are the truth: one
 * that is copied in is a note, one that was renamed or moved is still the same note, and one that is taken away is
 * gone from the list, with what the app knew of it kept in case it comes back. [own] has the app's part: which
 * folder is which note, the results of its last runs, and nothing the user needs to find.
 */
class Library(val root: File, private val own: File, private val now: () -> Instant = Instant::now) {
    /** What the app has of one note. */
    @Serializable
    private data class Kept(val path: String, val note: Note, val cells: List<Cell>)

    /** The notes that are there now, with their cells; a project is a folder, and its id is the folder's name. */
    private val state = MutableStateFlow(LocalData())
    val data: StateFlow<LocalData> = state

    /** Where each note is, under [root]; also those whose folder is away. */
    private val places = ConcurrentHashMap<String, String>()
    private val away = ConcurrentHashMap<String, Kept>()
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val finding = Mutex()

    /** What each note's page has to say of its folder: a version put in kept/, a file too long to show. */
    val said = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    fun say(noteId: String, line: String) = said.update { s -> s + (noteId to (s[noteId].orEmpty() + line).distinct()) }
    /** How many times something other than the app has changed the note's own files (note.md, cells/). */
    fun outside(noteId: String): Int = outside[noteId] ?: 0
    private val outside = ConcurrentHashMap<String, Int>()
    fun dismiss(noteId: String) = said.update { it - noteId }

    private fun part(noteId: String) = File(own, "notes/$noteId")
    private fun file(noteId: String) = File(part(noteId), "note.json")
    private fun book(noteId: String) = NoteBook(folder(noteId), File(part(noteId), "files.json"))
    /** Where a run keeps what it makes. */
    fun run(noteId: String, cellId: String, runId: String) = File(part(noteId), "runs/$cellId/$runId")
    /** The folder with a kept run's files (SavedOutputs.dir). */
    fun made(noteId: String, dir: String) = File(part(noteId), "runs/$dir")
    /** What the app keeps of a note beside its folder. */
    fun kept(noteId: String) = part(noteId)
    /** What a note's terminals and cells need as they start. */
    fun work(noteId: String) = File(part(noteId), "work").apply { mkdirs() }

    /** The note's folder. */
    fun folder(noteId: String): File = File(root, places.getValue(noteId))

    /** Reads what the app knew, then the folders. */
    suspend fun open() = withContext(Dispatchers.IO) {
        root.mkdirs()
        for (d in File(own, "notes").listFiles().orEmpty()) {
            val k = runCatching { json.decodeFromString(Kept.serializer(), File(d, "note.json").readText()) }.getOrNull() ?: continue
            places[k.note.id] = k.path
            away[k.note.id] = k
        }
        look()
    }

    /** The folders with a note in them, a note before its sub-notes, and the projects: a folder of [root] that isn't a note is one. */
    private fun folders(): Pair<List<String>, List<String>> {
        fun inside(f: File) = f.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") && !Files.isSymbolicLink(it.toPath()) && !isJunction(it) }.sortedBy { it.name.lowercase() }
        fun isNote(f: File) = File(f, NOTE_FILE).isFile
        fun with(note: File, path: String): List<String> = listOf(path) + inside(note).filter { it.name.lowercase() !in TAKEN && !leftOut(it.name) && isNote(it) }.flatMap { with(it, "$path/${it.name}") }
        val (notes, projects) = inside(root).partition(::isNote)
        return (notes.flatMap { with(it, it.name) } + projects.flatMap { p -> inside(p).filter(::isNote).flatMap { with(it, "${p.name}/${it.name}") } }) to projects.map { it.name }
    }

    /** The notes in this one's folder, those in theirs too. */
    fun under(noteId: String): List<String> = places[noteId]?.let { at -> state.value.notes.keys.filter { places[it]?.startsWith("$at/") == true } }.orEmpty()

    /** The folders in a note's own that are its sub-notes'. */
    fun subFolders(noteId: String): Set<String> = places[noteId]?.let { at -> under(noteId).mapTo(HashSet()) { places.getValue(it).removePrefix("$at/").substringBefore('/') } }.orEmpty()

    /** Finds what came, went or moved in [root]. */
    suspend fun look() = finding.withLock {
        withContext(Dispatchers.IO) {
            val (found, projects) = folders()
            val here = state.value.notes.keys
            val at = places.entries.associate { (id, path) -> path to id }
            val gone = here.filter { places[it] !in found }
            val new = found.filter { it !in at }
            // A folder with another name or in another place, told by its text: the note that had it goes on there.
            val moved = HashMap<String, String>()
            val before = HashMap(places)
            for (path in new) {
                // What was in a note's folder went with it, by the name it has there.
                moved[path.substringBeforeLast('/', "")]?.let { up -> at["${before[up]}/${path.substringAfterLast('/')}"] }?.takeIf { before[it] !in found && it !in moved.values }?.let { moved[path] = it; continue }
                val text = NoteBook.textIn(File(root, path))
                val id = (gone + away.keys.filter { places[it] !in found }).firstOrNull { it !in moved.values && known(it)?.let { n -> NoteBook.textOf(n) } == text } ?: continue
                moved[path] = id
            }
            for ((path, id) in moved) {
                // Named again in the file manager: that is the note's name now, where the folder had it before.
                val name = path.substringAfterLast('/')
                val was = places.put(id, path)!!.substringAfterLast('/')
                val note = known(id)!!
                if (name != was && named(was, note.title)) {
                    val now = note.copy(title = name)
                    if (away.containsKey(id)) away.computeIfPresent(id) { _, k -> Kept(path, now, k.cells) } else state.update { d -> d.copy(notes = d.notes + (id to now)) }
                }
            }
            for (id in gone) if (id !in moved.values) {
                val n = state.value.notes.getValue(id)
                away[id] = Kept(places.getValue(id), n, state.value.cellsOf(id))
                state.update { d -> d.copy(notes = d.notes - id, cells = d.cells.filterValues { it.noteId != id }) }
            }
            val ids = HashMap<String, String>()
            for (path in found) {
                val id = moved[path] ?: at[path]
                val known = id?.let { away.remove(it) }
                val project = path.substringBefore('/', "").takeIf { it in projects }
                val parent = ids[path.substringBeforeLast('/', "")]
                if (id != null && known == null) { // it was here all along
                    ids[path] = id
                    val elsewhere = state.value.notes.getValue(id).let { it.projectId != project || it.parentId != parent }
                    if (elsewhere) state.update { d -> d.copy(notes = d.notes + (id to d.notes.getValue(id).copy(projectId = project, parentId = parent))) }
                    if (elsewhere || path in moved) save(id)
                    continue
                }
                val note = known?.note?.copy(projectId = project, parentId = parent) ?: NoteBook.from(File(root, path), Note(id = UUID.randomUUID().toString(), userId = ME, projectId = project, parentId = parent, title = path.substringAfterLast('/'), createdAt = now().toString(), updatedAt = now().toString()))
                places[note.id] = path
                ids[path] = note.id
                state.update { d -> d.copy(notes = d.notes + (note.id to note), cells = d.cells + known?.cells.orEmpty().associateBy { it.id }) }
                if (known == null) inStep(note.id) else save(note.id)
            }
            state.update { d -> projects.map { Project(it, it) }.let { p -> if (p == d.projects) d else d.copy(projects = p) } }
        }
    }

    /** Whether a folder has the name of a note with this title: "Run 2" is that of a second Run. */
    private fun named(folder: String, title: String, parent: File? = null) = Regex(Regex.escape(name(title, parent)) + "( \\d+)?").matches(folder)

    /** The folder's name for a title. In a note's folder it is as short as it must be: programs on Windows take paths of some 250 letters, and there is still a file's to come. */
    private fun name(title: String, parent: File?) = safeName(title, "Untitled").let { n -> if (parent == null || !File(parent, NOTE_FILE).isFile) n else n.take((PATH - parent.path.length).coerceIn(24, 80)).trimEnd(' ', '.') }

    private fun known(id: String): Note? = state.value.notes[id] ?: away[id]?.note

    /** Whole or not at all. */
    private fun save(noteId: String) {
        val d = state.value
        val note = d.notes[noteId] ?: return
        val to = file(noteId)
        to.parentFile.mkdirs()
        val made = File.createTempFile("saving", null, to.parentFile)
        made.writeText(json.encodeToString(Kept.serializer(), Kept(places.getValue(noteId), note, d.cellsOf(noteId))))
        putInPlace(made, to)
    }

    /** Makes a change of the user's. The folder has it at the next [inStep]. */
    fun change(op: Op) = state.update { d -> d.apply(op, now().toString()).copy(outbox = emptyList()) }

    /** Takes in what came from elsewhere. [f] is asked again when the notes changed meanwhile. */
    fun alter(f: (LocalData) -> LocalData) {
        val was = state.value.cells
        state.update(f)
        state.value.cells.values.filter { it.content != was[it.id]?.content }.mapTo(HashSet()) { it.noteId }.forEach(elsewhere)
    }
    /** Told of the notes whose code came from another device. */
    internal var elsewhere: (String) -> Unit = {}

    /** The cells whose code a program wrote, in the note's folder, since the app was opened. */
    fun written(noteId: String): Set<String> = written[noteId].orEmpty()
    private val written = ConcurrentHashMap<String, Set<String>>()

    /** One look at a note and its folder, both ways, until they agree. True when a file is still being written: look again in a moment. */
    suspend fun inStep(noteId: String): Boolean = inStep(noteId) {}

    private suspend fun inStep(noteId: String, then: (NoteBook) -> Unit): Boolean = locks.getOrPut(noteId) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            val note = state.value.notes[noteId] ?: return@withContext false
            // Without its folder there is nothing to agree with: it isn't made again behind the user's back.
            if (!File(folder(noteId), NOTE_FILE).isFile) return@withContext false
            val again = try {
                val step = book(noteId).look(note, state.value.cellsOf(noteId), now().toString(), { UUID.randomUUID().toString() })
                step.changes.forEach(::change)
                if (step.changes.isNotEmpty()) outside.merge(noteId, 1, Int::plus)
                val new = step.changes.flatMap { op -> when (op) { is Op.CreateCells -> op.rows.map { it.id }; is Op.PatchCell -> listOfNotNull(op.id.takeIf { "content" in op.fields }); else -> emptyList() } }
                if (new.isNotEmpty()) written.merge(noteId, new.toSet()) { a, b -> a + b }
                step.finish()
                if (step.said.isNotEmpty()) said.update { s -> s + (noteId to (s[noteId].orEmpty() + step.said).distinct()) }
                then(book(noteId))
                step.again
            } catch (_: IOException) {
                true // a file held open by another program (Windows): what is left is found again at the next look
            }
            save(noteId)
            again
        }
    }

    /** Puts what a cell's run made in the note's results/. Called once the run is the cell's last. */
    suspend fun keepResults(noteId: String, cellId: String, ranAt: String, files: List<NoteBook.Result>) {
        inStep(noteId) { it.keep(noteId, cellId, ranAt, files) }
        // Only the last run's own files are needed from now on.
        val last = state.value.cells[cellId]?.lastRun?.outputs?.dir?.substringAfterLast('/')
        withContext(Dispatchers.IO) { for (old in File(part(noteId), "runs/$cellId").listFiles().orEmpty()) if (old.name != last) old.deleteRecursively() }
    }

    /** Whether the file at [path] in the note's folder is one the app put there. */
    fun ours(noteId: String, path: String) = book(noteId).kept(noteId, path)

    /** A folder of that name in [parent] that isn't there yet, or is [own], for which only the case of a letter is to change. */
    private fun free(parent: File, name: String, own: File? = null): File {
        val base = name(name, parent)
        return generateSequence(1) { it + 1 }.map { File(parent, if (it == 1) base else "$base $it") }.first { (!it.exists() || it.sameAs(own)) && it.name.lowercase() !in TAKEN }
    }
    private fun File.sameAs(other: File?) = other != null && runCatching { Files.isSameFile(toPath(), other.toPath()) }.getOrDefault(false)

    private fun moveFolder(from: File, to: File): Boolean =
        if (to.sameAs(from)) from.renameTo(to) else try { Files.move(from.toPath(), to.toPath()); true } catch (_: IOException) { false }

    /** Where a note's folder goes: in that of [parent], the note it is under, or else in the project's. */
    private fun home(project: String?, parent: String?): File = if (parent != null) folder(parent) else if (project == null) root else File(root, project)

    /** A new note, with its folder: a sub-note when it has a [parent]. Its id. */
    suspend fun create(title: String, project: String? = null, id: String = UUID.randomUUID().toString(), parent: String? = null): String = finding.withLock {
        withContext(Dispatchers.IO) {
            val up = parent?.let { state.value.notes[it] }
            val dir = free(home(project, up?.id), title)
            val note = Note(id = id, userId = ME, projectId = if (up != null) up.projectId else project, parentId = up?.id, title = title.trim(), createdAt = now().toString(), updatedAt = now().toString())
            // What was known of a folder it had before says nothing of this one.
            away.remove(id); part(id).deleteRecursively()
            for (d in listOf(CELLS_DIR, DATA_DIR, RESULTS_DIR)) File(dir, d).mkdirs()
            File(dir, NOTE_FILE).writeText(NoteBook.textOf(note))
            places[note.id] = dir.relativeTo(root).invariantSeparatorsPath
            state.update { d -> d.copy(notes = d.notes + (note.id to note)) }
            note.id
        }
    }.also { inStep(it) }

    /** A new attempt of a note, which tries one [change]: a note beside it with its text and its code. Its id. */
    suspend fun attempt(from: String, change: String): String {
        val ops = state.value.attempt(from, change, now().toString()) { UUID.randomUUID().toString() }
        val new = (ops.firstOrNull() as? Op.CreateNote)?.note ?: throw app.pervestiga.core.FriendlyException("This note is no longer here.")
        create(new.title, new.projectId, new.id, new.parentId)
        state.update { d -> d.copy(notes = d.notes + (new.id to d.notes.getValue(new.id).copy(notes = new.notes, derivedFrom = new.derivedFrom))) }
        ops.drop(1).forEach(::change)
        // The files its code imports and reads come with it.
        val left = still(listOf(from, new.id).sorted()) { withContext(Dispatchers.IO) { NoteBook.bring(folder(from), folder(new.id), subFolders(from)) } }
        left.forEach { say(new.id, it) }
        inStep(new.id)
        return new.id
    }

    suspend fun createProject(name: String): String = finding.withLock {
        withContext(Dispatchers.IO) {
            val dir = free(root, name).apply { if (!mkdirs()) throw IOException("The folder ${path} couldn’t be made.") }
            state.update { d -> d.copy(projects = (d.projects + Project(dir.name, dir.name)).sortedBy { it.name.lowercase() }) }
            dir.name
        }
    }

    /**
     * Gives the note's folder the note's title, in that of [parent], the note it is under, or in [project]'s. Its sub-notes
     * go with it. False when it can't be moved now (on Windows a folder a program is in stays where it is): the note goes
     * on under the name it had.
     */
    suspend fun place(noteId: String, project: String?, parent: String? = null): Boolean = finding.withLock { moved(noteId, project, parent) }
    suspend fun place(noteId: String): Boolean = finding.withLock { state.value.notes[noteId]?.let { moved(noteId, it.projectId, it.parentId) } ?: false }

    private suspend fun moved(noteId: String, project: String?, parent: String?): Boolean {
        val all = listOf(noteId) + under(noteId)
        return still(all.sorted()) {
            withContext(Dispatchers.IO) {
                val note = state.value.notes[noteId] ?: return@withContext false
                // Never into itself, nor into a note that has gone.
                if (parent != null && (parent in all || parent !in state.value.notes)) return@withContext false
                val from = folder(noteId)
                val home = home(project, parent)
                if (from.parentFile == home && named(from.name, note.title, home)) return@withContext true
                val to = free(home, note.title, from)
                if (!moveFolder(from, to)) return@withContext false
                val was = places.getValue(noteId)
                val now = to.relativeTo(root).invariantSeparatorsPath
                for ((id, path) in places) if (path == was || path.startsWith("$was/")) places[id] = now + path.removePrefix(was)
                val filed = if (parent != null) state.value.notes[parent]?.projectId else project
                state.update { d -> d.copy(notes = d.notes + all.mapNotNull { d.notes[it] }.associate { n -> n.id to if (n.id == noteId) n.copy(projectId = filed, parentId = parent) else n.copy(projectId = filed) }) }
                all.forEach(::save)
                true
            }
        }
    }

    /** With nothing written in the folders of these notes meanwhile. */
    private suspend fun <T> still(notes: List<String>, then: suspend () -> T): T =
        if (notes.isEmpty()) then() else locks.getOrPut(notes.first()) { Mutex() }.withLock { still(notes.drop(1), then) }

    /** Copies files into the note's data. The names they have there. */
    suspend fun bring(noteId: String, files: List<File>): List<String> = locks.getOrPut(noteId) { Mutex() }.withLock {
        withContext(Dispatchers.IO) {
            val data = File(folder(noteId), "data").apply { mkdirs() }
            files.map { from ->
                val to = generateSequence(1) { it + 1 }.map { File(data, if (it == 1) from.name else "${from.nameWithoutExtension} $it" + from.extension.let { e -> if (e.isEmpty()) "" else ".$e" }) }.first { !it.exists() }
                from.copyRecursively(to)
                to.name
            }
        }
    }

    /** Puts a note's cells in this order. */
    fun arrange(cells: List<String>) = state.update { d -> d.copy(cells = d.cells + cells.mapIndexedNotNull { i, id -> d.cells[id]?.let { id to it.copy(position = i) } }) }

    /** Whether the note's folder has its title's name. */
    fun inPlace(noteId: String): Boolean = state.value.notes[noteId]?.let { n -> folder(noteId).let { named(it.name, n.title, it.parentFile) } } ?: true

    /**
     * Takes a note's folder away with [trash]. What the app knows of it is kept, in case the user takes it back. Its
     * sub-notes stay, as notes of their own: nothing goes when one of them can't be moved out.
     */
    suspend fun remove(noteId: String, trash: (File) -> Boolean): Boolean {
        inStep(noteId)
        val note = state.value.notes[noteId] ?: return true
        for (sub in state.value.notes.values.filter { it.parentId == noteId }) if (!place(sub.id, note.projectId, null)) return false
        return finding.withLock { locks.getOrPut(noteId) { Mutex() }.withLock { withContext(Dispatchers.IO) { folder(noteId).let { !it.exists() || trash(it) } } } }.also { look() }
    }

    suspend fun removeProject(id: String, trash: (File) -> Boolean): Boolean {
        state.value.notes.values.filter { it.projectId == id }.forEach { inStep(it.id) }
        return finding.withLock { withContext(Dispatchers.IO) { File(root, id).let { !it.exists() || trash(it) } } }.also { look() }
    }

    /** Gives a project's folder another name. False when it can't be moved now. */
    suspend fun renameProject(id: String, name: String): Boolean = finding.withLock {
        withContext(Dispatchers.IO) {
            if (safeName(name, "Untitled") == id) return@withContext true
            val to = free(root, name, File(root, id))
            if (!moveFolder(File(root, id), to)) return@withContext false
            for ((note, path) in places) if (path.startsWith("$id/")) places[note] = to.name + path.removePrefix(id)
            state.update { d ->
                d.copy(
                    projects = d.projects.map { if (it.id == id) Project(to.name, to.name) else it }.sortedBy { it.name.lowercase() },
                    notes = d.notes.mapValues { (_, n) -> if (n.projectId == id) n.copy(projectId = to.name) else n },
                )
            }
            state.value.notes.values.filter { it.projectId == to.name }.forEach { save(it.id) }
            true
        }
    }

    /** Pins a note at the top of the list, or lets it go. */
    fun pin(noteId: String, on: Boolean) { change(Op.PatchNote(noteId, JsonObject(mapOf("pinned_at" to JsonPrimitive(if (on) now().toString() else null))))); save(noteId) }

    /** Changes the title, in the note and in its file. */
    fun rename(noteId: String, title: String) = change(Op.PatchNote(noteId, JsonObject(mapOf("title" to JsonPrimitive(title)))))

    companion object {
        /** Whose the notes are: there is no account on a computer, only whoever uses it. */
        const val ME = "me"
        /** In a note's folder, these are the note's own. */
        private val TAKEN = setOf(CELLS_DIR, DATA_DIR, RESULTS_DIR, KEPT_DIR)
        /** How long the path of a sub-note's folder may be. */
        private const val PATH = 180
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
