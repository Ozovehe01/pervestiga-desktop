package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import app.pervestiga.core.DATA_QUOTA
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.displayTitle
import app.pervestiga.core.openLine
import app.pervestiga.core.readableSize
import app.pervestiga.desktop.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

// What cells read and what they are trained into: the open note's data, the public platforms, and the user's lab.

/** The open note's data folder, a search of the public platforms that fills it, and the files kept in the account. */
@Composable
fun DataPage(desk: Desk) {
    val scope = rememberCoroutineScope()
    val data by desk.library.data.collectAsState()
    val who by desk.bench.account.who.collectAsState()
    val kept by desk.bench.datasets.files.collectAsState()
    val note = desk.page?.id?.let { data.notes[it] }
    var here by remember(note?.id) { mutableStateOf<List<Pair<String, File>>>(emptyList()) }
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var removing by remember { mutableStateOf<String?>(null) }
    // Whoever puts a file there, it shows.
    LaunchedEffect(note?.id) { while (note != null) { here = desk.bench.datasets.of(note.id); delay(1_500) } }
    fun act(what: String, does: suspend () -> Unit) {
        if (busy != null) return
        busy = what; problem = null
        scope.launch { try { does() } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "upload") } finally { busy = null } }
    }
    suspend fun look() { note?.let { here = desk.bench.datasets.of(it.id) } }
    fun download() = act("Downloading…") { desk.bench.datasets.download(note!!.id, address.trim()); address = ""; look() }

    Column(Modifier.fillMaxSize().background(t.bg)) {
        Top("Data", note?.let { displayTitle(it.title) }.orEmpty(), desk)
        problem?.let { Notice(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), onDismiss = { problem = null }) }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp).padding(top = 20.dp, bottom = 48.dp).widthIn(max = 860.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Eyebrow("In this note", Modifier.weight(1f))
                if (note != null) {
                    TextBtn("Show folder", { desk.reveal(File(desk.library.folder(note.id), "data").apply { mkdirs() }) }, style = Type.xs)
                    TextBtn("Add files", { desk.choose("Add files") { desk.library.bring(note.id, it); look() } }, strong = true, style = Type.xs)
                }
            }
            when {
                note == null -> Muted("No note is open.", Modifier.padding(top = 8.dp))
                here.isEmpty() -> Muted("Its data folder is empty.", Modifier.padding(top = 8.dp))
                else -> Column(Modifier.padding(top = 10.dp).fillMaxWidth().card()) {
                    here.forEachIndexed { i, (name, file) ->
                        if (i > 0) Hairline()
                        FileRow(name, file.length(), java.time.Instant.ofEpochMilli(file.lastModified()).toString(), openLine("data/$name"), onRemove = null)
                    }
                }
            }
            if (note != null) Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                UnderlineField(
                    address, { address = it }, "Or paste a file’s https address", Modifier.weight(1f), keyboard = KeyboardOptions(imeAction = ImeAction.Done),
                    actions = KeyboardActions(onDone = { if (address.isNotBlank()) download() }),
                )
                TextBtn("Download", ::download, enabled = address.isNotBlank() && busy == null)
            }
            busy?.let { Working(it, Modifier.padding(top = 12.dp)) }

            DatasetSearch(desk.bench.cloud.data, { e, action -> said(e, action) }, "What you add goes into the note’s data folder.", Long.MAX_VALUE, { then -> desk.withAccount("Sign in to search for datasets.", then) }) { f ->
                desk.bench.datasets.download(note?.id ?: throw FriendlyException("Open a note first."), f.url, f.name.substringAfterLast('/')); look()
            }

            val all = kept
            Row(Modifier.fillMaxWidth().padding(top = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Eyebrow("In Pervestiga cloud", Modifier.weight(1f))
                if (all != null) Text("${readableSize(all.sumOf { it.size })} of ${readableSize(DATA_QUOTA)}", style = Type.xs, color = t.faint)
                TextBtn(if (who == null) "Sign in" else "Upload files", {
                    if (who == null) desk.withAccount(Desk.STORE) {} else desk.choose("Upload files") { files -> act("Uploading…") { desk.bench.datasets.keep(files) } }
                }, strong = true, style = Type.xs)
            }
            Muted("For cells in the cloud and on your phone, which open these by name.", Modifier.padding(top = 4.dp))
            if (!all.isNullOrEmpty()) Column(Modifier.padding(top = 10.dp).fillMaxWidth().card()) {
                all.forEachIndexed { i, f ->
                    if (i > 0) Hairline()
                    FileRow(f.name, f.size, f.changed, openLine(f.name), onRemove = { removing = f.name })
                }
            }
        }
    }
    removing?.let { name ->
        ConfirmDialog("It is removed from the cloud. Copies in your notes’ folders stay.", title = "Remove $name?", confirmLabel = "Remove") { ok -> removing = null; if (ok) act("Removing…") { desk.bench.datasets.remove(name) } }
    }
}

/** The models in the user's lab, and Hugging Face's public ones. */
@Composable
fun ModelsPage(desk: Desk) {
    val who by desk.bench.account.who.collectAsState()
    LaunchedEffect(who?.id) { desk.lookHuggingFace() }
    var again by remember { mutableStateOf<(() -> Unit)?>(null) }
    Column(Modifier.fillMaxSize().background(t.bg)) {
        Top("Models", "", desk) {
            val hf = desk.huggingFace
            var open by remember { mutableStateOf(false) }
            if (desk.connecting) Working("Waiting for your browser…")
            else if (hf?.on == true) androidx.compose.foundation.layout.Box {
                TextBtn("Hugging Face" + (hf.user?.let { " · @$it" } ?: ""), { open = true }, style = Type.xs)
                Menu(open, { open = false }) { MenuRow("Disconnect", { open = false; desk.leaveHuggingFace() }) }
            } else if (hf != null) TextBtn("Connect Hugging Face", desk::connectHuggingFace, style = Type.xs)
            again?.let { TextBtn("Refresh", it, style = Type.xs) }
        }
        ModelsList(who != null, desk.bench.cloud.lab, { e, action -> said(e, action) }, desk::connectHuggingFace) { look ->
            LaunchedEffect(look == null) { again = look }
            if (who == null) Column(Modifier.padding(top = 20.dp)) {
                Muted("Your trained models, and every public one on Hugging Face.")
                FilledBtn("Sign in", { desk.withAccount("Sign in to see your models.") {} }, Modifier.padding(top = 14.dp), variant = ButtonVariant.Soft, small = true)
            }
        }
    }
}
