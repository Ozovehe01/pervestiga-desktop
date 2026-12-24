package app.pervestiga.ui

import androidx.compose.foundation.VerticalScrollbar
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.defaultScrollbarStyle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.rememberScrollbarAdapter
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.ASSIST_SUGGESTIONS
import app.pervestiga.core.AgentPlan
import app.pervestiga.core.AgentState
import app.pervestiga.core.AssistantLimits
import app.pervestiga.core.askIn
import app.pervestiga.core.pickText
import app.pervestiga.core.shown
import app.pervestiga.core.toldInOrder
import app.pervestiga.desktop.AgentItem
import app.pervestiga.desktop.AnswerModel
import app.pervestiga.desktop.Asking
import app.pervestiga.desktop.Assistant
import app.pervestiga.desktop.MEMORY_FILE
import app.pervestiga.desktop.Running
import app.pervestiga.desktop.Usage
import app.pervestiga.desktop.Wish
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.File

/** The Assistant beside the note: the conversation, what it asks before it runs something, and the box to write in. */
@Composable
fun AssistantPane(desk: Desk, a: Assistant, modifier: Modifier = Modifier) {
    val who by desk.bench.account.who.collectAsState()
    var clearing by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize().background(t.bg)) {
        Row(Modifier.fillMaxWidth().height(BAR).bottomLine(t.line).padding(start = 20.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Assistant", Modifier.weight(1f), style = Type.sm, color = t.fg)
            var more by remember { mutableStateOf(false) }
            Box {
                IconBtn(Icons.More, "Assistant options", { more = true })
                Menu(more, { more = false }) {
                    MenuRow("Edit what it remembers", { more = false; desk.memory(a.noteId) })
                    MenuRow("Clear conversation", { more = false; clearing = true }, color = t.fail, enabled = !a.empty && !a.working)
                }
            }
            IconBtn(Icons.X, "Close", { desk.set { it.copy(assistant = false) } })
        }
        if (who?.name == null) SignedOut(desk) else Conversation(desk, a)
    }
    if (clearing) ConfirmDialog("What was asked and answered in this note is deleted. The note stays as it is.", "Clear this conversation?", "Clear") { clearing = false; if (it) a.clear() }
}

