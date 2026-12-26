package app.pervestiga.ui

import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.Note
import app.pervestiga.core.Project
import app.pervestiga.core.displayTitle
import app.pervestiga.core.index
import app.pervestiga.core.liveNotes
import app.pervestiga.core.parentCandidates
import app.pervestiga.core.search
import app.pervestiga.core.searchHit
import app.pervestiga.core.searchTerms
import app.pervestiga.desktop.Release
import app.pervestiga.desktop.Updates

private sealed interface Asked {
    data object NewProject : Asked
    data class Rename(val note: Note) : Asked
    data class RenameProject(val project: Project) : Asked
    data class Delete(val note: Note) : Asked
    data class DeleteProject(val project: Project, val notes: Int) : Asked
}

/** The list while it is folded: its place stays, with what is at its top. */
@Composable
fun FoldedSidebar(desk: Desk) {
    val data by desk.library.data.collectAsState()
    Row(Modifier.fillMaxHeight().background(t.shell)) {
        Column(Modifier.width(44.dp).fillMaxHeight().padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PaneBtn("Show notes", Pane.Left) { desk.set { it.copy(list = true) } }
            IconBtn(Icons.Search, "Search notes  Ctrl Shift F", desk::find)
            IconBtn(Icons.Plus, "New note  Ctrl N", { desk.newNote(desk.page?.let { data.notes[it.id]?.projectId }) })
            IconBtn(Icons.Map, "Map  Ctrl Shift G", { desk.show(Desk.Over.Map()) }, tint = if (desk.over is Desk.Over.Map) t.fg else null)
            IconBtn(Icons.Image, "Figures", { desk.show(Desk.Over.Figures) }, tint = if (desk.over == Desk.Over.Figures) t.fg else null)
            IconBtn(Icons.Database, "Data", { desk.show(Desk.Over.Data) }, tint = if (desk.over == Desk.Over.Data) t.fg else null)
            IconBtn(Icons.Cube, "Models", { desk.show(Desk.Over.Models) }, tint = if (desk.over == Desk.Over.Models) t.fg else null)
            Spacer(Modifier.weight(1f))
            Update(desk) { said, does, act -> if (does != null) IconBtn(Icons.Download, "$said. $does", act) }
            SettingsMenu(desk)
        }
        Box(Modifier.width(1.dp).fillMaxHeight().background(t.line))
    }
}

