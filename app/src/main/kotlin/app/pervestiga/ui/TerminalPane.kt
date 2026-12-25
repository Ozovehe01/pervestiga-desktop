package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.hoverable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.commandsFor
import app.pervestiga.desktop.Shell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** The note's terminals. One is there as soon as the note is open; they go on when another note is. */
@Composable
fun TerminalPane(desk: Desk, noteId: String, focus: FocusRequester, modifier: Modifier = Modifier, onKey: (KeyEvent) -> Boolean) {
    val all by desk.bench.shells.all.collectAsState()
    val moving by desk.bench.moving.collectAsState()
    val shells = all[noteId].orEmpty()
    val shell = desk.shown[noteId]?.takeIf { it in shells } ?: shells.lastOrNull()

    LaunchedEffect(noteId, shells.isEmpty(), noteId in moving) {
        if (shells.isNotEmpty() || noteId in moving) return@LaunchedEffect
        delay(250) // not for a note that is only passed by
        desk.bench.shells.new(noteId)
    }

    Column(modifier.fillMaxSize().background(t.shell)) {
        Row(Modifier.fillMaxWidth().height(BAR).bottomLine(t.line).padding(start = 8.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f, fill = false).horizontalScroll(rememberScrollState()), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                shells.forEach { s -> key(s) { Tab(s, s == shell, { desk.show(noteId, s) }, { desk.closeShell(noteId, s) }) } }
            }
            IconBtn(Icons.Plus, "New terminal", { desk.newShell(noteId) })
            }
            val beside = desk.settings.beside
            val alone = desk.settings.alone
            PaneBtn(if (alone) "Show note" else "Hide note", if (!alone) Pane.All else if (beside) Pane.Right else Pane.Below) { desk.set { it.copy(alone = !alone) } }
            if (!alone) PaneBtn(if (beside) "Put it below the note" else "Put it beside the note", if (beside) Pane.Below else Pane.Right) { desk.set { it.copy(beside = !beside) } }
            IconBtn(Icons.X, "Hide terminal", desk::fold)
        }
        if (shell == null) return@Column
        val getting by shell.getting.collectAsState()
        val problem by shell.problem.collectAsState()
        val ended by shell.ended.collectAsState()
        // `exit` closes it, as in any terminal; one that couldn't be opened stays, to say why.
        LaunchedEffect(shell, ended) { if (ended && shell.problem.value == null) desk.closeShell(noteId, shell) }
        getting?.let { Working(it, Modifier.padding(horizontal = 12.dp)) }
        problem?.let { Notice(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) }
        key(shell) { TerminalView(shell, focus, desk.into == shell, { desk.into = null }, { desk.typing = it }, Modifier.weight(1f).fillMaxWidth(), onKey) }
    }
}

/** A terminal by what runs in it. */
@Composable
private fun Tab(shell: Shell, chosen: Boolean, onChoose: () -> Unit, onClose: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val over by source.collectIsHoveredAsState()
    var program by remember(shell) { mutableStateOf<String?>(null) }
    LaunchedEffect(shell) { while (true) { program = withContext(Dispatchers.IO) { shell.running }; delay(1_500) } }
    Row(
        Modifier.height(26.dp).hoverable(source).background(if (chosen) t.line else if (over) t.tint else Color.Transparent, CutSm).plainClick(onClick = onChoose).padding(start = 9.dp, end = 3.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (program != null) Busy(t.run, 12.dp)
        Text(shell.name ?: program?.ifEmpty { null } ?: "Terminal ${shell.number}", Modifier.widthIn(max = 160.dp), style = Type.xs, color = if (chosen) t.fg else t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconBtn(Icons.X, "Close", onClose, size = 20.dp)
    }
}

/** The note while it is folded: its place stays, with what its bar has for the Assistant. */
@Composable
fun FoldedNote(desk: Desk, noteId: String, title: String) {
    Row(Modifier.fillMaxWidth().height(BAR).background(t.bg).bottomLine(t.line).padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(
            Modifier.weight(1f).fillMaxHeight().plainClick { desk.set { it.copy(alone = false) } }.padding(horizontal = 14.dp).semantics { contentDescription = "Open the note" },
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            BjIcon(Icons.Chevron, Modifier.rotate(90f), tint = t.muted, size = 12.dp)
            Text(title, style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!desk.settings.assistant) AssistantOpener(desk, noteId)
    }
}

/** The terminal while it is folded: its place stays. */
@Composable
fun FoldedTerminal(desk: Desk, noteId: String) {
    val all by desk.bench.shells.all.collectAsState()
    val open = all[noteId].orEmpty().size
    Row(
        Modifier.fillMaxWidth().height(30.dp).background(t.shell).topLine(t.line).plainClick { desk.set { it.copy(terminal = true) } }.padding(horizontal = 14.dp).semantics { contentDescription = "Open the terminal" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BjIcon(Icons.Chevron, Modifier.rotate(-90f), tint = t.muted, size = 12.dp)
        Text(if (open > 1) "Terminal · $open" else "Terminal", style = Type.xs, color = t.muted)
    }
}
