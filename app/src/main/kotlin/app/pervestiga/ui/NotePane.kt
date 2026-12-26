package app.pervestiga.ui

import androidx.compose.foundation.layout.Spacer
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import app.pervestiga.core.localLinks
import app.pervestiga.core.backlinksTo
import app.pervestiga.core.ContentsPlace
import app.pervestiga.core.contents
import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.CellState
import app.pervestiga.core.MarkdownFormat
import app.pervestiga.core.NoteIndexItem
import app.pervestiga.core.OUTCOME_CHOICES
import app.pervestiga.core.Outcome
import app.pervestiga.core.SHEET_FORMATS
import app.pervestiga.core.cellState
import app.pervestiga.core.cellsOf
import app.pervestiga.core.completeLink
import app.pervestiga.core.displayTitle
import app.pervestiga.core.firstFailed
import app.pervestiga.core.index
import app.pervestiga.core.linkQueryAt
import app.pervestiga.core.linkSuggestions
import app.pervestiga.desktop.Page
import kotlinx.coroutines.delay

/** What is written in [block] is formatted by the keys every editor has. */
private fun Modifier.formats(block: MarkdownBlockState): Modifier = onPreviewKeyEvent { e ->
    if (e.type != KeyEventType.KeyDown || !(e.isCtrlPressed || e.isMetaPressed)) return@onPreviewKeyEvent false
    when (e.key) {
        Key.B -> block.apply(MarkdownFormat.Bold)
        Key.I -> block.apply(MarkdownFormat.Italic)
        Key.K -> block.apply(MarkdownFormat.Link)
        Key.Z -> if (e.isShiftPressed) block.redo() else block.undo()
        Key.Y -> block.redo()
        else -> return@onPreviewKeyEvent false
    }
    true
}

/** The open note: its bar, its text, and its cells. */
@Composable
fun NotePane(desk: Desk, page: Page, list: LazyListState, modifier: Modifier = Modifier) {
    val data by desk.library.data.collectAsState()
    val note = data.notes[page.id] ?: return
    val cells = data.cellsOf(page.id)
    val going by desk.bench.cells.going.collectAsState()
    val rounds by desk.bench.cells.rounds.collectAsState()
    val said by desk.library.said.collectAsState()
    val notes = remember(data.notes) { data.index() }
    val bar = remember(page) { FormatBarController() }
    val scope = rememberCoroutineScope()
    var target by remember(page) { mutableStateOf<String?>(null) }

    LaunchedEffect(desk.toCell) { desk.toCell?.let { target = it; desk.toCell = null } }
    // The runs of the other devices, once the note is in step with them.
    val synced = desk.bench.sync.notes.collectAsState().value[page.id] == app.pervestiga.desktop.Sync.State.Synced
    LaunchedEffect(page.id, synced) { desk.bench.log.refresh(page.id) }
    // A cell just made, or one gone to.
    LaunchedEffect(target, cells.size) {
        val at = cells.indexOfFirst { it.id == target }
        if (at >= 0) { list.animateScrollToItem(at + 1); target = null }
    }

    CompositionLocalProvider(LocalFormatBar provides bar, LocalRunInTerminal provides desk::inTerminal) {
        Column(modifier.fillMaxSize().background(t.bg)) {
            val block = bar.last ?: page.body
            Bar(desk, page, block, cells.any { desk.bench.cells.runs(it.language) }, rounds[page.id], cells.any { it.id in going })
            Box(Modifier.weight(1f)) {
                LazyColumn(Modifier.fillMaxSize(), list, contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 120.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    item(key = "text") {
                        Line {
                            Head(desk, page, note.outcome)
                            said[page.id]?.let { s -> Notice(s.joinToString("\n"), Modifier.padding(top = 12.dp), onDismiss = { desk.library.dismiss(page.id) }, error = false) }
                            MarkdownBlockEditor(page.body, "Note", Modifier.padding(top = 14.dp).formats(page.body).onPreviewKeyEvent { e ->
                                val below = e.type == KeyEventType.KeyDown && e.key == Key.Enter && e.isAltPressed
                                if (below) page.add(-1).let { target = it; desk.fresh = it }
                                below
                            }, placeholder = "Write what you are trying to find out.", minHeight = if (page.body.text.isEmpty()) 56.dp else 0.dp)
                            LaunchedEffect(page.body.text) { page.write() }
                            val parts = remember(note.notes, cells) { contents(note.notes, cells.map { Triple(it.id, it.noteBefore, it.noteAfter) }, cells.map { it.filename }) }
                            Spacer(Modifier.height(20.dp))
                            NoteContents(parts) { to -> when (val p = to.place) { is ContentsPlace.InCell -> target = p.id; ContentsPlace.Body -> scope.launch { list.animateScrollToItem(0) } } }
                            val failed = firstFailed(cells.map { cellState(it.content, it.lastRun) })
                            if (cells.size > 1 && failed != null && rounds[page.id] == null) TextBtn("Cell $failed failed. Go to it", { target = cells[failed - 1].id })
                        }
                    }
                    itemsIndexed(cells, key = { _, c -> c.id }) { i, c ->
                        Line { CellView(desk, page, c, i, cells.size, going[c.id], notes, onGo = { target = it; desk.fresh = it }, formats = { b -> Modifier.formats(b) }) }
                    }
                    item(key = "end") {
                        Line { Row(Modifier.padding(top = if (cells.isEmpty()) 20.dp else 28.dp)) { Named("New cell  Alt Enter") { FilledBtn("Add a cell", { page.add().let { target = it; desk.fresh = it } }, variant = ButtonVariant.Soft, small = true, icon = Icons.Plus) } } }
                    }
                    item(key = "runs") { Line {
                        val runs by remember(page) { desk.bench.log.runs(page.id) }.collectAsState()
                        RunsTable(page.id, runs, cells, desk.bench.log, { app.pervestiga.desktop.said(it, "load") }, { desk.bench.log.remove(page.id, it) }, { target = it }, { cell, code -> page.put(cell, code); target = cell })
                        AttemptTree(page.id, notes, runs, desk.bench.log::facts, { app.pervestiga.desktop.said(it, "save") }, desk::open) { desk.attempt(page.id, it) }
                    } }
                    item(key = "sub-notes") { Line {
                        SubNotes(desk, page.id, notes.filter { it.parentId == page.id })
                        val from = remember(data.notes, data.cells) { backlinksTo(page.id, data.localLinks(), notes) }
                        if (from.isNotEmpty()) Column(Modifier.fillMaxWidth().padding(top = 28.dp)) { Text("Linked from", Modifier.padding(bottom = 4.dp), style = Type.xs, color = t.muted); Titles(desk, from) }
                    } }
                }
                VerticalScrollbar(
                    rememberScrollbarAdapter(list), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 2.dp),
                    style = defaultScrollbarStyle().copy(unhoverColor = t.line, hoverColor = t.faint, thickness = 8.dp, shape = CutSm),
                )
                Suggestions(desk, page, block, notes, Modifier.align(Alignment.BottomCenter))
            }
        }
    }
}

