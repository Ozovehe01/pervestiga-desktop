package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.awtEventOrNull
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp

/** Everything in the window: the notes, the open one, and its terminal. */
class MainWindow(private val desk: Desk) {
    private val find = FocusRequester()
    private val terminal = FocusRequester()

    /** Keys that work wherever the cursor is. */
    fun key(e: KeyEvent): Boolean {
        // The letter that goes with a shortcut isn't written anywhere.
        e.awtEventOrNull?.let { k -> if (k.id == java.awt.event.KeyEvent.KEY_TYPED && k.isControlDown && !k.isAltDown && !k.isAltGraphDown) return true }
        if (desk.signingIn != null || e.type != KeyEventType.KeyDown || !(e.isCtrlPressed || e.isMetaPressed)) return false
        when {
            e.key == Key.Grave -> desk.page?.let { p ->
                if (desk.typing) return@let runCatching { p.body.focus.requestFocus() }
                desk.set { it.copy(terminal = true) }
                val open = desk.bench.shells.all.value[p.id].orEmpty()
                (desk.shown[p.id]?.takeIf { it in open } ?: open.lastOrNull())?.let { desk.show(p.id, it) } ?: desk.newShell(p.id)
            }
            e.key == Key.F && e.isShiftPressed -> runCatching { find.requestFocus() }
            e.key == Key.I && e.isShiftPressed -> if (desk.page != null) { if (desk.settings.assistant && !desk.asking) desk.set { it.copy(assistant = false) } else desk.assistant() }
            // In a terminal these are the program's.
            desk.typing || e.isShiftPressed -> return false
            e.key == Key.N -> desk.newNote(desk.page?.let { desk.library.data.value.notes[it.id]?.projectId })
            else -> return false
        }
        return true
    }

    @Composable
    fun Content(window: java.awt.Window) = PervestigaTheme {
        val (ground, ink) = t.shell to t.fg
        val dark = isDark()
        LaunchedEffect(ground, ink) { desk.bench.computer.frame(window, ground.toArgb() and 0xffffff, ink.toArgb() and 0xffffff, dark) }
        CompositionLocalProvider(LocalTap provides 32.dp) {
            BoxWithConstraints(Modifier.fillMaxSize().background(t.bg)) {
                val room = maxWidth.value
                Row(Modifier.fillMaxSize()) {
                    val side = desk.settings.sidebar.coerceIn(190f, maxOf(190f, room * 0.4f))
                    Sidebar(desk, find, Modifier.width(side.dp))
                    Splitter(true, side, before = true, { to, _ -> desk.set { it.copy(sidebar = to.coerceIn(190f, maxOf(190f, room * 0.4f))) } })
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        desk.problem?.let { Notice(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), onDismiss = { desk.problem = null }) }
                        desk.told?.let { Notice(it, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), onDismiss = { desk.told = null }, error = false) }
                        val page = desk.page
                        if (page == null) Nothing() else androidx.compose.runtime.key(page) { Beside(page.id) { Panes(page.id) { NotePane(desk, page, it.takesFiles(desk::bring)) } } }
                    }
                }
                desk.cloudingAll?.let { n ->
                    ConfirmDialog(if (n == 1) "One of them runs in the cloud, and may count as a GPU run." else "$n of them run in the cloud, and may count as GPU runs.", "Run all cells?", "Run all") { desk.cloudingAll = null; if (it) desk.runAll(asked = true) }
                }
                SyncDialogs(desk)
                ShareDialogs(desk)
                GitHubDialog(desk)
                desk.signingIn?.let { SignInScreen(desk.bench.account, it.why, desk::signedIn) }
            }
        }
    }

    /** The Assistant has the window's own edge: the note keeps its terminal beside it, or under it where there is no room. */
    @Composable
    private fun Beside(noteId: String, note: @Composable () -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
        val shells by desk.bench.shells.all.collectAsState()
        // A program of the Assistant's that can be typed to comes into view, and leaves the keys where they are.
        val its = shells[noteId].orEmpty().lastOrNull { it.name != null }
        LaunchedEffect(its) { if (its != null) { desk.shown = desk.shown + (noteId to its); desk.set { it.copy(terminal = true) } } }
        if (!desk.settings.assistant) { note(); return@BoxWithConstraints }
        val room = maxWidth.value
        fun held(w: Float) = w.coerceIn(320f, maxOf(320f, minOf(720f, room - 380f)))
        val wide = held(desk.settings.assistantWidth)
        Row(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) { note() }
            Splitter(true, wide, before = false, { to, _ -> desk.set { it.copy(assistantWidth = held(to)) } })
            AssistantPane(desk, remember(noteId) { desk.bench.assistants.of(noteId) }, Modifier.width(wide.dp))
        }
    }

    @Composable
    private fun Panes(noteId: String, note: @Composable (Modifier) -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
        val s = desk.settings
        // Beside each other as long as both can be read.
        val across = s.beside && maxWidth >= 760.dp
        val room = if (across) maxWidth.value else maxHeight.value
        val least = if (across) 240f else 96f
        val rest = if (across) 360f else 160f
        fun held(size: Float) = size.coerceIn(least, maxOf(least, room - rest))
        val size = held(room * if (across) s.across else s.down)
        val line = @Composable {
            Splitter(across, size, before = false, { to, from ->
                // Pushed to the window's edge it is folded, and opens again as it was.
                val fold = to < least / 2
                val part = held(if (fold) from else to) / room
                desk.set { (if (across) it.copy(across = part) else it.copy(down = part)).copy(terminal = !fold) }
            })
        }
        if (!s.terminal) Column(Modifier.fillMaxSize()) { note(Modifier.weight(1f)); FoldedTerminal(desk, noteId) }
        else if (across) Row(Modifier.fillMaxSize()) {
            note(Modifier.weight(1f))
            line()
            TerminalPane(desk, noteId, terminal, Modifier.width(size.dp), ::key)
        } else Column(Modifier.fillMaxSize()) {
            note(Modifier.weight(1f))
            line()
            TerminalPane(desk, noteId, terminal, Modifier.height(size.dp), ::key)
        }
    }

    /** Before there is a note: the front page's metal, and what a note is. */
    @Composable
    private fun Nothing() = BoxWithConstraints(Modifier.fillMaxSize()) {
        val radius = minOf(maxWidth * 0.24f, maxHeight * 0.34f, 260.dp)
        val middle = maxHeight * 0.44f
        // From the sidebar's line on: the strip the divider is dragged by lies between (Splitter).
        Metal(maxWidth - radius - 44.dp, middle, radius, Modifier.fillMaxHeight().requiredWidth(maxWidth + 8.dp), motionAllowed())
        // The title stands on the edge that runs out of the coil, as on the front page.
        Column(Modifier.fillMaxSize().padding(horizontal = 48.dp)) {
            Column(Modifier.height(middle - radius * 0.08f - 22.dp), verticalArrangement = Arrangement.Bottom) {
                Text("A lab notebook\non your own\ncomputer.", style = Type.h1, color = t.fg)
            }
            Column(Modifier.padding(top = 48.dp).widthIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Muted("Each note is a folder. Its cells, its terminal and any other program work in it.")
                Text(desk.library.root.path, style = headerMono, color = t.faint)
                FilledBtn("New note", { desk.newNote() }, Modifier.padding(top = 8.dp), icon = Icons.Plus)
            }
        }
    }
}
