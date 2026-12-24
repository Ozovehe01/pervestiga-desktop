package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.pervestiga.core.PLACE_GPUS
import app.pervestiga.core.PLACE_MINUTES
import app.pervestiga.core.Place
import app.pervestiga.core.PlaceKind
import app.pervestiga.core.RunPlan
import app.pervestiga.core.readPlace
import app.pervestiga.core.writePlace
import app.pervestiga.desktop.said
import kotlinx.coroutines.CancellationException

/**
 * Asked before a cell runs in the cloud: the machine, the time limit, and what the run counts as. What is chosen is
 * written at the top of the cell. [gpu]: the cell is known to need one. [onRun]: the cell's code as it is to run.
 */
@Composable
fun CloudDialog(desk: Desk, language: String, code: String, gpu: Boolean, onRun: (String) -> Unit, onClose: () -> Unit) {
    val was = remember { readPlace(language, code).let { if (it.kind == PlaceKind.Own) Place(minutes = it.minutes) else it } }
    var place by remember { mutableStateOf(if (gpu && was.kind != PlaceKind.Gpu) was.copy(kind = PlaceKind.Gpu, gpu = PLACE_GPUS[0].id) else was) }
    val next = if (place == readPlace(language, code)) code else writePlace(language, code, place)
    var plan by remember { mutableStateOf<RunPlan?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(next) {
        plan = null; problem = null
        try { plan = desk.bench.cloud.plan(language, next) } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "load") }
    }
    AlertDialog(
        onDismissRequest = onClose,
        containerColor = t.bg,
        shape = Cut2xl,
        title = { Text("Run this cell in the cloud?", style = Type.xl, color = t.fg) },
        text = {
            Column(Modifier.width(440.dp)) {
                if (language == "python") {
                    Label("Machine")
                    val picks = listOf(PlaceKind.Auto to null, PlaceKind.Server to null) + (PLACE_GPUS.map { it.id } + listOfNotNull(was.gpu)).distinct().map { PlaceKind.Gpu to it }
                    Picks(picks, place.kind to place.gpu, { (kind, gpu) -> when (kind) { PlaceKind.Auto -> "Automatic"; PlaceKind.Server -> "No GPU"; else -> gpu.orEmpty() } }) { (kind, gpu) -> place = place.copy(kind = kind, gpu = gpu) }
                }
                Label("Time limit")
                Picks((PLACE_MINUTES + (place.minutes ?: 60)).distinct().sorted(), place.minutes ?: 60, { if (it % 60 != 0) "$it min" else if (it == 60) "1 hour" else "${it / 60} hours" }) { place = place.copy(minutes = it) }
                // Its room is there from the start: nothing moves when the answer comes.
                Column(Modifier.padding(top = 18.dp).height(84.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val p = plan
                    val no = problem
                    if (no != null) Text(no, style = Type.sm, color = t.fail)
                    else if (p == null) Working("Checking")
                    else {
                        Text(p.machine, style = Type.sm.copy(fontWeight = FontWeight.Medium), color = t.fg)
                        if (p.why.isNotEmpty()) Text(p.why, style = Type.xs, color = t.muted, maxLines = 2)
                        Text(p.cost, style = Type.xs, color = if (p.ok) t.muted else t.fail)
                    }
                }
                Text("The cell’s code is sent to Pervestiga. It can’t open the files in this note’s folder.", style = Type.xs, color = t.muted)
                val ask = desk.settings.askCloud
                Row(
                    Modifier.padding(top = 14.dp).toggleable(!ask, interactionSource = null, indication = null, role = Role.Checkbox) { off -> desk.set { it.copy(askCloud = !off) } },
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(16.dp).background(if (ask) t.bg else t.fg, CutSm).border(1.dp, if (ask) t.faint else t.fg, CutSm), contentAlignment = Alignment.Center) { if (!ask) BjIcon(Icons.Check, tint = t.bg, size = 12.dp) }
                    Text("Don’t ask again", style = Type.sm, color = t.fg)
                }
            }
        },
        confirmButton = { TextBtn("Run in cloud", { onRun(next); onClose() }, strong = true, enabled = plan?.ok != false) },
        dismissButton = { TextBtn("Cancel", onClose, Modifier.padding(end = 12.dp)) },
    )
}

@Composable
private fun Label(text: String) = Text(text, Modifier.padding(top = 10.dp, bottom = 6.dp), style = Type.xs, color = t.muted)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Picks(options: List<T>, value: T, label: (T) -> String, onPick: (T) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
    for (o in options) {
        val on = o == value
        Text(
            label(o), style = Type.sm, color = if (on) t.fg else t.muted,
            modifier = Modifier.background(if (on) t.tint else t.bg, CutSm).border(1.dp, if (on) t.fg else t.line, CutSm)
                .selectable(on, interactionSource = null, indication = null, role = Role.RadioButton) { onPick(o) }.padding(horizontal = 10.dp, vertical = 5.dp),
        )
    }
}
