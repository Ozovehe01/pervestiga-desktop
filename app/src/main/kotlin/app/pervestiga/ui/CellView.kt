package app.pervestiga.ui

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import app.pervestiga.desktop.said
import app.pervestiga.core.formatSource
import app.pervestiga.core.fixableCount
import app.pervestiga.core.applyRuffEdits
import app.pervestiga.core.RuffDiagnostic
import app.pervestiga.core.FixRequest
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import app.pervestiga.core.Cell
import app.pervestiga.core.CellNoteSide
import app.pervestiga.core.CellState
import app.pervestiga.core.EdgeState
import app.pervestiga.core.NoteIndexItem
import app.pervestiga.core.Place
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.readPlace
import app.pervestiga.core.runsOnServer
import app.pervestiga.core.writePlace
import app.pervestiga.core.cellState
import app.pervestiga.core.cellsOf
import app.pervestiga.core.codeHash
import app.pervestiga.core.commandsFor
import app.pervestiga.core.fromLastRun
import app.pervestiga.core.languageConfig
import app.pervestiga.core.pickerLanguages
import app.pervestiga.desktop.Going
import app.pervestiga.desktop.Page
import kotlinx.coroutines.delay
import java.io.File

/** Runs commands a cell was given by mistake in the note's terminal. */
val LocalRunInTerminal = staticCompositionLocalOf<(String) -> Unit> { {} }