/** The notes as they lie in the folder: those in no project, then each project with its own. */
@Composable
fun Sidebar(desk: Desk, find: FocusRequester, modifier: Modifier = Modifier) {
    val data by desk.library.data.collectAsState()
    val going by desk.bench.cells.going.collectAsState()
    var query by remember { mutableStateOf("") }
    var asked by remember { mutableStateOf<Asked?>(null) }
    val terms = searchTerms(query)
    val running = remember(going, data.cells) { going.keys.mapNotNullTo(HashSet()) { data.cells[it]?.noteId } }

    val who by desk.bench.account.who.collectAsState()
    LaunchedEffect(who?.id) { while (true) { desk.lookWithMe(); if (who == null) break; delay(5 * 60_000L) } }
    LaunchedEffect(desk.finding) { if (desk.finding) { runCatching { find.requestFocus() }; desk.finding = false } }
    Column(modifier.fillMaxHeight().background(t.shell)) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Logo(height = 15.dp)
            Spacer(Modifier.weight(1f))
            SettingsMenu(desk)
            PaneBtn("Hide notes", Pane.Left) { desk.set { it.copy(list = false) } }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(32.dp).background(t.bg, CutSm).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BjIcon(Icons.Search, tint = t.faint, size = 15.dp)
            BasicTextField(
                query, { query = it }, Modifier.weight(1f).focusRequester(find).semantics { contentDescription = "Search notes" }, singleLine = true,
                textStyle = Type.sm.copy(color = t.fg), cursorBrush = SolidColor(t.fg),
                decorationBox = { inner -> Box(contentAlignment = Alignment.CenterStart) { if (query.isEmpty()) Text("Search", style = Type.sm, color = t.faint); inner() } },
            )
            if (query.isNotEmpty()) IconBtn(Icons.X, "Clear", { query = "" }, size = 22.dp)
        }
        Column(Modifier.padding(top = 8.dp)) {
            Place(Icons.Map, "Map", "Ctrl Shift G", desk.over is Desk.Over.Map) { desk.show(Desk.Over.Map()) }
            Place(Icons.Image, "Figures", null, desk.over == Desk.Over.Figures) { desk.show(Desk.Over.Figures) }
            Place(Icons.Database, "Data", null, desk.over == Desk.Over.Data) { desk.show(Desk.Over.Data) }
            Place(Icons.Cube, "Models", null, desk.over == Desk.Over.Models) { desk.show(Desk.Over.Models) }
        }
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 10.dp).height(28.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (terms.isEmpty()) "Notes" else "Found", Modifier.weight(1f), style = Type.xs.copy(fontWeight = FontWeight.Medium), color = t.faint)
            IconBtn(Icons.Upload, "Import scripts and notebooks", { desk.import(desk.page?.let { data.notes[it.id]?.projectId }) })
            IconBtn(Icons.Folder, "New project", { asked = Asked.NewProject })
            IconBtn(Icons.Plus, "New note  Ctrl N", { desk.newNote(desk.page?.let { data.notes[it.id]?.projectId }) })
        }

        if (terms.isNotEmpty()) {
            val found = remember(data, query) { data.search(terms, null, false, null) }
            LazyColumn(Modifier.weight(1f)) {
                items(found, key = { it.id }) { n ->
                    val hit = remember(data, query, n.id) { data.searchHit(n.id, terms) }
                    Entry(displayTitle(n.title), n.id == desk.page?.id && desk.over == null, { desk.open(n.id) }, under = hit?.line)
                }
                if (found.isEmpty()) item { Muted("No note has that.", Modifier.padding(16.dp), color = t.faint) }
            }
        } else {
            val folds = desk.settings.folded
            // Each note with its sub-notes below it, a step further in.
            val byProject = remember(data.notes, folds) {
                val all = data.liveNotes().sortedWith(compareBy<Note> { it.pinnedAt == null }.thenBy(String.CASE_INSENSITIVE_ORDER) { displayTitle(it.title) })
                val under = all.groupBy { n -> n.parentId?.takeIf { it in data.notes } }
                fun lines(n: Note, depth: Int, room: Boolean): List<Listed> = under[n.id].orEmpty().let { subs -> listOf(Listed(n, depth, subs.isNotEmpty(), room)) + if (n.id in folds) emptyList() else subs.flatMap { lines(it, depth + 1, true) } }
                under[null].orEmpty().groupBy { it.projectId }.mapValues { (project, notes) -> notes.any { it.id in under }.let { room -> notes.flatMap { lines(it, if (project == null) 0 else 1, room) } } }
            }
            LazyColumn(Modifier.weight(1f).padding(bottom = 8.dp)) {
                items(byProject[null].orEmpty(), key = { it.note.id }) { NoteEntry(desk, it, it.note.id in running, data.projects) { a -> asked = a } }
                for (p in data.projects) {
                    val inside = byProject[p.id].orEmpty()
                    val folded = p.id in desk.settings.folded
                    item(key = "project ${p.id}") {
                        Entry(
                            p.name, false, { desk.set { it.copy(folded = if (folded) it.folded - p.id else it.folded + p.id) } }, folded = folded,
                            menu = { close ->
                                MenuRow("New note here", { close(); desk.newNote(p.id) })
                                MenuRow("Import here…", { close(); desk.import(p.id) })
                                MenuRow("Show folder", { close(); desk.reveal(java.io.File(desk.library.root, p.id)) })
                                MenuRow("Rename", { close(); asked = Asked.RenameProject(p) })
                                MenuRow("Delete", { close(); asked = Asked.DeleteProject(p, data.notes.values.count { it.projectId == p.id }) }, color = t.fail)
                            },
                        )
                    }
                    if (!folded) items(inside, key = { it.note.id }) { NoteEntry(desk, it, it.note.id in running, data.projects) { a -> asked = a } }
                }
                if (data.notes.isEmpty() && data.projects.isEmpty()) item { Muted("No notes yet.", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), color = t.faint) }
                val (invited, shared) = desk.withMe.partition { it.pending }
                if (invited.isNotEmpty()) item(key = "invited") { Heading("Invitations") }
                items(invited, key = { "invited ${it.noteId}" }) { s ->
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, bottom = 8.dp)) {
                        Text("${by(s)} shared “${s.title.ifBlank { "Untitled" }}”", Modifier.plainClick { openOutside(desk.bench.shares.link(s)) }, style = Type.sm, color = t.fg)
                        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) { TextBtn("Accept", { desk.respond(s, true) }, strong = true); TextBtn("Decline", { desk.respond(s, false) }) }
                    }
                }
                if (shared.isNotEmpty()) item(key = "shared") { Heading("Shared with me") }
                items(shared, key = { "shared ${it.noteId}" }) { s -> Entry(s.title.ifBlank { "Untitled" }, false, { openOutside(desk.bench.shares.link(s)) }, under = by(s)) }
            }
        }
        Update(desk) { said, does, act ->
            Row(Modifier.fillMaxWidth().topLine(t.line).padding(start = 16.dp, end = 8.dp).height(40.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(said, Modifier.weight(1f), style = Type.xs, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (does != null) TextBtn(does, act, strong = true)
            }
        }
    }

    when (val a = asked) {
        null -> Unit
        is Asked.NewProject -> PromptDialog("Project name", "") { asked = null; if (!it.isNullOrBlank()) desk.newProject(it.trim()) }
        is Asked.Rename -> PromptDialog("Rename note", a.note.title) { asked = null; if (!it.isNullOrBlank()) desk.rename(a.note.id, it) }
        is Asked.RenameProject -> PromptDialog("Rename project", a.project.name) { asked = null; if (!it.isNullOrBlank()) desk.renameProject(a.project.id, it.trim()) }
        is Asked.Delete -> ConfirmDialog("Its folder goes to the ${desk.bench.computer.bin}, with its code, data and results." + (if (data.notes.values.any { it.parentId == a.note.id }) " Its sub-notes stay." else "") + if (a.note.id in desk.bench.sync.notes.value) " In the cloud it goes to Recently deleted." else "", "Delete “${displayTitle(a.note.title)}”?", "Delete") { asked = null; if (it) desk.delete(a.note.id) }
        is Asked.DeleteProject -> ConfirmDialog(
            "Its folder goes to the ${desk.bench.computer.bin}" + when (a.notes) { 0 -> "."; 1 -> ", with the note in it."; else -> ", with the ${a.notes} notes in it." } +
                if (data.notes.values.any { it.projectId == a.project.id && it.id in desk.bench.sync.notes.value }) " Those in the cloud go to Recently deleted there." else "",
            "Delete “${a.project.name}”?", "Delete",
        ) { asked = null; if (it) desk.deleteProject(a.project.id) }
    }
}

