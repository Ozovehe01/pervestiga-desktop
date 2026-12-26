package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.pervestiga.desktop.Usage
import app.pervestiga.desktop.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What the account has used of the cloud, each against its limit. */
@Composable
internal fun UsageDialog(desk: Desk, onClose: () -> Unit) {
    var usage by remember { mutableStateOf<Usage?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var again by remember { mutableIntStateOf(0) }
    LaunchedEffect(again) { problem = null; try { usage = desk.bench.cloud.usage() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "load") } }
    AlertDialog(
        onDismissRequest = onClose, containerColor = t.bg, shape = Cut2xl,
        title = { Text("Usage", style = Type.xl, color = t.fg) },
        text = {
            Column(Modifier.width(380.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                val u = usage
                if (u != null) {
                    Meter("AI requests today", u.used.toDouble(), u.most.toDouble(), if (u.used >= u.most) moment(u.oldestAt, "HH:mm", 86_400)?.let { "Next one at $it" } else null)
                    Meter("AI credits this month", u.credits, u.creditsPerMonth.toDouble(), moment(u.renewsAt, "d MMM")?.let { "Renews $it" })
                    Meter("GPU runs today", u.gpuRuns.toDouble(), u.mostGpu.toDouble(), null)
                } else problem?.let { Notice(it, actions = listOf(NoticeAction("Try again") { again++ })) } ?: Working("Loading…")
            }
        },
        confirmButton = { TextBtn("Close", onClose, strong = true) },
    )
}

private fun moment(iso: String?, form: String, later: Long = 0): String? = iso?.let { runCatching { DateTimeFormatter.ofPattern(form, Locale.ENGLISH).format(java.time.OffsetDateTime.parse(it).toInstant().plusSeconds(later).atZone(ZoneId.systemDefault())) }.getOrNull() }
private fun num(v: Double) = if (v == Math.floor(v)) "%,d".format(Locale.ENGLISH, v.toLong()) else "%,.1f".format(Locale.ENGLISH, v)

@Composable
private fun Meter(label: String, used: Double, limit: Double, note: String?) {
    val full = used >= limit
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth()) {
            Text(label, Modifier.weight(1f), style = Type.sm, color = t.fg)
            Text(if (full) "Limit reached · ${num(limit)}" else "${num(used)} / ${num(limit)}", style = Type.xs.copy(fontFamily = Type.mono), color = if (full) t.fail else t.muted)
        }
        Channel((used / limit.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f), Modifier.padding(top = 6.dp).fillMaxWidth(), color = if (full) t.fail else t.fg)
        if (note != null) Text(note, Modifier.padding(top = 5.dp), style = Type.xs, color = t.faint)
    }
}

/** Says what goes and what stays, and asks for the account's name typed out. */
@Composable
internal fun DeleteAccount(desk: Desk, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    val name = remember { desk.bench.account.who.value?.let { it.name ?: it.email }.orEmpty() }
    var typed by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val same = name.isNotEmpty() && typed.trim().removePrefix("@").equals(name, ignoreCase = true)
    AlertDialog(
        onDismissRequest = { if (!busy) onClose() }, containerColor = t.bg, shape = Cut2xl,
        title = { Text("Delete your account?", style = Type.xl, color = t.fg) },
        text = {
            Column(Modifier.width(400.dp)) {
                Text("Everything in Pervestiga cloud is deleted for good: synced notes, data, models, Assistant history and shared links. The notes on this computer stay.", style = Type.sm, color = t.muted)
                Text("Type $name to confirm", Modifier.padding(top = 16.dp, bottom = 4.dp), style = Type.sm, color = t.fg)
                UnderlineField(typed, { typed = it }, name, Modifier.fillMaxWidth())
                problem?.let { ErrorLine(it, Modifier.padding(top = 10.dp)) }
            }
        },
        confirmButton = {
            TextBtn(if (busy) "Deleting…" else "Delete account", {
                busy = true; problem = null
                scope.launch { try { desk.deleteAccount(typed); onClose() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "delete"); busy = false } }
            }, strong = true, enabled = same && !busy, color = t.fail)
        },
        dismissButton = { TextBtn("Cancel", onClose, enabled = !busy) },
    )
}
