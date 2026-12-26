package app.pervestiga.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.pervestiga.core.displayTitle
import app.pervestiga.core.index
import app.pervestiga.core.isMemoryNote
import app.pervestiga.core.localLinks

// What shows all the notes at once, in the note's place: the map of how they connect, and the figures they made.

@Composable
internal fun Top(title: String, about: String, desk: Desk, tools: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().height(BAR).bottomLine(t.line).padding(start = 20.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(title, Modifier.weight(1f, fill = false), style = Type.sm.copy(fontWeight = FontWeight.Medium), color = t.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(about, style = Type.xs, color = t.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        tools()
        IconBtn(Icons.X, "Close", desk::back)
    }

/** The map of the notes, or of those [around] one. */
@Composable
fun MapPage(desk: Desk, around: String?) {
    val data by desk.library.data.collectAsState()
    // What the Assistant keeps of a note isn't a step of the research.
    val notes = remember(data.notes) { data.index().filterNot { isMemoryNote(it.title, it.parentId) } }
    val links = remember(data.notes, data.cells) { data.localLinks() }
    val m = rememberMap(around, 1, notes, links)
    val about = { id: String -> desk.show(Desk.Over.Map(id)) }
    Column(Modifier.fillMaxSize().background(t.bg)) {
        Top(m.title, m.count?.let { "$it ${if (it == 1) "note" else "notes"}" + m.hidden.let { h -> if (h.isEmpty()) "" else ".$h" } }.orEmpty(), desk) {
            MapLenses(m)
            TextBtn(if (m.asList) "Map as picture" else "Map as list", m::turn, style = Type.xs)
        }
        MapFind(m, data.projects, about, Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp))
        MapBody(m, notes.size, data.projects, desk::open, about, Modifier.weight(1f), attempts = false)
    }
}

/** Every visual the notes' latest runs made. */
@Composable
fun FiguresPage(desk: Desk) {
    val data by desk.library.data.collectAsState()
    val figures = remember(data.notes.keys, data.cells) { figuresIn(data) }
    val titles = remember(data.notes) { data.notes.mapValues { displayTitle(it.value.title) } }
    val projects = remember(data.notes, data.projects) { data.projects.associate { it.id to it.name }.let { names -> data.notes.values.mapNotNull { n -> names[n.projectId]?.let { n.id to it } }.toMap() } }
    Column(Modifier.fillMaxSize().background(t.bg)) {
        Top("Figures", visuals(figures.size), desk)
        FigureGrid(figures, titles, projects, GridCells.Adaptive(240.dp), { FolderFiles(desk.library.made(it.noteId, it.outputs.dir)) }, desk::openAt, side = PaddingValues(start = 20.dp, end = 20.dp, bottom = 40.dp)) {}
    }
}