/** What shows all the notes at once. */
@Composable
private fun Heading(text: String) = Text(text, Modifier.padding(start = 16.dp, top = 14.dp, bottom = 6.dp), style = Type.xs.copy(fontWeight = FontWeight.Medium), color = t.faint)
private fun by(s: app.pervestiga.core.SharedWithMe) = s.author?.let { "@$it" } ?: "Someone"

@Composable
private fun Place(icon: androidx.compose.ui.graphics.vector.ImageVector, name: String, keys: String?, chosen: Boolean, onClick: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(28.dp).hoverable(source).background(if (chosen) t.line else if (over) t.tint else Color.Transparent, CutSm).plainClick(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BjIcon(icon, tint = if (chosen) t.fg else t.muted, size = 15.dp)
        Text(name, Modifier.weight(1f), style = Type.sm, color = if (chosen) t.fg else t.muted, maxLines = 1)
        if (keys != null && over) Text(keys, style = Type.xs, color = t.faint, maxLines = 1)
    }
}

/** A note in the list. [depth]: how far in it is. [room]: its name leaves room for the arrow of those beside it that have sub-notes. */
private class Listed(val note: Note, val depth: Int, val hasSubs: Boolean, val room: Boolean)

@Composable
private fun NoteEntry(desk: Desk, at: Listed, running: Boolean, projects: List<Project>, ask: (Asked) -> Unit) {
    val note = at.note
    var moving by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    var under by remember { mutableStateOf(false) }
    Entry(displayTitle(note.title), note.id == desk.page?.id && desk.over == null, { desk.open(note.id) }, depth = at.depth, room = at.room, running = running, fold = if (at.hasSubs) (note.id in desk.settings.folded) to { desk.set { it.copy(folded = if (note.id in it.folded) it.folded - note.id else it.folded + note.id) } } else null, pinned = note.pinnedAt != null, onMenuClosed = { moving = false; exporting = false; under = false }, menu = { close ->
        if (exporting) app.pervestiga.core.ExportFormat.entries.forEach { f -> MenuRow(f.label, { close(); desk.export(note.id, f) }) }
        else if (under) parentCandidates(note.id, desk.library.data.collectAsState().value.index()).filter { it.id != note.parentId }.sortedBy { displayTitle(it.title).lowercase() }
            .forEach { n -> MenuRow(displayTitle(n.title), { close(); desk.move(note.id, null, n.id) }) }
        else if (moving) {
            if (parentCandidates(note.id, desk.library.data.collectAsState().value.index()).any { it.id != note.parentId }) MenuRow("Under a note…", { under = true })
            if (note.projectId != null || note.parentId != null) MenuRow("No project", { close(); desk.move(note.id, null) })
            projects.filter { it.id != note.projectId || note.parentId != null }.forEach { p -> MenuRow(p.name, { close(); desk.move(note.id, p.id) }) }
        } else {
            MenuRow("New sub-note", { close(); desk.newNote(parent = note.id) })
            MenuRow("Map around it", { close(); desk.show(Desk.Over.Map(note.id)) })
            MenuRow("Show folder", { close(); desk.reveal(desk.library.folder(note.id)) })
            MenuRow(if (note.pinnedAt != null) "Unpin" else "Pin to top", { close(); desk.library.pin(note.id, note.pinnedAt == null) })
            if (note.id in desk.bench.sync.notes.collectAsState().value) MenuRow("Stop saving to cloud", { close(); desk.unsyncing = note.id }) else MenuRow("Save to cloud", { close(); desk.sync(note.id) })
            MenuRow("Rename", { close(); ask(Asked.Rename(note)) })
            if (projects.isNotEmpty() || note.parentId != null || desk.library.data.collectAsState().value.notes.size > 1) MenuRow("Move to…", { moving = true })
            MenuRow("Share…", { close(); desk.share(note.id) })
            MenuRow("Export…", { exporting = true })
            MenuRow("Save to GitHub…", { close(); desk.toGitHub = note.id })
            MenuRow("Delete", { close(); ask(Asked.Delete(note)) }, color = t.fail)
        }
    })
}

