package app.pervestiga.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import app.pervestiga.core.LastRun
import app.pervestiga.core.Op
import app.pervestiga.core.OutputItem
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.SavedOutputs
import app.pervestiga.core.cellsOf
import app.pervestiga.core.formatLink
import app.pervestiga.desktop.Computer
import app.pervestiga.desktop.Page
import app.pervestiga.desktop.ShellStart
import app.pervestiga.desktop.Workbench
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** The map and the figures, as they are used. */
@OptIn(ExperimentalComposeUiApi::class)
class AllNotesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val computer = object : Computer {
        override val own get() = File(tmp.root, "own")
        override val notes get() = File(tmp.root, "notes")
        override fun shell(environment: File?, work: File) = ShellStart(emptyList())
        override fun reveal(file: File) {}
    }
    private val bench by lazy { Workbench(computer, CoroutineScope(SupervisorJob() + Dispatchers.Default)).also { runBlocking { it.library.open() } } }
    private val desk by lazy { Desk(bench, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)) }
    private val library get() = bench.library

    private fun note(title: String, project: String? = null, parent: String? = null, outcome: String? = null, vararg links: String): String = runBlocking {
        val id = library.create(title, project, parent = parent)
        val text = links.joinToString(" ", "Follows ") { formatLink(library.data.value.notes.getValue(it).title, it) }
        library.change(Op.PatchNote(id, JsonObject(mapOf("notes" to JsonPrimitive(text), "outcome" to (outcome?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)))))
        id
    }

    private inner class Window(val scene: ImageComposeScene) {
        private var at = 0L
        fun draw() { repeat(12) { Snapshot.sendApplyNotifications(); at += 16_000_000; scene.render(at); Thread.sleep(8) } }
        private fun nodes(): List<SemanticsNode> {
            fun all(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap(::all)
            return scene.semanticsOwners.flatMap { all(it.unmergedRootSemanticsNode) }
        }
        fun said(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
        fun find(what: String): SemanticsNode? = nodes().firstOrNull { n -> said(n).any { what in it } }
        /** Waits for what is worked out beside the window's thread. */
        fun wait(what: String): SemanticsNode { repeat(80) { find(what)?.let { return it }; draw() }; throw AssertionError("“$what” isn't there: ${nodes().flatMap(::said)}") }
        fun click(at: Offset, times: Int = 1) = repeat(times) {
            scene.sendPointerEvent(PointerEventType.Move, at); scene.sendPointerEvent(PointerEventType.Press, at); draw(); scene.sendPointerEvent(PointerEventType.Release, at); draw()
        }
        fun click(what: String) = click(wait(what).boundsInRoot.center)
        fun keep(name: String) { System.getProperty("shots")?.let { dir -> File(dir).mkdirs(); draw(); File(dir, "$name.png").writeBytes(scene.render(at).encodeToData()!!.bytes) } }
    }
    private var dark = true
    private fun window(content: @androidx.compose.runtime.Composable () -> Unit, then: Window.() -> Unit) =
        ImageComposeScene(1720, 1080, Density(1.5f)) { PervestigaTheme(dark) { CompositionLocalProvider(LocalTap provides 32.dp) { Row { Sidebar(desk, FocusRequester(), Modifier.width(248.dp)); content() } } } }.use { Window(it).apply { draw(); then() } }

    @Test fun theMapOfLinkedNotes() {
        val p = runBlocking { library.createProject("Corrosion") }
        val first = note("Nails in salt water", p, outcome = "success")
        val second = note("Zinc coating", p, null, "failed", first)
        note("Zinc coating, thicker", p, second, "success", first)
        note("Reading list", null, null, null, first)
        note("Something else")
        desk.show(Desk.Over.Map())
        window({ when (val o = desk.over) { is Desk.Over.Map -> androidx.compose.runtime.key(o) { MapPage(desk, o.around) }; else -> Unit } }) {
            wait("Map of 4 notes")
            wait("Not connected yet · 1")
            keep("map")
            // A click tells of the note, another opens it.
            val at = wait("Zinc coating, failed").boundsInRoot.center
            click(at)
            wait("Preview: Zinc coating")
            keep("picked")
            assertNull(desk.page)
            click("Map around this")
            assertEquals(Desk.Over.Map(second), desk.over)
            wait("Around Zinc coating")
            wait("Depth 2")
            keep("around")
            click("Map as list")
            wait("Links to")
            keep("list")
            click(wait("Nails in salt water, successful").boundsInRoot.center)
            assertEquals(first, desk.page?.id)
            assertNull(desk.over)
        }
    }

    /** The wheel makes it larger where the mouse is, and what is looked for comes to the middle. */
    @Test fun theMapMovesAndFinds() {
        dark = false
        val hub = note("Baseline")
        repeat(12) { note("Trial $it", links = arrayOf(hub)) }
        desk.show(Desk.Over.Map())
        window({ MapPage(desk, null) }) {
            wait("Map of 13 notes")
            val trial = wait("Trial 3, ").boundsInRoot.center
            repeat(3) { scene.sendPointerEvent(PointerEventType.Scroll, trial, scrollDelta = Offset(0f, -1f)) }
            draw()
            val now = wait("Trial 3, ").boundsInRoot.center
            assertTrue("It stays under the mouse: $trial, $now", (now - trial).getDistance() < 3f)
            val other = wait("Baseline, ").boundsInRoot.center
            scene.sendPointerEvent(PointerEventType.Scroll, trial, scrollDelta = Offset(0f, 1f)); draw()
            assertTrue((wait("Baseline, ").boundsInRoot.center - trial).getDistance() < (other - trial).getDistance())
            scene.sendPointerEvent(PointerEventType.Move, now); draw()
            keep("over")
            wait("Find a note on the map").config.getOrNull(SemanticsActions.SetText)!!.action!!(androidx.compose.ui.text.AnnotatedString("Trial 7"))
            wait("1 match in the picture")
            keep("found")
        }
    }

    /** A note's figures, and the way from one to the cell that made it. */
    @Test fun theFiguresOfAllNotes() {
        val id = note("Rust over time")
        val cell = Page(id, library).add(code = "plot()")
        val out = library.made(id, "$cell/r1").apply { mkdirs() }
        val drawn = BufferedImage(400, 300, BufferedImage.TYPE_INT_RGB).apply { createGraphics().run { color = java.awt.Color.ORANGE; fillRect(0, 0, 400, 300); dispose() } }
        ImageIO.write(drawn, "png", File(out, "1.png"))
        val run = LastRun(RunOutcome.Ok, "", "", null, null, 5, "computer", "h", "2026-12-26T10:00:00Z", SavedOutputs(items = listOf(OutputItem("image", "matplotlib", title = "Mass lost", files = mapOf("png" to "1.png"))), dir = "$cell/r1"))
        library.change(Op.PatchCell(cell, JsonObject(mapOf("last_run" to Json { encodeDefaults = true }.encodeToJsonElement(LastRun.serializer(), run)))))
        assertNotNull(library.data.value.cellsOf(id)[0].lastRun)
        desk.show(Desk.Over.Figures)
        window({ if (desk.over != null) FiguresPage(desk) }) {
            wait("1 visual from your notes")
            wait("Mass lost")
            keep("figures")
            click("Mass lost")
            assertEquals(id, desk.page?.id)
            assertEquals(cell, desk.toCell)
            assertNull(desk.over)
        }
    }
}