/** Notes, by name, each a way to it. */
@Composable
private fun Titles(desk: Desk, notes: List<NoteIndexItem>) = notes.sortedBy { displayTitle(it.title).lowercase() }.forEach { n ->
    Box(Modifier.fillMaxWidth().height(32.dp).plainClick { desk.open(n.id) }, contentAlignment = Alignment.CenterStart) {
        Text(displayTitle(n.title), style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun SubNotes(desk: Desk, noteId: String, subs: List<NoteIndexItem>) = Column(Modifier.fillMaxWidth().padding(top = 36.dp)) {
    if (subs.isNotEmpty()) Text("Sub-notes", Modifier.padding(bottom = 4.dp), style = Type.xs, color = t.muted)
    Titles(desk, subs)
    TextBtn("New sub-note", { desk.newNote(parent = noteId) })
}

/** The width of what is read: a page's, not a screen's. */
@Composable
private fun Line(content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit) =
    Column(Modifier.widthIn(max = 880.dp).fillMaxWidth().steady().padding(horizontal = 32.dp), content = content)

@Composable
private fun Bar(desk: Desk, page: Page, block: MarkdownBlockState, runnable: Boolean, round: Pair<Int, Int>?, running: Boolean) {
    var more by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().height(BAR).background(t.bg).bottomLine(t.line).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        // A press here leaves the cursor where it was.
        Box(Modifier.weight(1f).onFocusChanged { if (it.hasFocus) runCatching { block.focus.requestFocus() } }) {
            FormatBar(block, Modifier) { more = true }
            Box(Modifier.align(Alignment.BottomEnd)) {
                Menu(more, { more = false }) { SHEET_FORMATS.forEach { f -> MenuRow(formatLabel(f), { more = false; block.apply(f); runCatching { block.focus.requestFocus() } }) } }
            }
        }
        Text(if (page.saved) "Saved" else "Saving…", style = Type.xs, color = t.faint, maxLines = 1)
        if (round != null) FilledBtn("Stop · ${round.first} of ${round.second}", { desk.bench.cells.stopAll(page.id) }, variant = ButtonVariant.Neutral, small = true, icon = Icons.Stop)
        else FilledBtn("Run all", { desk.runAll() }, variant = ButtonVariant.Soft, small = true, icon = Icons.Play, enabled = runnable && !running)
        if (!desk.settings.assistant) AssistantOpener(desk, page.id)
    }
}

/** Opens the Assistant. While it is closed: whether it works, or waits for an answer. */
@Composable
fun AssistantOpener(desk: Desk, noteId: String) {
    val a = remember(noteId) { desk.bench.assistants.of(noteId) }
    Named("Assistant  Ctrl Shift I") {
        if (a.asking != null) FilledBtn("Assistant asks", { desk.assistant() }, small = true, icon = Icons.Chat)
        else FilledBtn(if (a.working) "Assistant works" else "Assistant", { desk.assistant() }, small = true, variant = ButtonVariant.Neutral, icon = Icons.Chat)
    }
}

/** The height of what is at the top of each pane. */
val BAR = 41.dp

/** Where the note is, its title, and how it turned out. */
@Composable
private fun Head(desk: Desk, page: Page, outcome: String?) {
    val data by desk.library.data.collectAsState()
    val folder = remember(data.notes[page.id], page.saved) { desk.library.folder(page.id) }
    val focus = remember { FocusRequester() }
    var field by remember(page) { mutableStateOf(TextFieldValue(page.title, TextRange(page.title.length))) }
    if (field.text != page.title) field = TextFieldValue(page.title, TextRange(page.title.length))
    Row(Modifier.fillMaxWidth().padding(top = 16.dp).height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
      Box(Modifier.weight(1f)) { Named(folder.path) {
        Text(
            folder.relativeToOrSelf(desk.library.root.parentFile).path, Modifier.plainClick { desk.reveal(folder) }.semantics { contentDescription = "Show folder ${folder.path}" },
            style = headerMono, color = t.faint, maxLines = 1, overflow = TextOverflow.MiddleEllipsis,
        )
      } }
      Named("Cells run again when their code or files change") {
        Tick("Auto run", page.id !in desk.settings.manual, small = true) { on -> desk.set { it.copy(manual = if (on) it.manual - page.id else it.manual + page.id) } }
      }
      SyncLine(desk, page.id)
      TextBtn("Share", { desk.share(page.id) }, style = Type.xs)
    }
    var had by remember(page) { mutableStateOf(false) }
    BasicTextField(
        field, { v -> field = v.copy(text = v.text.replace("\n", "")); page.title = field.text; page.write() },
        Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 10.dp).focusRequester(focus).semantics { contentDescription = "Title" }
            .onFocusChanged { if (had && !it.isFocused) desk.settle(page); had = it.isFocused }
            .onPreviewKeyEvent { e -> if (e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.DirectionDown)) { runCatching { page.body.focus.requestFocus() }; true } else false },
        textStyle = Type.title.copy(color = t.fg), cursorBrush = SolidColor(t.fg),
        decorationBox = { inner -> Box { if (field.text.isEmpty()) Text("Untitled", style = Type.title, color = t.faint); inner() } },
    )
    LaunchedEffect(desk.fresh) {
        if (desk.fresh != page.id) return@LaunchedEffect
        field = field.copy(selection = TextRange(0, field.text.length))
        runCatching { focus.requestFocus() }
        desk.fresh = null
    }
    Segmented(OUTCOME_CHOICES.map { it.value to it.label }, Outcome.of(outcome), { page.outcome(it?.value) }, name = { l -> OUTCOME_CHOICES.first { it.label == l }.name })
}

/** The notes a [[ link being written may mean. */
@Composable
private fun Suggestions(desk: Desk, page: Page, block: MarkdownBlockState, notes: List<NoteIndexItem>, modifier: Modifier) {
    val at = if (block.value.selection.collapsed) block.value.selection.start else -1
    val typing = if (at >= 0) linkQueryAt(block.text, at) else null
    val found = if (typing != null) linkSuggestions(typing.query, notes, page.id) else emptyList()
    if (typing == null || found.isEmpty()) return
    Column(modifier.widthIn(max = 880.dp).fillMaxWidth().padding(horizontal = 32.dp).background(t.raise).topLine(t.line).padding(vertical = 4.dp).semantics { contentDescription = "Link suggestions" }) {
        found.forEach { n -> MenuRow(displayTitle(n.title), { completeLink(block.text, typing.start, at, n).let { block.replace(it.text, it.caret) }; runCatching { block.focus.requestFocus() } }) }
    }
}
