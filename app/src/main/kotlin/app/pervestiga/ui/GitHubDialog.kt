package app.pervestiga.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.displayTitle
import app.pervestiga.core.repoName
import app.pervestiga.core.repoSlug
import app.pervestiga.desktop.GitHub
import app.pervestiga.desktop.said
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Saves a note to a repository of the user's; connects GitHub first when it isn't. Both take the same room. */
@Composable
fun GitHubDialog(desk: Desk) {
    val id = desk.toGitHub ?: return
    val github = desk.bench.github
    val login by github.login.collectAsState()
    val saving by github.saving.collectAsState()
    val scope = rememberCoroutineScope()
    val title = displayTitle(desk.library.data.value.notes[id]?.title.orEmpty())
    var connecting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var code by remember { mutableStateOf<String?>(null) }
    val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    var repo by remember { mutableStateOf(repoSlug(title)) }
    var before by remember { mutableStateOf<String?>(null) }
    var private by remember { mutableStateOf(true) }
    var saved by remember { mutableStateOf<GitHub.Saved?>(null) }
    LaunchedEffect(id) { github.repoOf(desk.library.folder(id))?.let { before = it; repo = it } }
    fun connect() {
        if (connecting) return
        connecting = true; problem = null
        scope.launch { try { github.connect { code = it } } catch (e: CancellationException) { throw e } catch (e: Exception) { problem = said(e, "load") } finally { connecting = false; code = null } }
    }
    val who = login
    val busy = id in saving
    // "loss" is one of the user's own; "lab/loss" is somebody's they work with.
    val name = who?.let { repoName(repo) ?: repoName("$it/${repoSlug(repo)}").takeIf { repo.isNotBlank() } }
    fun save() { if (name != null && !busy) { problem = null; saved = null; desk.saveToGitHub(id, name, private) { s, no -> saved = s; problem = no; s?.let { before = it.repo; repo = it.repo } } } }

    AlertDialog(
        onDismissRequest = { desk.toGitHub = null }, containerColor = t.bg, shape = Cut2xl,
        title = { Text("Save “$title” to GitHub", style = Type.xl, color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.width(460.dp).height(212.dp)) {
                if (who == null) {
                    val now = code
                    if (now == null) {
                        Text("GitHub isn’t connected yet. Connect it to save this note to your repositories. The connection is kept on this computer, and works in the terminal too.", style = Type.sm, color = t.muted)
                        FilledBtn("Connect GitHub", { connect() }, Modifier.padding(top = 16.dp), enabled = !connecting && github.connects, small = true)
                    } else {
                        Text("Enter this code on GitHub, then choose Authorize. GitHub’s page names its own program, GitHub CLI.", style = Type.sm, color = t.muted)
                        Text(now, Modifier.padding(top = 14.dp), style = Type.xl, color = t.fg)
                        FilledBtn("Copy and open GitHub", { clip.setText(androidx.compose.ui.text.AnnotatedString(now)); openOutside(app.pervestiga.core.GITHUB_DEVICE) }, Modifier.padding(top = 14.dp), small = true)
                    }
                } else {
                    Text("Repository", style = Type.xs, color = t.muted)
                    UnderlineField(
                        repo, { repo = it; saved = null }, "my-project", Modifier.fillMaxWidth(), style = Type.sm,
                        keyboard = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { save() }),
                    )
                    Text(name?.let { "github.com/$it" }.orEmpty(), Modifier.padding(top = 6.dp).height(18.dp), style = Type.xs, color = t.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Tick("Private, if it’s new", private, Modifier.padding(top = 10.dp), !busy && !name.equals(before, ignoreCase = true)) { private = it }
                    Text("Nothing on GitHub is overwritten. Packages, passwords, keys and files over 100 MB are left out.", Modifier.padding(top = 14.dp), style = Type.xs, color = t.muted)
                    Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Connected as @$who", style = Type.xs, color = t.muted)
                        TextBtn("Disconnect", { scope.launch { github.disconnect() }; saved = null; problem = null }, style = Type.xs, enabled = !busy)
                    }
                }
                Box(Modifier.weight(1f))
                Box(Modifier.fillMaxWidth().height(34.dp), contentAlignment = Alignment.BottomStart) {
                    val no = problem
                    val s = saved
                    when {
                        no != null -> Text(no, style = Type.xs, color = t.fail, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        connecting -> Working(if (code == null) "Connecting" else "Waiting for GitHub")
                        busy -> Working("Saving")
                        s != null -> Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text("Saved to ${s.repo}." + if (s.left.isEmpty()) "" else " Too large for GitHub, left out: ${s.left.joinToString(", ")}.", Modifier.weight(1f, fill = false), style = Type.xs, color = t.fg, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            TextBtn("Open on GitHub", { openOutside(s.link) }, style = Type.xs)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (who != null) TextBtn("Save", { save() }, strong = true, enabled = name != null && !busy)
        },
        dismissButton = { TextBtn(if (who == null) "Cancel" else "Done", { desk.toGitHub = null }, Modifier.padding(end = 12.dp)) },
    )
}