@Composable
private fun SignedOut(desk: Desk) = Column(Modifier.padding(horizontal = 20.dp, vertical = 28.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
    Text("Sign in to use the Assistant.", style = Type.xl, color = t.fg)
    Muted("It works in this note’s folder. What it reads is sent to Pervestiga and to the AI provider that answers.")
    FilledBtn("Sign in", { desk.assistant() }, Modifier.padding(top = 4.dp), small = true)
}

@Composable
private fun ColumnScope.Conversation(desk: Desk, a: Assistant) {
    val clipboard = LocalClipboardManager.current
    val copy = { s: String -> clipboard.setText(AnnotatedString(s)) }
    var input by remember(a) { mutableStateOf("") }
    LaunchedEffect(a.unread) { if (a.unread.isNotEmpty()) { input = listOf(a.unread, input).filter { it.isNotBlank() }.joinToString("\n\n").take(AssistantLimits.MAX_REQUEST_CHARS); a.unread = "" } }
    fun send(text: String) { if (text.isNotBlank()) { input = ""; desk.page?.write(); a.start(text) } }

    var usage by remember { mutableStateOf<Usage?>(null) }
    LaunchedEffect(a, a.working) {
        while (true) {
            try { usage = desk.bench.cloud.usage() } catch (e: CancellationException) { throw e } catch (_: Exception) {}
            if (!a.working) break
            delay(30_000)
        }
    }

    // The newest stays in view until the reader scrolls up, and again once they are back at the end.
    val thread = rememberScrollState()
    var atEnd by remember(a) { mutableStateOf(true) }
    LaunchedEffect(thread) {
        var was = 0
        snapshotFlow { thread.value }.collect { at -> if (at >= thread.maxValue - 80) atEnd = true else if (at < was) atEnd = false; was = at }
    }
    LaunchedEffect(a, a.items.size, a.waiting.size) { thread.scrollTo(thread.maxValue); atEnd = true }
    LaunchedEffect(thread) { snapshotFlow { thread.maxValue }.collect { if (atEnd) thread.scrollTo(it) } }

    CompositionLocalProvider(LocalOpenNote provides desk::open, LocalApplyProposal provides desk::apply) {
        Box(Modifier.fillMaxWidth().weight(1f)) {
            Column(Modifier.fillMaxSize().verticalScroll(thread).padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (a.empty) {
                    Column(Modifier.padding(top = 12.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("What should we do with this note?", style = Type.xl, color = t.fg)
                        Muted("Ask a question, or say what to do. Undo puts everything back.")
                    }
                    Column { ASSIST_SUGGESTIONS.forEach { s -> Hairline(); Starter(s) { send(s) } }; Hairline() }
                }
                a.turns.forEach { turn -> key(turn.id) {
                    Asked(turn.request, false)
                    val log = turn.answer.log
                    Finished(
                        secs = log?.secs?.toLong() ?: 0, narration = log?.narration.orEmpty(), actions = log?.actions.orEmpty().map { it.shown() },
                        plan = log?.plan?.let { AgentPlan(it.steps, it.done) }, answer = turn.answer.answer ?: turn.answer.text,
                        canUndo = turn.answer.changes?.isEmpty == false && turn.answer.undone != true, undone = if (turn.answer.undone == true) "done" else a.undoing[turn.id],
                        onUndo = { a.undo(turn) }, onCopy = copy, onDelete = { a.forget(turn) },
                    )
                } }
                a.items.forEach { key(it.key) { Item(it, a, copy) } }
                WaitingMessages(a.waiting.toList(), a.cuttable, a::takeBack, a::readNow)
            }
            VerticalScrollbar(rememberScrollbarAdapter(thread), Modifier.align(Alignment.CenterEnd).fillMaxHeight().padding(vertical = 2.dp),
                style = defaultScrollbarStyle().copy(unhoverColor = t.line, hoverColor = t.faint, thickness = 8.dp, shape = CutSm))
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 10.dp)) {
        val running by a.note.machine.running.collectAsState()
        val live = (a.items.lastOrNull()?.state as? AgentState.Working)?.live?.command
        running.filter { it.command != live }.let { all -> if (all.isNotEmpty()) Column(Modifier.padding(bottom = 8.dp)) { LeftRunning(all) { job -> desk.stopCommand(a, job) } } }
        val asking = a.asking
        if (asking != null) key(asking) { MayIt(asking, a::answer) }
        // Its own question, when its last answer ends with one: answers to choose from.
        val last = if (a.items.isNotEmpty()) (a.items.last().state as? AgentState.Done)?.steps?.lastOrNull()?.message else a.turns.lastOrNull()?.answer?.let { it.answer ?: it.text }
        val ask = remember(last) { last?.let(::askIn) }
        var hidden by remember(a) { mutableStateOf<String?>(null) }
        if (ask != null && !a.working && hidden != last) AskCard(ask, onPick = { send(pickText(it)) }, onHide = { hidden = last })
        Composer(desk, a, input, { input = it.take(AssistantLimits.MAX_REQUEST_CHARS) }) { send(input) }
        // Its line is there from the start, so nothing moves when it is known.
        Text(usage?.let { u -> if (u.used > u.most) "${u.used} AI requests used today" else "${u.most - u.used} of ${u.most} AI requests left today" }.orEmpty(),
            Modifier.fillMaxWidth().padding(top = 7.dp, start = 2.dp), style = Type.xs, color = if (usage?.let { it.used >= it.most } == true) t.fail else t.faint, maxLines = 1)
    }
}

/** A request of this session: while it is worked on, and once it has ended. */
@Composable
private fun ColumnScope.Item(item: AgentItem, a: Assistant, copy: (String) -> Unit) {
    val s = item.state
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(s is AgentState.Working) { while (item.state is AgentState.Working) { now = System.currentTimeMillis(); delay(1_000) } }
    val secs = ((item.endedAt ?: now) - item.startedAt).coerceAtLeast(0) / 1000
    Asked(item.request, false)
    item.said.forEach { Asked(it, false) }
    if (s is AgentState.Working) { AtWork(if (a.asking != null) s.copy(doing = "Waiting for your answer") else s, secs); return }
    val (told, did) = toldInOrder(s)
    Finished(
        secs = secs, narration = if (s is AgentState.Done) told else told.dropLast(1), actions = did, plan = s.plan,
        answer = s.steps.map { it.message.trim() }.lastOrNull { it.isNotEmpty() }.orEmpty(),
        canUndo = !item.undo.isEmpty || item.undone != null, undone = item.undone,
        onUndo = { a.undo(item) }, onCopy = copy, onDelete = { a.forget(item) },
    ) {
        when (s) {
            is AgentState.Failed -> Notice(s.message, actions = if (a.working) emptyList() else listOf(NoticeAction("Try again") { a.start(item.asked) }))
            is AgentState.Stopped -> Muted("Stopped.")
            else -> {}
        }
    }
}

/** Commands it left running: a server, a long job. */
@Composable
private fun LeftRunning(all: List<Running>, onStop: (String) -> Unit) = all.forEach { r ->
    key(r.job) {
        Row(Modifier.fillMaxWidth().height(32.dp).topLine(t.line), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Busy(t.run, 13.dp)
            Text(r.command.trim().lines().first(), Modifier.weight(1f), style = Type.code, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            TextBtn("Stop", { onStop(r.job) }, style = Type.xs)
        }
    }
}

/** It wants to run something on this computer, or open a file that isn't the note's. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MayIt(asking: Asking, answer: (Boolean, Boolean) -> Unit) {
    val w = asking.wish
    val (title, yes, no) = when (w.kind) {
        Wish.Kind.Command -> Triple("Run this command?", "Run", "Don’t run")
        Wish.Kind.Typing -> Triple("Type this into the program?", "Type", "Don’t type")
        Wish.Kind.Cell -> Triple("Run cell ${w.cell} on this computer?", "Run", "Don’t run")
        Wish.Kind.Reading -> Triple("Read this file? It isn’t in the note’s folder.", "Read", "Don’t read")
        Wish.Kind.Writing -> Triple("Change this file? It isn’t in the note’s folder.", "Change", "Don’t change")
    }
    Column(
        Modifier.fillMaxWidth().padding(bottom = 12.dp).leftLine(t.fg).padding(start = 14.dp, top = 2.dp, bottom = 2.dp).semantics { contentDescription = title },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(title, style = Type.sm.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Medium), color = t.fg)
        if (w.about.isNotBlank()) Text(w.about, style = Type.xs, color = t.muted)
        Box(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
            if (w.kind == Wish.Kind.Cell) StaticCode(w.what, w.language, "The cell’s code", showLineNumbers = false)
            else Text(w.what, style = Type.code, color = t.fg)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            FilledBtn(yes, { answer(true, false) }, small = true)
            if (w.kind != Wish.Kind.Reading && w.kind != Wish.Kind.Writing) FilledBtn("Always run in this note", { answer(true, true) }, small = true, variant = ButtonVariant.Soft)
            FilledBtn(no, { answer(false, false) }, small = true, variant = ButtonVariant.Neutral)
        }
    }
}

/** The box, and under what is written: whether it asks before it runs something, the model, and Send. */
@Composable
private fun Composer(desk: Desk, a: Assistant, value: String, onChange: (String) -> Unit, onSend: () -> Unit) {
    val choices by desk.bench.assistants.choices.collectAsState()
    val focus = remember { FocusRequester() }
    LaunchedEffect(desk.asking) { if (desk.asking) { runCatching { focus.requestFocus() }; desk.asking = false } }
    Column(Modifier.fillMaxWidth().background(t.raise, Cut2xl).border(1.dp, t.line, Cut2xl).padding(start = 14.dp, end = 8.dp, bottom = 8.dp)) {
        Box(Modifier.focusRequester(focus).onPreviewKeyEvent { e ->
            // As in every chat on a computer: Enter sends, Shift Enter is a new line.
            val send = e.type == KeyEventType.KeyDown && (e.key == Key.Enter || e.key == Key.NumPadEnter) && !e.isShiftPressed
            if (send) onSend()
            send
        }) { PromptField(value, onChange, if (a.working) "Add something, or change its course" else "Ask about this note, or say what to do", onSend = onSend) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val freely = a.noteId in choices.freely
            Choice(if (freely) "Runs without asking" else "Asks before running") { close ->
                fun set(on: Boolean) { close(); desk.bench.assistants.choose { it.copy(freely = if (on) it.freely + a.noteId else it.freely - a.noteId) } }
                MenuRow("Ask before running", { set(false) }, chosen = !freely)
                MenuRow("Run without asking in this note", { set(true) }, chosen = freely)
            }
            Choice(choices.answers.label) { close ->
                AnswerModel.entries.forEach { m -> MenuRow(m.label, { close(); desk.bench.assistants.choose { it.copy(model = m.id) } }, key = m.what, chosen = m == choices.answers) }
            }
            Box(Modifier.weight(1f))
            if (a.working) Round(Icons.Stop, "Stop", primary = false, onClick = a::stop)
            if (!a.working || value.isNotBlank()) Round(Icons.ArrowUp, "Send  Enter", enabled = value.isNotBlank(), onClick = onSend)
        }
    }
}

/** What is chosen now, and the others when it is pressed. */
@Composable
fun Choice(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, style: androidx.compose.ui.text.TextStyle = Type.xs, content: @Composable ColumnScope.(close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.height(32.dp).plainClick(enabled) { open = true }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(text, Modifier.weight(1f, fill = false), style = style, color = if (enabled) t.muted else t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            BjIcon(Icons.Chevron, tint = t.faint, size = 11.dp, modifier = Modifier.rotate(if (open) -90f else 90f))
        }
        Menu(open, { open = false }) { content { open = false } }
    }
}

@Composable
private fun Round(icon: ImageVector, name: String, primary: Boolean = true, enabled: Boolean = true, onClick: () -> Unit) = Named(name) {
    Box(
        Modifier.size(32.dp).alpha(if (enabled) 1f else 0.4f).background(if (primary) t.fg else t.tint, CutMd).plainClick(enabled, onClick = onClick).semantics { contentDescription = name.substringBefore("  ") },
        contentAlignment = Alignment.Center,
    ) { BjIcon(icon, tint = if (primary) t.bg else t.fg, size = 16.dp) }
}
