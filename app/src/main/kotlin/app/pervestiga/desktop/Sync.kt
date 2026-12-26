package app.pervestiga.desktop

import app.pervestiga.core.putInPlace
import app.pervestiga.core.Cell
import app.pervestiga.core.Changes
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.LastRun
import app.pervestiga.core.LocalData
import app.pervestiga.core.MEMORY_TITLE
import app.pervestiga.core.MIME
import app.pervestiga.core.Note
import app.pervestiga.core.NoteBook
import app.pervestiga.core.OUTPUTS_BUCKET
import app.pervestiga.core.Project
import app.pervestiga.core.cellsOf
import app.pervestiga.core.displayTitle
import app.pervestiga.core.outputDir
import app.pervestiga.core.outputPath
import app.pervestiga.core.outputPaths
import app.pervestiga.core.resultFiles
import app.pervestiga.core.safeName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import java.io.File
import java.io.IOException
import java.net.URLEncoder
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps the notes the user chose in their Pervestiga account too, the same on every device that has them. A note that
 * wasn't chosen is never sent. What goes: a note's text, its cells, and what their last runs printed and made. The files
 * in its data folder and its packages stay here.
 *
 * What both sides last had is kept for each note, so a change on either is told from one on the other (Merge.kt); where
 * the same text was changed on both, the other version is kept as a note of its own. Nothing is deleted because
 * something is missing: a folder that was taken away leaves the account as it is, and a note that was deleted in the
 * account stays here, no longer synced.
 */
