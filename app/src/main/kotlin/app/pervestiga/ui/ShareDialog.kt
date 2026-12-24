package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.displayTitle
import app.pervestiga.desktop.Reader
import app.pervestiga.desktop.Share
import app.pervestiga.desktop.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Sharing a note. What readers see is the copy in the account: a note that isn't there yet is asked about first. */
@Composable
fun ShareDialogs(desk: Desk) {
    val id = desk.sharing ?: return
    if (desk.syncsForSharing) ConfirmDialog(
        "Readers see the copy in your Pervestiga account. Its text, cells and results are kept there from now on, and changes you make here go there too. The files in its data folder stay on this computer.",
        "Sync this note to share it?", "Sync",
    ) { if (it) { desk.syncsForSharing = false; desk.bench.sync.on(listOf(id)) } else desk.sharing = null }
    else ShareDialog(desk, id) { desk.sharing = null }
}

@Composable
private fun ShareDialog(desk: Desk, id: String, onClose: () -> Unit) {
    val shares = desk.bench.shares
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var loading by remember { mutableStateOf(true) }
    var share by remember { mutableStateOf<Share?>(null) }
    var readers by remember { mutableStateOf<List<Reader>>(emptyList()) }
    var busy by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var name by remember { mutableStateOf("") }
    var invited by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        try { share = shares.of(id); if (share != null) readers = shares.readers(id) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "load") }
        loading = false
    }
    fun act(what: String, then: suspend () -> Unit) {
        if (busy != null || loading) return
        busy = what; problem = null
        scope.launch { try { then() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "save") } finally { busy = null } }
    }
    fun change(to: suspend (Share) -> Share?) = act("change") { share?.let { share = to(it) } }
    fun invite() {
        val who = name.trim()
        if (who.isNotEmpty()) act("invite") {
            if (share == null) share = shares.start(id)
            invited = shares.invite(id, who); name = ""
            readers = shares.readers(id)
        }
    }

    AlertDialog(
        onDismissRequest = onClose, containerColor = t.bg, shape = Cut2xl,
        title = { Text("Share “${displayTitle(desk.library.data.value.notes[id]?.title.orEmpty())}”", style = Type.xl, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.width(460.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    UnderlineField(
                        name, { name = it; invited = null }, "Add people by username", Modifier.weight(1f), style = Type.sm,
                        keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { invite() }),
                    )
                    FilledBtn("Invite", { invite() }, enabled = name.isNotBlank() && busy == null && !loading, small = true, loading = busy == "invite")
                }
                Text(invited?.let { "Invited @$it." } ?: "They get an invitation in Pervestiga to accept.", Modifier.padding(top = 6.dp), style = Type.xs, color = t.muted)

                Heading("People with access")
                Column(Modifier.fillMaxWidth().heightIn(max = 150.dp).verticalScroll(rememberScrollState())) {
                    Line("You") { Text("Owner", style = Type.xs, color = t.muted) }
                    share?.let { s -> readers.forEach { r ->
                        Line("@${r.username ?: "unknown"}") {
                            Text(if (r.accepted) "Can read" else "Invited", style = Type.xs, color = t.muted)
                            TextBtn("Remove", { act("remove") { shares.remove(s, r); readers = readers - r } }, style = Type.xs, enabled = busy == null)
                        }
                    } }
                }

                Heading("The link")
                val s = share
                val open = s?.access == "link"
                Line("Who can open it") {
                    Choice(if (open) "Anyone with the link" else "Only people added", enabled = busy == null && !loading, style = Type.sm) { close ->
                        for ((v, text) in listOf("people" to "Only people added", "link" to "Anyone with the link")) MenuRow(text, {
                            close()
                            if (v != (s?.access ?: "people")) act("change") { share = if (s == null) shares.start(id, v) else shares.access(s, v) }
                        }, chosen = open == (v == "link"))
                    }
                }
                // All of it is there from the start, and can be changed once the note is shared: nothing moves.
                val now = s ?: Share(id, "")
                val free = s != null && busy == null
                Line("Ends") {
                    val at = now.expiresAt?.let { runCatching { java.time.OffsetDateTime.parse(it).toInstant() }.getOrNull() }
                    Choice(when { at == null -> "Never"; at <= Instant.now() -> "Ended"; else -> DAY.format(at.atZone(ZoneId.systemDefault())) }, enabled = free, style = Type.sm) { close ->
                        for ((text, days) in listOf("Never" to null, "In 1 day" to 1L, "In 7 days" to 7L, "In 30 days" to 30L))
                            MenuRow(text, { close(); change { shares.ends(it, days?.let { d -> Instant.now() + Duration.ofDays(d) }) } }, chosen = days == null && at == null)
                    }
                }
                Tick("Show the code", now.showCode, Modifier.padding(top = 8.dp), free) { yes -> change { shares.showCode(it, yes) } }
                // Without the code there is nothing to copy, and only what anyone can open can be found.
                Tick("Let readers copy the note", now.allowCopy && now.showCode, Modifier.padding(top = 8.dp), free && now.showCode) { yes -> change { shares.allowCopy(it, yes) } }
                Tick("Let search engines list it", now.indexable && open, Modifier.padding(top = 8.dp), free && open) { yes -> change { shares.indexable(it, yes) } }
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    TextBtn("New link", { sure = "new" }, style = Type.xs, enabled = free)
                    TextBtn("Stop sharing", { sure = "stop" }, style = Type.xs, enabled = free, color = if (s != null) t.fail else t.faint)
                    Box(Modifier.weight(1f))
                    if (s != null) Text(if (s.views == 1) "1 view" else "${s.views} views", style = Type.xs, color = t.muted)
                }
                Box(Modifier.padding(top = 10.dp).height(18.dp)) {
                    val no = problem
                    if (no != null) Text(no, style = Type.xs, color = t.fail, maxLines = 1, overflow = TextOverflow.Ellipsis) else if (loading) Working("Loading") else if (busy != null) Working("Saving")
                }
            }
        },
        confirmButton = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                TextBtn("Open", { share?.let { openOutside(shares.link(it)) } }, enabled = share != null)
                TextBtn(if (copied) "Copied" else "Copy link", {
                    act("copy") {
                        val s = share ?: shares.start(id).also { share = it }
                        clipboard.setText(AnnotatedString(shares.link(s)))
                        copied = true
                        scope.launch { delay(2_000); copied = false }
                    }
                }, strong = true, enabled = busy == null && !loading)
            }
        },
        dismissButton = { TextBtn("Done", onClose, Modifier.padding(end = 12.dp)) },
    )

    val s = share
    if (s != null) when (sure) {
        "new" -> ConfirmDialog("The current link stops working now. The people you added keep their access.", "Make a new link?", "New link") { sure = null; if (it) change(shares::renew) }
        "stop" -> ConfirmDialog("The link and everyone’s access end now. The note stays in your account.", "Stop sharing?", "Stop sharing") { sure = null; if (it) change { x -> shares.stop(x); readers = emptyList(); null } }
    }
}

private val DAY = DateTimeFormatter.ofPattern("d MMM yyyy")

@Composable
private fun Heading(text: String) = Text(text, Modifier.fillMaxWidth().padding(top = 18.dp).height(24.dp).bottomLine(t.line), style = Type.xs.copy(fontWeight = FontWeight.Medium), color = t.muted)

@Composable
private fun Line(text: String, end: @Composable () -> Unit) = Row(Modifier.fillMaxWidth().height(32.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    Text(text, Modifier.weight(1f), style = Type.sm, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
    end()
}
