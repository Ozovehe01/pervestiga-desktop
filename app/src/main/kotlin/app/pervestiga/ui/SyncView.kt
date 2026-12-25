package app.pervestiga.ui

import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.displayTitle
import app.pervestiga.desktop.Sync
import app.pervestiga.desktop.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Whether the open note is in the account too, and how that goes: always said, at the end of the line that says where it is. */
@Composable
fun SyncLine(desk: Desk, noteId: String) {
    val states by desk.bench.sync.notes.collectAsState()
    var open by remember { mutableStateOf(false) }
    val s = states[noteId]
    if (s == null) TextBtn("Sync this note", { desk.sync(noteId) }, style = Type.xs)
    else Box {
        val text = when (s) { Sync.State.Synced -> "Synced"; Sync.State.Syncing -> "Syncing…"; is Sync.State.Waiting -> s.why }
        Text(text, Modifier.plainClick { open = true }.padding(vertical = 6.dp), style = Type.xs, color = if (s is Sync.State.Waiting) t.fg else t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Menu(open, { open = false }) {
            if (desk.bench.account.who.collectAsState().value == null) MenuRow("Sign in", { open = false; desk.withAccount(Desk.SYNC) {} })
            MenuRow("Turn off sync", { open = false; desk.unsyncing = noteId })
        }
    }
}

/** What syncing sends, before the first of it goes. */
@Composable
fun SyncDialogs(desk: Desk) {
    desk.syncing?.let { id ->
        ConfirmDialog(
            "Its text, cells and results are kept in your Pervestiga account too, and stay the same on every device where you open it. The files in its data folder stay on this computer.",
            "Sync this note?", "Sync",
        ) { desk.syncing = null; if (it) desk.bench.sync.on(listOf(id)) }
    }
    desk.unsyncing?.let { id -> UnsyncDialog(desk, id) { desk.unsyncing = null } }
    if (desk.syncList) SyncList(desk) { desk.syncList = false }
}

@Composable
private fun UnsyncDialog(desk: Desk, id: String, onClose: () -> Unit) {
    var delete by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onClose, containerColor = t.bg, shape = Cut2xl,
        title = { Text("Turn off sync for this note?", style = Type.xl, color = t.fg) },
        text = {
            Column(Modifier.width(400.dp)) {
                Text("The note stays on this computer. Changes no longer go to your other devices, or to anyone you share it with.", style = Type.sm, color = t.muted)
                Tick("Delete the copy in your account", delete, Modifier.padding(top = 14.dp)) { delete = it }
                Text("Ends its shared link too.", Modifier.padding(start = 24.dp, top = 3.dp), style = Type.xs, color = t.muted)
            }
        },
        confirmButton = { TextBtn("Turn off", { desk.unsync(id, delete); onClose() }, strong = true) },
        dismissButton = { TextBtn("Cancel", onClose, Modifier.padding(end = 12.dp)) },
    )
}

/** Everything about sync in one place: all notes or not, and the ones that aren't on this computer. */
@Composable
private fun SyncList(desk: Desk, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val all by desk.bench.sync.all.collectAsState()
    var there by remember { mutableStateOf<List<Sync.There>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var coming by remember { mutableStateOf<Set<String>>(emptySet()) }
    LaunchedEffect(Unit) { try { there = desk.bench.sync.there() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "load") } }
    fun bring(notes: List<Sync.There>) = scope.launch {
        problem = null
        val asked = notes.map { it.id }.filter { it !in coming }
        coming = coming + asked
        for (id in asked) {
            try { desk.bench.sync.bring(id); there = there?.filter { it.id != id } } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "load") }
            coming = coming - id
        }
    }
    AlertDialog(
        onDismissRequest = onClose, containerColor = t.bg, shape = Cut2xl,
        title = { Text("Sync", style = Type.xl, color = t.fg) },
        text = {
            Column(Modifier.width(460.dp)) {
                Tick("Sync all notes on this computer", all) { desk.bench.sync.everything(it) }
                Text("Includes notes you add later. Files in a note’s data folder stay on this computer.", Modifier.padding(start = 24.dp, top = 3.dp), style = Type.xs, color = t.muted)
                Row(Modifier.fillMaxWidth().padding(top = 22.dp).height(30.dp).bottomLine(t.line), verticalAlignment = Alignment.CenterVertically) {
                    Text("In your account, not on this computer", Modifier.weight(1f), style = Type.xs.copy(fontWeight = FontWeight.Medium), color = t.muted)
                    if ((there?.size ?: 0) > 1) TextBtn("Download all", { bring(there.orEmpty()) }, style = Type.xs)
                }
                // Its room is there from the start: nothing moves when the list comes.
                Box(Modifier.fillMaxWidth().height(220.dp)) {
                    val list = there
                    if (list == null) { if (problem == null) Box(Modifier.padding(top = 10.dp)) { Working("Loading") } }
                    else if (list.isEmpty()) Text("Every note in your account is on this computer.", Modifier.padding(top = 10.dp), style = Type.sm, color = t.muted)
                    else LazyColumn {
                        items(list, key = { it.id }) { n ->
                            Row(Modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text(n.title, Modifier.weight(1f), style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                if (n.id in coming) Busy(t.run, 14.dp) else TextBtn("Download", { bring(listOf(n)) }, style = Type.xs)
                            }
                        }
                    }
                }
                Text(problem.orEmpty(), Modifier.height(18.dp), style = Type.xs, color = t.fail, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        confirmButton = { TextBtn("Done", onClose, strong = true) },
    )
}

/** A choice that is on or off. */
@Composable
fun Tick(text: String, on: Boolean, modifier: Modifier = Modifier, enabled: Boolean = true, small: Boolean = false, onChange: (Boolean) -> Unit) = Row(
    modifier.alpha(if (enabled) 1f else 0.4f).toggleable(on, enabled = enabled, interactionSource = null, indication = null, role = Role.Checkbox, onValueChange = onChange),
    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (small) 6.dp else 8.dp),
) {
    Box(Modifier.size(if (small) 13.dp else 16.dp).background(if (on) t.fg else t.bg, CutSm).border(1.dp, if (on) t.fg else t.faint, CutSm), contentAlignment = Alignment.Center) { if (on) BjIcon(Icons.Check, tint = t.bg, size = if (small) 10.dp else 12.dp) }
    Text(text, style = if (small) Type.xs else Type.sm, color = if (small) t.muted else t.fg, maxLines = 1)
}
