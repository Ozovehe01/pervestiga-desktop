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

/** The app's own panes, drawn as in its window, with a mouse. */
@OptIn(ExperimentalComposeUiApi::class)
abstract class WindowTest {
    @get:Rule val tmp = TemporaryFolder()
    /** Where its account is. */
    protected open val site: app.pervestiga.desktop.Site get() = app.pervestiga.desktop.Site.ours
    protected val computer = object : Computer {
        override val own get() = File(tmp.root, "own")
        override val notes get() = File(tmp.root, "notes")
        override fun shell(environment: File?, work: File) = ShellStart(emptyList())
        override fun reveal(file: File) {}
    }
    protected val bench by lazy { Workbench(computer, CoroutineScope(SupervisorJob() + Dispatchers.Default), site).also { runBlocking { it.library.open() } } }
    protected val desk by lazy { Desk(bench, CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)) }
    protected val library get() = bench.library

    protected fun note(title: String, project: String? = null, parent: String? = null, outcome: String? = null, vararg links: String): String = runBlocking {
        val id = library.create(title, project, parent = parent)
        val text = links.joinToString(" ", "Follows ") { formatLink(library.data.value.notes.getValue(it).title, it) }
        library.change(Op.PatchNote(id, JsonObject(mapOf("notes" to JsonPrimitive(text), "outcome" to (outcome?.let(::JsonPrimitive) ?: kotlinx.serialization.json.JsonNull)))))
        id
    }

    protected inner class Window(val scene: ImageComposeScene) {
        private var at = 0L
        fun draw() { repeat(12) { Snapshot.sendApplyNotifications(); at += 16_000_000; scene.render(at).close(); Thread.sleep(8) } }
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
        fun click(what: String, last: Boolean = false) { wait(what); draw(); click((if (last) nodes().last { n -> said(n).any { what in it } } else find(what)!!).boundsInRoot.center) }
        /** Writes in the field that has the keys, or in the only one there is to write in now. */
        fun type(text: String) = nodes().filter { it.config.getOrNull(SemanticsActions.SetText) != null }.last().config.getOrNull(SemanticsActions.SetText)!!.action!!(androidx.compose.ui.text.AnnotatedString(text)).also { draw() }
        fun keep(name: String) { System.getProperty("shots")?.let { dir -> File(dir).mkdirs(); draw(); scene.render(at).use { File(dir, "$name.png").writeBytes(it.encodeToData()!!.bytes) } } }
    }
    protected var dark = true
    protected fun window(content: @androidx.compose.runtime.Composable () -> Unit, then: Window.() -> Unit) =
        ImageComposeScene(1720, 1080, Density(1.5f)) { PervestigaTheme(dark) { CompositionLocalProvider(LocalTap provides 32.dp) { Row { Sidebar(desk, FocusRequester(), Modifier.width(248.dp)); content() } } } }.use { Window(it).apply { draw(); then() } }
}