class Sync(
    private val account: Account, private val library: Library, private val own: File, private val scope: CoroutineScope,
    /** Gives a note's folder its title's name, and with [move] puts it in a project's, or in that of the note it is under. False: not now. */
    private val place: suspend (noteId: String, project: String?, parent: String?, move: Boolean) -> Boolean,
) {
    sealed interface State {
        data object Synced : State
        data object Syncing : State
        /** It isn't in step now, and why; what was written goes once it can. */
        data class Waiting(val why: String) : State
    }

    /** [note] and [cells]: the account's rows as both last had them. [parent]: the note it was under on both. [gone]: it was deleted here, and the account is still to be told. */
    @Serializable private data class Kept(val account: String, val note: Note? = null, val cells: List<Cell> = emptyList(), val project: String? = null, val parent: String? = null, val gone: Boolean = false)
    /** [at]: up to when [account]'s changes were read. */
    @Serializable private data class Read(val all: Boolean = false, val account: String? = null, val at: String? = null)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    private val kept = ConcurrentHashMap<String, Kept>()
    @Volatile private var read = Read()
    private val states = MutableStateFlow<Map<String, State>>(emptyMap())
    /** The notes that sync, and how each is. */
    val notes: StateFlow<Map<String, State>> = states
    private val every = MutableStateFlow(false)
    /** Every note on this computer syncs, the ones still to come too. */
    val all: StateFlow<Boolean> = every

    /** The window is in front: changes from other devices are wanted soon. */
    @Volatile var near = true; set(v) { if (v && !field) wake(true); field = v }

    private val one = Mutex()
    private val wanted = Channel<Unit>(Channel.CONFLATED)
    /** The account is to be asked too, not only told. */
    @Volatile private var ask = true
    private val again = ConcurrentHashMap.newKeySet<String>()
    private var going: Job? = null

    private fun file(id: String) = File(own, "$id.json")
    private fun write(f: File, text: String) {
        own.mkdirs()
        val part = File.createTempFile("saving", null, own).apply { writeText(text) }
        putInPlace(part, f)
    }
    private fun keep(id: String, k: Kept) { kept[id] = k; write(file(id), json.encodeToString(Kept.serializer(), k)) }
    private fun drop(id: String) { kept -= id; again -= id; file(id).delete(); states.update { it - id } }
    private fun remember(r: Read) { read = r; every.value = r.all; write(File(own, "read.json"), json.encodeToString(Read.serializer(), r)) }
    private fun now(id: String, s: State) = states.update { if (kept[id]?.gone == false) it + (id to s) else it - id }

    /** Reads what synced when the app was last open, and goes on from there for as long as it is. */
    fun begin() {
        for (f in own.listFiles().orEmpty()) if (f.extension == "json" && f.name != "read.json") runCatching { kept[f.nameWithoutExtension] = json.decodeFromString(Kept.serializer(), f.readText()) }
        read = runCatching { json.decodeFromString(Read.serializer(), File(own, "read.json").readText()) }.getOrDefault(Read())
        every.value = read.all
        kept.keys.forEach { now(it, State.Syncing) }
        going = scope.launch {
            launch { library.data.collect { if (kept.isNotEmpty() || read.all) wanted.trySend(Unit) } }
            launch { account.who.collect { wake(true) } }
            var failed = 0
            while (true) {
                val well = round()
                failed = if (well) 0 else minOf(failed + 1, 5)
                val rest = if (failed > 0) 15_000L * failed else if (near) 60_000L else 600_000L
                if (withTimeoutOrNull(rest) { wanted.receive() } == null) ask = true
                // A short rest, so that a note isn't sent for every letter.
                else delay(2_500)
            }
        }
    }

    private fun wake(asking: Boolean = false) { if (asking) ask = true; wanted.trySend(Unit) }
    /** Asks the account now, and sends what waits. */
    suspend fun look(): Boolean { ask = true; return round() }

    /** The app closes: what was written goes first, if it can go quickly. */
    suspend fun end() {
        going?.cancel()
        withTimeoutOrNull(4_000) { ask = false; round() }
    }

    // ---------------------------------------------------------------- what the user chooses

    fun on(ids: Collection<String>) {
        val who = account.who.value ?: return
        for (id in ids) if (kept[id]?.gone != false) { keep(id, Kept(who.id)); again += id; now(id, State.Syncing) }
        wake()
    }
    /** Has a note in the account as it is now; it syncs from then on. Fails when it can't. */
    suspend fun send(id: String) {
        if (account.who.value == null) throw NotSignedIn()
        on(listOf(id))
        look()
        (states.value[id] as? State.Waiting)?.let { throw FriendlyException("${it.why.trimEnd('.')}.") }
    }
    fun everything(yes: Boolean) { remember(read.copy(all = yes)); wake() }

    /** Stops syncing a note. The one here stays; the one in the account goes to Recently deleted when the user asked for that. */
    suspend fun off(id: String, delete: Boolean) = one.withLock {
        val k = kept[id] ?: return@withLock
        if (delete && k.note != null) forget(id)
        if (read.all) remember(read.copy(all = false))
        drop(id)
    }

    /** The user deleted these notes here: the ones in the account go to Recently deleted, now or when there is a connection. */
    fun deleted(ids: Collection<String>) {
        for (id in ids) kept[id]?.let { if (it.note == null) drop(id) else { keep(id, it.copy(gone = true)); now(id, State.Syncing) } }
        wake()
    }
    private suspend fun forget(id: String) { rows("PATCH", "notes?id=eq.$id", buildJsonObject { put("deleted_at", Instant.now().toString()) }) }

    /** A note of the account's that isn't on this computer. */
    data class There(val id: String, val title: String, val project: String?)

    suspend fun there(): List<There> {
        val here = library.data.value.notes.keys
        val projects = projects().associate { it.id to it.name }
        return notes(rows("GET", "notes?select=id,user_id,title,created_at,updated_at,parent_id,project_id&deleted_at=is.null&order=updated_at.desc"))
            .filter { it.id !in here && !(it.parentId != null && it.title == MEMORY_TITLE) }.map { There(it.id, displayTitle(it.title), projects[it.projectId]) }.sortedWith(compareBy(nullsLast()) { it.project })
    }

    /** Brings a note of the account's here. It syncs from then on. */
    suspend fun bring(id: String) {
        val who = account.who.value ?: throw NotSignedIn()
        if (id in library.data.value.notes) return on(listOf(id))
        one.withLock {
            val n = notes(rows("GET", "notes?id=eq.$id")).firstOrNull() ?: throw FriendlyException("This note is no longer in the cloud.")
            val project = projects().firstOrNull { it.id == n.projectId }?.let { folder(it.name) }
            val parent = n.parentId?.takeIf { it in library.data.value.notes }
            library.create(n.title, project, id, parent)
            keep(id, Kept(who.id, project = project, parent = parent))
            now(id, State.Syncing)
            try { step(id); now(id, State.Synced) } catch (e: CancellationException) { throw e } catch (e: Exception) { again += id; wake(); throw e }
        }
    }

    // ---------------------------------------------------------------- the account's rows

    private suspend fun rows(method: String, path: String, body: JsonElement? = null): String =
        account.rows(method, "/rest/v1/$path", body, if (method == "GET") emptyMap() else mapOf("prefer" to "return=representation"))
    private fun notes(text: String) = json.decodeFromString(ListSerializer(Note.serializer()), text)
    private fun cells(text: String) = json.decodeFromString(ListSerializer(Cell.serializer()), text)
    private fun url(s: String) = URLEncoder.encode(s, "UTF-8")

    private var known: List<Project>? = null
    private suspend fun projects(): List<Project> = known ?: json.decodeFromString(ListSerializer(Project.serializer()), rows("GET", "projects?select=id,name&order=name")).also { known = it }
    /** The folder a project of that name has here; it is made when there is none. */
    private suspend fun folder(name: String): String = safeName(name, "Untitled").let { f -> library.data.value.projects.firstOrNull { it.id.equals(f, ignoreCase = true) }?.id ?: library.createProject(name) }
    private suspend fun projectOf(folder: String): String {
        projects().firstOrNull { safeName(it.name, "Untitled").equals(folder, ignoreCase = true) }?.let { return it.id }
        val id = UUID.randomUUID().toString()
        rows("POST", "projects", buildJsonObject { put("id", id); put("name", folder) })
        known = null
        return id
    }

    // ---------------------------------------------------------------- keeping in step

    /** The note this one is under, as the account can have it: when that one is there too. */
    private fun told(n: Note, who: String): String? = n.parentId?.takeIf { p -> kept[p]?.let { it.note != null && !it.gone && it.account == who } == true }

    /** The note this one is a new attempt of, while the account has yet to be told. */
    private fun from(n: Note, was: Note?, who: String): String? = n.derivedFrom?.takeIf { p -> p != was?.derivedFrom && kept[p]?.let { it.note != null && !it.gone && it.account == who } == true }

    /** Whether something here is still to go to the account, or a sub-note of the account's is still to go in its note's folder, which came later. */
    private fun ahead(d: LocalData, id: String): Boolean {
        val k = kept[id] ?: return false
        if (k.gone) return true
        val n = d.notes[id] ?: return false
        val was = k.note ?: return true
        val cells = d.cellsOf(id)
        val before = k.cells.associateBy { it.id }
        return !same(n, was) || n.projectId != k.project || told(n, k.account) != k.parent || from(n, was, k.account) != null || (n.parentId == null && k.parent == null && was.parentId in d.notes) || cells.size != before.size || cells.any { c -> before[c.id]?.let { !same(c, it) || c.position != it.position } ?: true }
    }

    /** One look at everything that syncs. False: something didn't work, and is tried again. */
    private suspend fun round(): Boolean = one.withLock {
        val who = account.who.value
        if (read.all && who != null) for (id in library.data.value.notes.keys) if (!kept.containsKey(id)) { keep(id, Kept(who.id)); again += id }
        if (kept.isEmpty()) return true
        if (who == null) { kept.keys.forEach { now(it, State.Waiting("Sign in to save to cloud")) }; return true }
        val mine = kept.filterValues { it.account == who.id }.keys
        (kept.keys - mine).forEach { now(it, State.Waiting("In another account’s cloud")) }
        if (mine.isEmpty()) return true
        val asking = ask
        var todo = mine.filter { it in again || ahead(library.data.value, it) }
        if (!asking && todo.isEmpty()) return true
        known = null
        try {
            var next = read
            if (asking) {
                val since = read.at.takeIf { read.account == who.id }
                val c = json.decodeFromString(Changes.serializer(), account.rows("POST", "/rest/v1/rpc/sync_changes", buildJsonObject { put("since", since ?: Instant.now().plusSeconds(86_400).toString()) }))
                val changed = if (since == null || !c.complete) mine else {
                    val gone = c.deleted.mapTo(HashSet()) { it.id }
                    // Its own changes come back to it: only what isn't as both last had it is news.
                    val news = c.notes.filter { n -> kept[n.id]?.note.let { it?.updatedAt != n.updatedAt || it.deletedAt != n.deletedAt || it.projectId != n.projectId || it.parentId != n.parentId } }.map { it.id } +
                        c.cells.filter { s -> kept[s.noteId]?.cells?.firstOrNull { it.id == s.id }?.updatedAt != s.updatedAt }.map { it.noteId }
                    mine.filter { id -> id in news || id in gone || kept[id]?.cells.orEmpty().any { it.id in gone } }
                }
                todo = (todo + changed).distinct()
                next = read.copy(account = who.id, at = c.at)
            }
            var well = true
            // A note before its sub-notes: the account must have it first.
            for (id in todo.sortedBy { library.data.value.let { d -> generateSequence(d.notes[it]?.parentId) { p -> d.notes[p]?.parentId }.take(50).count() } }) {
                now(id, State.Syncing)
                try { step(id); again -= id; now(id, State.Synced) } catch (e: CancellationException) { throw e } catch (e: IOException) { throw e } catch (e: Exception) {
                    well = false; again += id
                    now(id, State.Waiting(why(e)))
                }
            }
            // Asked again from the same time on if something that came couldn't be taken in.
            if (well && next != read) remember(next)
            if (well) ask = false
            mine.filter { it !in again && states.value[it] !is State.Synced }.forEach { now(it, State.Synced) }
            well
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            again += todo
            val why = why(e)
            mine.forEach { now(it, State.Waiting(why)) }
            false
        }
    }

    private fun why(e: Exception): String = when {
        e is Refused && e.code == "23514" -> "This note is too large for the cloud"
        e is IOException -> "Saves when online"
        else -> said(e, "save").trimEnd('.')
    }

    /** Someone else changed the row between our reading and our writing it. */
    private class Moved : Exception()

    private suspend fun step(id: String) {
        repeat(4) {
            try { return once(id) } catch (_: Moved) { delay(200) }
        }
        throw FriendlyException("Being changed on another device. It saves in a moment")
    }

    private suspend fun once(id: String) {
        var k = kept[id] ?: return
        if (k.gone) { forget(id); drop(id); return }
        library.inStep(id)
        // Its folder was taken away outside the app: the account keeps its note.
        if (id !in library.data.value.notes) return
        val who = k.account

        val found = notes(rows("GET", "notes?id=eq.$id")).firstOrNull()
        if (found == null || found.deletedAt != null) {
            if (k.note != null) {
                drop(id)
                if (read.all) remember(read.copy(all = false))
                library.said.update { it + (id to (it[id].orEmpty() + "This note was deleted from the cloud. It is still on this computer.")) }
                return
            }
            if (found != null) rows("PATCH", "notes?id=eq.$id", buildJsonObject { put("deleted_at", JsonNull) }) // chosen again
        }
        if (found != null) k = takeIn(id, k, found, cells(rows("GET", "cells?note_id=eq.$id&order=position,created_at,id&limit=1000")).also { if (it.size == 1000) throw FriendlyException("This note has too many cells for the cloud") })
        send(id, k, who)
    }

    /** The account's changes go into the note here, with the files its runs made. */
    private suspend fun takeIn(id: String, k: Kept, there: Note, cells: List<Cell>): Kept {
        val both = Both(k.note, k.cells, k.project)
        // What the runs made is brought first, so that a note never shows a run without it.
        val brought = HashMap<String, LastRun>()
        suspend fun bring(cellId: String, r: LastRun) { if (cellId !in brought) brought[cellId] = here(id, cellId, r) }
        library.data.value.let { d -> d.notes[id]?.let { merge(both, there, cells, it, d.cellsOf(id)) { "" } } }?.runs?.forEach { (c, r) -> bring(c, r) }

        lateinit var m: Merged
        var had = emptySet<String>()
        while (true) {
            var missing: Pair<String, LastRun>? = null
            library.alter { d ->
                missing = null
                val n = d.notes[id] ?: return@alter d
                had = d.cellsOf(id).mapTo(HashSet()) { it.id }
                m = merge(both, there, cells, n, d.cellsOf(id)) { UUID.randomUUID().toString() }
                m.runs.entries.firstOrNull { brought[it.key]?.ranAt != it.value.ranAt }?.let { missing = it.toPair(); return@alter d }
                d.copy(notes = d.notes + (id to m.note), cells = d.cells.filterValues { it.noteId != id } + m.cells.map { c -> if (c.id in m.runs) c.copy(lastRun = brought.getValue(c.id)) else c }.associateBy { it.id })
            }
            val x = missing ?: break
            brought -= x.first
            bring(x.first, x.second)
        }
        if (id !in library.data.value.notes) return k
        if (m.clash) copy(k.account, there, cells)

        // Where it is filed: a folder that is in use is moved another time.
        val project = there.projectId?.let { p -> projects().firstOrNull { it.id == p } }?.let { folder(it.name) }
        val now = library.data.value.notes[id]
        val under = there.parentId?.takeIf { it in library.data.value.notes }
        // A sub-note is in its note's folder, whatever that one's project.
        val elsewhere = under != now?.parentId || (under == null && project != now?.projectId)
        val moves = elsewhere && (if (k.note == null) now?.parentId == null && now?.projectId == null else now?.parentId == k.parent && now?.projectId == k.project)
        val stays = moves && !place(id, project, under, true)
        if (stays) again += id
        val base = Kept(k.account, there, cells, if (stays) k.project else project,
            // The note it was under has gone from here: the account is still to be told.
            if (stays || (under == null && there.parentId == k.parent)) k.parent else under)
        keep(id, base)
        library.inStep(id)
        for ((c, _) in m.runs) results(id, c, brought.getValue(c))
        // A cell that was brought back is a new one: what it made is put there again.
        for (c in m.cells) if (c.id !in had && c.id !in m.runs) c.lastRun?.let { results(id, c.id, it) }
        place(id, null, null, false)
        return base
    }

    /** A run of the account's, with what it made now on this computer. */
    private suspend fun here(noteId: String, cellId: String, r: LastRun): LastRun {
        val o = r.outputs ?: return r
        val dir = library.run(noteId, cellId, UUID.randomUUID().toString())
        try { for (p in outputPaths(o)) account.download("$OUTPUTS_BUCKET/$p", File(dir, p.substringAfterLast('/'))) }
        catch (e: Refused) { if (e.status !in 400..404) throw e; return r.copy(outputs = null) } // no longer there: the text is
        return r.copy(outputs = o.copy(dir = "$cellId/${dir.name}"))
    }
    private suspend fun results(noteId: String, cellId: String, r: LastRun) {
        if (library.data.value.cells[cellId]?.lastRun?.ranAt != r.ranAt) return
        library.keepResults(noteId, cellId, r.ranAt, r.outputs?.let { o -> resultFiles(o.items, here = false).map { (name, file) -> NoteBook.Result(name, File(library.made(noteId, o.dir), file)) } }.orEmpty())
    }

    /** The other version of a text that was written in both places, as a note of its own. It syncs too: every device has both. */
    private suspend fun copy(who: String, there: Note, cells: List<Cell>) {
        val project = there.projectId?.let { p -> projects().firstOrNull { it.id == p } }?.let { folder(it.name) }
        val title = "${displayTitle(there.title).take(180)} (Conflicted copy)"
        val id = library.create(title, project, parent = library.data.value.notes[there.id]?.parentId)
        val made = cells.map { c -> UUID.randomUUID().toString().let { new -> c.copy(id = new, noteId = id, userId = Library.ME, lastRun = c.lastRun?.let { here(id, new, it) }) } }
        library.alter { d -> d.copy(notes = d.notes + (id to d.notes.getValue(id).copy(notes = there.notes, outcome = there.outcome)), cells = d.cells + made.associateBy { it.id }) }
        library.inStep(id)
        made.forEach { c -> c.lastRun?.let { results(id, c.id, it) } }
        keep(id, Kept(who)); again += id; now(id, State.Syncing); wake()
        library.said.update { it + (there.id to (it[there.id].orEmpty() + "This note was also changed on another device. That version is in “$title”.")) }
    }

    /** What is new here goes to the account. */
    private suspend fun send(id: String, from: Kept, who: String) {
        var k = from
        val d = library.data.value
        val n = d.notes[id] ?: return
        val was = k.note
        val filed = if (n.projectId == k.project) null else JsonPrimitive(n.projectId?.let { projectOf(it) })
        val up = told(n, who)
        if (was == null) {
            val new = try {
                notes(rows("POST", "notes", buildJsonObject { put("id", id); put("title", n.title); put("notes", n.notes); put("outcome", n.outcome); put("project_id", n.projectId?.let { projectOf(it) }); if (up != null) put("parent_id", up); from(n, null, who)?.let { put("derived_from", it) } }))
            } catch (e: Refused) { throw if (e.code == "23505") FriendlyException("This note is in another Pervestiga account") else e }
            k = k.copy(note = new.first(), project = n.projectId, parent = up)
            keep(id, k)
        } else if (!same(n, was) || filed != null || up != k.parent || from(n, was, who) != null) {
            k = k.copy(note = changed("notes", id, was.updatedAt, buildJsonObject {
                if (n.title != was.title) put("title", n.title)
                if (n.notes != was.notes) put("notes", n.notes)
                if (n.outcome != was.outcome) put("outcome", n.outcome)
                if (filed != null) put("project_id", filed)
                if (up != k.parent) put("parent_id", up)
                from(n, was, who)?.let { put("derived_from", it) }
            }, ::notes), project = n.projectId, parent = up)
            keep(id, k)
        }

        val before = k.cells.associateBy { it.id }
        val here = d.cellsOf(id)
        for (c in here) {
            val b = before[c.id]
            if (b != null && same(c, b) && c.position == b.position) continue
            val run = if (c.lastRun?.ranAt == b?.lastRun?.ranAt) null else c.lastRun?.let { json.encodeToJsonElement(LastRun.serializer(), sent(id, who, c.id, it)) } ?: JsonNull
            val now = if (b == null) cells(rows("POST", "cells", JsonArray(listOf(buildJsonObject {
                put("id", c.id); put("note_id", id); put("position", c.position); put("filename", c.filename); put("language", c.language); put("content", c.content)
                put("note_before", c.noteBefore); put("note_after", c.noteAfter); put("last_run", run ?: JsonNull)
            })))).first() else changed("cells", c.id, b.updatedAt, buildJsonObject {
                if (c.position != b.position) put("position", c.position)
                if (c.filename != b.filename) put("filename", c.filename)
                if (c.language != b.language) put("language", c.language)
                if (c.content != b.content) put("content", c.content)
                if (c.noteBefore != b.noteBefore) put("note_before", c.noteBefore)
                if (c.noteAfter != b.noteAfter) put("note_after", c.noteAfter)
                if (run != null) put("last_run", run)
            }, ::cells)
            k = k.copy(cells = k.cells.filterNot { it.id == c.id } + now)
            keep(id, k)
            if (run != null) unneeded(b)
        }
        val left = here.mapTo(HashSet()) { it.id }
        for (b in k.cells.filter { it.id !in left }) {
            rows("DELETE", "cells?id=eq.${b.id}")
            k = k.copy(cells = k.cells - b)
            keep(id, k)
            unneeded(b)
        }
    }

    private suspend fun <T> changed(table: String, id: String, seen: String, fields: JsonObject, of: (String) -> List<T>): T =
        of(rows("PATCH", "$table?id=eq.$id&updated_at=eq.${url(seen)}", fields)).firstOrNull() ?: throw Moved()

    /** A run as the account keeps it, once its files are there. */
    private suspend fun sent(noteId: String, who: String, cellId: String, r: LastRun): LastRun {
        val run = if (r.where == "server") r else r.copy(where = "browser") // the word every version has for "on the device"
        val o = r.outputs ?: return run
        val from = library.made(noteId, o.dir)
        val dir = outputDir(who, cellId, o.dir.substringAfterLast('/'))
        val names = o.items.flatMap { it.files.values }
        if (withContext(Dispatchers.IO) { names.any { !File(from, it).isFile } }) return run.copy(outputs = null)
        for (name in names) account.upload("$OUTPUTS_BUCKET/${outputPath(dir, name)}", File(from, name), MIME[name.substringAfterLast('.')] ?: "application/octet-stream")
        return run.copy(outputs = o.copy(dir = dir))
    }

    /** The files of a run that isn't a cell's last any more. */
    private suspend fun unneeded(b: Cell?) {
        val o = b?.lastRun?.outputs ?: return
        try { account.rows("DELETE", "/storage/v1/object/$OUTPUTS_BUCKET", buildJsonObject { putJsonArray("prefixes") { outputPaths(o).forEach { add(it) } } }) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }
}