/** One cell: its note before the run, its code, what the last run printed and made, and its note after. */
@Composable
fun CellView(desk: Desk, page: Page, cell: Cell, index: Int, count: Int, going: Going?, notes: List<NoteIndexItem>, onGo: (String) -> Unit, formats: (MarkdownBlockState) -> Modifier) {
    val c = remember(page, cell.id) { page.cell(cell) }
    val clipboard = LocalClipboardManager.current
    var picking by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val runs = desk.bench.cells.runs(c.language)
    val scope = rememberCoroutineScope()
    val ruff = desk.bench.ruff
    val formats = (c.language == "python" && ruff.available) || c.language == "json"
    var found by remember(c) { mutableStateOf<List<RuffDiagnostic>>(emptyList()) }
    var ran by remember { mutableStateOf(false) }
    // What the AI would change, once it was asked.
    var fix by remember(c) { mutableStateOf<Fix?>(null) }
    var fixing by remember { mutableStateOf(false) }
    var noFix by remember(c) { mutableStateOf<String?>(null) }
    val last = cell.lastRun
    val stale = going == null && last != null && last.codeHash != remember(c.code.text) { codeHash(c.code.text) }

    LaunchedEffect(c.before.text, c.after.text) { page.write() }
    // Checked a moment after the last letter.
    LaunchedEffect(c.code.text, c.language, c.touched) {
        if (c.language != "python" || !c.touched || !ruff.available) { found = emptyList(); return@LaunchedEffect }
        delay(700)
        found = try { ruff.check(c.code.text) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
    }
    fun put(code: String) = page.put(cell.id, code)
    /** Has the code as [by] leaves it, unless it was written in meanwhile. */
    fun changed(by: suspend (String) -> String) = scope.launch {
        val was = c.code.text
        val now = try { by(was) } catch (e: CancellationException) { throw e } catch (_: Exception) { was }
        if (now != was && c.code.text == was) put(now)
    }
    fun format() { changed { formatSource(ruff, c.language, it) } }
    LaunchedEffect(last?.ranAt) { fix = null; noFix = null }
    fun suggest() = desk.withAccount("Sign in to have the AI suggest a fix.") {
        val was = c.code.text
        fixing = true; noFix = null
        scope.launch {
            try { desk.bench.cloud.fix(FixRequest(c.language, was, last?.errorLine.orEmpty(), desk.library.data.value.notes[page.id]?.outcome)).let { fix = Fix(was, it.code.replace("\r\n", "\n"), it.summary) } }
            catch (e: CancellationException) { throw e } catch (e: Exception) { noFix = said(e, "fix") } finally { fixing = false }
        }
    }

    val edge = when {
        going != null -> EdgeState.Running
        stale -> EdgeState.Stale
        else -> when (cellState(cell.content, last)) { CellState.Ok -> EdgeState.Ok; CellState.Failed -> EdgeState.Failed; else -> EdgeState.None }
    }
    val inCloud = remember(c.language, c.code.text) { desk.bench.cells.inCloud(c.language, c.code.text) }
    val refusals by desk.bench.cells.refusals.collectAsState()
    Column(Modifier.fillMaxWidth().padding(top = 26.dp).cellEdge(edge)) {
        Box(formats(c.before)) { CellNote(c.before, CellNoteSide.Before, cell.filename, index, false, notes, desk::open) }
        CellHeader(index + 1, cell.filename, language = {
            Box {
                TextBtn(languageConfig(c.language).label, { picking = true }, style = beside)
                Menu(picking, { picking = false }) { pickerLanguages().forEach { l -> MenuRow(l.label, { picking = false; c.choose(l.id); page.write() }, chosen = l.id == c.language) } }
            }
        }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (inCloud) Text(listOfNotNull("Cloud", readPlace(c.language, c.code.text).gpu).joinToString(" · "), style = beside, color = t.faint)
                if (going != null) FilledBtn("Stop", { desk.bench.cells.stop(cell.id) }, variant = ButtonVariant.Neutral, small = true, icon = Icons.Stop)
                else if (runs) Named("Run  Ctrl Enter") { FilledBtn("Run", { desk.run(cell.id) }, small = true, icon = Icons.Play) }
                Box {
                    IconBtn(Icons.More, "Cell options", { menu = true })
                    Menu(menu, { menu = false }) {
                        if (runsOnServer(c.language)) MenuRow("Run in cloud…", { menu = false; desk.toCloud(cell.id) }, enabled = going == null && c.code.text.isNotBlank())
                        if (inCloud && c.language == "python") MenuRow("Run on this computer", { menu = false; desk.runAs(cell.id, writePlace(c.language, c.code.text, Place()), false) }, enabled = going == null)
                        MenuRow("Find and replace", { menu = false; finding = !finding }, "Ctrl F")
                        if (formats) MenuRow("Format code", { menu = false; format() }, "Shift Alt F", enabled = c.code.text.isNotBlank())
                        fixableCount(found).let { n -> if (n > 0) MenuRow("Tidy ($n ${if (n == 1) "fix" else "fixes"})", { menu = false; changed(ruff::fixAll) }) }
                        if (last != null) MenuRow("Code that ran", { menu = false; ran = true })
                        MenuRow("Copy code", { menu = false; clipboard.setText(AnnotatedString(c.code.text)) })
                        MenuRow("Add cell above", { menu = false; onGo(page.add(index - 1)) })
                        MenuRow("Add cell below", { menu = false; onGo(page.add(index)) })
                        MenuRow("Move up", { menu = false; page.move(cell.id, -1) }, enabled = index > 0)
                        MenuRow("Move down", { menu = false; page.move(cell.id, 1) }, enabled = index < count - 1)
                        MenuRow("Remove cell", { menu = false; if (c.code.text.isBlank()) page.remove(cell.id) else removing = true }, color = t.fail)
                    }
                }
            }
        }
        // A new cell is there to be written in.
        val code = remember { FocusRequester() }
        LaunchedEffect(desk.fresh) { if (desk.fresh == cell.id) { runCatching { code.requestFocus() }; desk.fresh = null } }
        // Written until the user goes elsewhere in the note. Another window in front is no sign that they are done.
        var inside by remember { mutableStateOf(false) }
        val front = LocalWindowInfo.current.isWindowFocused
        LaunchedEffect(inside, front, c.writing) { if (!inside && front && c.writing) { delay(400); c.writing = false } }
        DisposableEffect(c) { onDispose { c.writing = false } }
        Box(Modifier.onFocusChanged { inside = it.hasFocus }.focusRequester(code).focusGroup().onPreviewKeyEvent { e ->
            // As in Jupyter: Ctrl Enter runs it, Shift Enter goes on to the next, Alt Enter to a new one.
            if (e.type != KeyEventType.KeyDown || e.key != Key.Enter || e.isCtrlPressed || e.isMetaPressed || !(e.isShiftPressed || e.isAltPressed)) return@onPreviewKeyEvent false
            if (going == null && runs) desk.run(cell.id)
            val next = if (e.isShiftPressed) desk.library.data.value.cellsOf(page.id).getOrNull(index + 1)?.id else null
            onGo(next ?: page.add(index))
            true
        }) { FoldedCode(c.code.text) {
            CodeEditor(
                c.code, c.language, "Code ${index + 1}", if (stale || going != null) null else last?.line,
                onChange = { c.edited(); page.write() }, findOpen = finding, onCloseFind = { finding = false }, onToggleFind = { finding = !finding },
                onRunShortcut = { if (going == null && runs) desk.run(cell.id) }, onFormatShortcut = if (formats) ::format else null,
                diagnostics = found, onApplyDiagFix = { d -> d.fix?.edits?.takeIf { it.isNotEmpty() }?.let { put(applyRuffEdits(c.code.text, it)) } },
            )
        } }
        if (going == null) refusals[cell.id]?.let { Notice(it, Modifier.padding(vertical = 8.dp), onDismiss = { desk.bench.cells.read(cell.id) }) }
        if (going != null) RunOutput(going.printed, going.status + since(going.since), true, null)
        else if (last != null) {
            val (chunks, result) = remember(last) { fromLastRun(last) }
            RunOutput(chunks, "", false, result, stale, onClear = { page.clear(cell.id) })
            last.outputs?.let { o ->
                val files = remember(o) { FolderFiles(desk.library.made(page.id, o.dir)) }
                RunOutputs(o.items, o.notes, files, onOpen = { i -> o.items[i].files.let { f -> SHOWN.firstNotNullOfOrNull { f[it] } ?: f.values.firstOrNull() }?.let { openOutside(File(files.dir, it).path) } })
            }
            last.logged?.let { LoggedValues(it) }
            val given = remember(last, c.language) { if (last.outcome == RunOutcome.Error && c.language == "python") commandsFor(cell.content, last.errorLine.orEmpty()) else null }
            // The code asks for a graphics card that isn't here.
            if (last.outcome == RunOutcome.Error && last.where != "server" && !stale && NO_GPU.containsMatchIn(last.errorLine.orEmpty())) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("This cell needs a GPU.", style = Type.sm, color = t.muted)
                TextBtn("Run in cloud", { desk.toCloud(cell.id, gpu = true) }, strong = true)
            }
            if (last.outcome == RunOutcome.Error && !stale && fix == null && noFix == null) Row(Modifier.height(28.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                if (fixing) Working("Fixing…")
                else {
                    if (given != null) { val run = LocalRunInTerminal.current; TextBtn("Run in Terminal", { run(given) }, strong = true) }
                    TextBtn("Suggest a fix", { suggest() }, strong = true)
                }
            }
            fix?.let { f -> FixDiff(f, { put(f.code); fix = null }) { fix = null } }
            noFix?.let { Notice(it, Modifier.padding(vertical = 6.dp), actions = listOf(NoticeAction("Try again") { suggest() }), onDismiss = { noFix = null }) }
        }
        Box(formats(c.after)) { CellNote(c.after, CellNoteSide.After, cell.filename, index, false, notes, desk::open) }
    }
    if (desk.clouding == cell.id) CloudDialog(desk, c.language, c.code.text, desk.needsGpu, { desk.runAs(cell.id, it, true) }) { desk.clouding = null }
    if (ran) RanCodeDialog(desk.bench.log, { said(it, "load") }, cell.id, cell.filename.trim().ifEmpty { "Cell ${index + 1}" }, c.code.text, onPutBack = ::put, onClose = { ran = false })
    if (removing) ConfirmDialog("Its code, notes and results go.", "Remove cell ${index + 1}?", "Remove") { removing = false; if (it) page.remove(cell.id) }
}

/** What Python’s libraries say where there is no card, or none they can use. */
private val NO_GPU = Regex("CUDA|NVIDIA driver|libcu\\w+\\.so", RegexOption.IGNORE_CASE)

/** What of a result's files opens best by itself. */
private val SHOWN = listOf("png", "svg", "csv", "mp4", "gif", "pdf")

/** How long it has been going. */
@Composable
private fun since(at: Long?): String {
    if (at == null) return ""
    var now by remember(at) { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(at) { while (true) { delay(1_000); now = System.currentTimeMillis() } }
    val s = (now - at) / 1_000
    return if (s < 1) "" else if (s < 60) " · $s s" else " · ${s / 60} min ${s % 60} s"
}