/** A line of the list. [folded]: a project's, open or not. [fold]: whether a note's sub-notes are folded, and what turns that round. [under]: what a search found in it. */
@Composable
private fun Entry(
    text: String, chosen: Boolean, onClick: () -> Unit, depth: Int = 0, folded: Boolean? = null, fold: Pair<Boolean, () -> Unit>? = null, room: Boolean = false, running: Boolean = false, pinned: Boolean = false, under: String? = null,
    onMenuClosed: () -> Unit = {}, menu: (@Composable androidx.compose.foundation.layout.ColumnScope.(close: () -> Unit) -> Unit)? = null,
) {
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    var open by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).height(if (under == null) 28.dp else 44.dp).hoverable(source)
            .background(if (chosen) t.line else if (over || open) t.tint else Color.Transparent, CutSm)
            .onMenu { if (menu != null) open = true }.plainClick(onClick = onClick).padding(start = (8 + 16 * depth).dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (folded != null) BjIcon(Icons.Chevron, Modifier.rotate(if (folded) 0f else 90f), tint = t.muted, size = 12.dp)
        if (fold == null && room) Spacer(Modifier.width(12.dp))
        if (fold != null) Box(Modifier.height(24.dp).width(12.dp).plainClick(onClick = fold.second).semantics { contentDescription = if (fold.first) "Show sub-notes" else "Hide sub-notes" }, contentAlignment = Alignment.Center) {
            BjIcon(Icons.Chevron, Modifier.rotate(if (fold.first) 0f else 90f), tint = t.faint, size = 12.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(text, style = Type.sm.copy(fontWeight = if (folded != null) FontWeight.Medium else null), color = if (chosen || folded != null) t.fg else t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (under != null) Text(under, style = Type.xs, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (running) Busy(t.run, 14.dp)
        if (menu != null) Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            if (over || open || chosen) IconBtn(Icons.More, "More", { open = true }, size = 24.dp)
            else if (pinned) BjIcon(Icons.Pin, tint = t.faint, size = 13.dp)
            Menu(open, { open = false; onMenuClosed() }) { menu { open = false; onMenuClosed() } }
        }
    }
}

@Composable
private fun SettingsMenu(desk: Desk) {
    var keys by remember { mutableStateOf(false) }
    var usage by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var open by remember { mutableStateOf(false) }
    Box {
        IconBtn(Icons.Settings, "Settings", { open = true })
        Menu(open, { open = false }) {
            Text("Theme", Modifier.padding(start = 14.dp, top = 6.dp, bottom = 4.dp), style = Type.xs, color = t.faint)
            ThemeChoice.entries.forEach { c -> MenuRow(c.label, { open = false; desk.set { it.copy(theme = c.name) } }, chosen = ThemePref.current.value == c) }
            Box(Modifier.padding(vertical = 6.dp).width(200.dp).height(1.dp).background(t.line))
            val who by desk.bench.account.who.collectAsState()
            Text(who?.let { it.name ?: it.email } ?: "Pervestiga cloud", Modifier.padding(start = 14.dp, top = 6.dp, bottom = 4.dp), style = Type.xs, color = t.faint)
            if (who == null) {
                MenuRow("Sign up", { open = false; desk.withAccount(Desk.STORE) {} })
                MenuRow("Sign in", { open = false; desk.withAccount(Desk.BACK) {} })
            } else MenuRow("Pervestiga cloud…", { open = false; desk.syncAll() })
            if (who != null) {
                MenuRow("Usage…", { open = false; usage = true })
                MenuRow("Sign out", { open = false; desk.signOut() })
                MenuRow("Delete account…", { open = false; deleting = true }, color = t.fail)
            }
            Box(Modifier.padding(vertical = 6.dp).width(200.dp).height(1.dp).background(t.line))
            MenuRow("Show the notes’ folder", { open = false; desk.reveal(desk.library.root) })
            MenuRow("Keyboard", { open = false; keys = true })
            if (desk.bench.computer.release != null) MenuRow("Download updates automatically", { desk.set { it.copy(updates = !it.updates) } }, chosen = desk.settings.updates)
            Release.VERSION?.let { Text("Version $it", Modifier.padding(start = 14.dp, top = 6.dp, bottom = 4.dp), style = Type.xs, color = t.faint) }
        }
        if (keys) Keys { keys = false }
        if (usage) UsageDialog(desk) { usage = false }
        if (deleting) DeleteAccount(desk) { deleting = false }
    }
}

/** The app's new version: what is said of it, and what there is to do. One that is downloaded on its own is quiet until it is here. */
@Composable
private fun Update(desk: Desk, show: @Composable (said: String, does: String?, act: () -> Unit) -> Unit) {
    val now by desk.bench.updates.now.collectAsState()
    when (val u = now) {
        null -> Unit
        is Updates.Out -> show("Version ${u.version} is out", "Download") { desk.download(u.version) }
        is Updates.Coming -> if (!desk.settings.updates || u.asked) show("Downloading ${u.version}, ${(u.part * 100).toInt()}%", null) {}
        is Updates.Ready -> show("Version ${u.version} is ready", "Restart") { desk.restarting = true }
        is Updates.Failed -> show("Version ${u.version} wasn’t installed", "Download") { desk.bench.computer.release?.let { openOutside(it.installer) } }
    }
}

/** What the keys do, for whoever would rather not reach for the mouse. */
@Composable
private fun Keys(onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose, containerColor = t.bg, shape = Cut2xl,
    title = { Text("Keyboard", style = Type.xl, color = t.fg) },
    text = {
        Column {
            for ((what, key) in listOf(
                "Run the cell" to "Ctrl Enter", "Run it and go to the next" to "Shift Enter", "Run it and add a cell below" to "Alt Enter", "Find and replace in the cell" to "Ctrl F", "Format the cell’s code" to "Shift Alt F",
                "New note" to "Ctrl N", "Search notes" to "Ctrl Shift F", "Map" to "Ctrl Shift G", "To the terminal and back" to "Ctrl `", "Open and close the Assistant" to "Ctrl Shift I",
                "Bold, italic, link" to "Ctrl B, I, K",
                "Paste in the terminal" to (if (System.getProperty("os.name").startsWith("Windows")) "Ctrl V" else "Ctrl Shift V"),
            )) Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Text(what, Modifier.weight(1f), style = Type.sm, color = t.fg)
                Text(key, style = headerMono, color = t.muted)
            }
        }
    },
    confirmButton = { TextBtn("Close", onClose, strong = true) },
)
