package app.pervestiga.ui

import org.junit.After
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer
import app.pervestiga.desktop.Site
import app.pervestiga.core.codeHash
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

/** An open note: its contents, its cells, the runs it had and its attempts. */
@OptIn(ExperimentalComposeUiApi::class)
class NotePaneTest : WindowTest() {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            asked += x.requestBody.readBytes().decodeToString()
            val path = x.requestURI.path
            val out = when {
                "token" in path -> """{"access_token":"t","expires_in":3600,"refresh_token":"r","user":{"id":"u","email":"ada@example.com"}}"""
                "profiles" in path -> """[{"username":"ada"}]"""
                path == "/api/fix" -> """{"code":"rate = 0.1\nloss = 1 / rate","summary":"The rate was zero, so nothing could be divided by it."}"""
                else -> "[]"
            }.encodeToByteArray()
            x.sendResponseHeaders(200, out.size.toLong()); x.responseBody.use { it.write(out) }
        }
        start()
    }
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    override val site get() = "http://127.0.0.1:${server.address.port}".let { Site(it, it, "key") }
    @After fun end() = server.stop(0)

    private fun ran(noteId: String, cell: String, at: String, outcome: RunOutcome = RunOutcome.Ok, error: String? = null, line: Int? = null, logged: Map<String, Double>? = null) = runBlocking {
        val code = library.data.value.cells.getValue(cell).content
        val run = LastRun(outcome, "", "", error, line, 1200, "computer", codeHash(code), at, null, logged?.mapValues { JsonPrimitive(it.value) })
        library.change(Op.PatchCell(cell, JsonObject(mapOf("last_run" to Json { encodeDefaults = true }.encodeToJsonElement(LastRun.serializer(), run)))))
        bench.log.keep(noteId, cell, code, run)
    }
    private fun write(id: String, text: String) = library.change(Op.PatchNote(id, JsonObject(mapOf("notes" to JsonPrimitive(text)))))
    private fun opened(then: Window.(androidx.compose.foundation.lazy.LazyListState) -> Unit) {
        val list = androidx.compose.foundation.lazy.LazyListState()
        window({ desk.page?.let { p -> androidx.compose.runtime.key(p.id) { NotePane(desk, p, list) } } }) { then(list) }
    }

    @Test fun whatTheRunsWere() {
        val id = note("Rust in salt water")
        write(id, "# Question\n\nDoes salt speed it up?\n\n## Method\n\nTwo nails, one week.")
        val page = Page(id, library)
        val cell = page.add(code = "salt = 1\nlog(loss=0.42, salt=salt)"); page.add(code = "print('done')")
        ran(id, cell, "2026-12-26T09:00:00.000Z", logged = mapOf("loss" to 0.42, "salt" to 1.0))
        library.change(Op.PatchCell(cell, JsonObject(mapOf("content" to JsonPrimitive("salt = 3\nlog(loss=0.31, salt=salt)")))))
        ran(id, cell, "2026-12-26T10:00:00.000Z", logged = mapOf("loss" to 0.31, "salt" to 3.0))
        desk.open(id)
        opened { list ->
            keep("note-top")
            click("Contents")
            wait("Method"); wait("Cell 2")
            keep("contents")
            click("Cell 2"); draw()
            assertEquals(2, list.firstVisibleItemIndex.coerceAtLeast(if (list.canScrollForward) 0 else 2))
            // To the end, where the runs and the attempts are.
            runBlocking { list.scrollToItem(4) }; draw()
            wait("Runs"); wait("0.31"); wait("0.42")
            keep("runs")
            click("Code of this run")
            wait("Code that ran"); wait("In the cell now")
            click("1 run"); wait("What putting it back changes")
            keep("ran-code")
            click("Put this code back"); draw()
            assertEquals("salt = 1\nlog(loss=0.42, salt=salt)", library.data.value.cells.getValue(cell).content)
        }
        dark = false
        opened { list ->
            runBlocking { list.scrollToItem(4) }; draw()
            click("New attempt")
            wait("The one change you")
            keep("new-attempt")
            wait("Add dropout 0.3")
            type("Twice the salt")
            click("Start")
            repeat(100) { if (desk.page?.id == id) draw() }
        }
        val new = desk.page!!.id
        assertEquals(id, library.data.value.notes.getValue(new).derivedFrom)
        assertTrue("Twice the salt" in library.data.value.notes.getValue(new).notes)
        opened { list ->
            runBlocking { list.scrollToItem(4) }; draw()
            wait("Rust in salt water (attempt 2)")
            keep("attempts")
        }
    }

    @Test fun aFailedCellAndItsFix() {
        val id = note("Learning rate")
        val cell = Page(id, library).add(code = "rate = 0\nloss = 1 / rate")
        ran(id, cell, "2026-12-26T09:00:00.000Z", RunOutcome.Error, "ZeroDivisionError: division by zero", 2)
        desk.open(id)
        opened {
            click("Suggest a fix"); draw()
            // Without the account it says what it is for, and goes on after.
            assertNotNull(desk.signingIn)
            assertTrue(asked.none { "rate" in it })
            runBlocking { bench.account.signIn("ada@example.com", "secret") }
            desk.signedIn(true)
            wait("The rate was zero")
            keep("fix")
            assertTrue(asked.any { "ZeroDivisionError" in it && "rate = 0" in it })
            click("Accept fix"); draw()
            assertEquals("rate = 0.1\nloss = 1 / rate", library.data.value.cells.getValue(cell).content)
        }
    }

    @Test fun whatIsImported() = runBlocking {
        val p = library.createProject("Course")
        val dir = File(tmp.root, "downloads").apply { mkdirs() }
        val book = File(dir, "week 1.ipynb").apply { writeText("""{"nbformat":4,"cells":[{"cell_type":"markdown","source":["# Title"]},{"cell_type":"code","source":["x = 1\n","print(x)"]}]}""") }
        val script = File(dir, "sim.R").apply { writeText("plot(1)") }
        val picture = File(dir, "a.png").apply { writeBytes(byteArrayOf(0, 1, 2, 0)) }
        desk.import(listOf(book, script, picture), p)
        val n = library.data.value.notes.getValue(desk.page!!.id)
        assertEquals("Course", n.projectId)
        val cells = library.data.value.cellsOf(n.id)
        assertEquals(listOf("python", "r"), cells.map { it.language })
        assertTrue("print(x)" in cells[0].content)
        assertEquals("a.png isn’t a text file.", desk.problem)
        assertEquals(2, File(library.folder(n.id), "cells").listFiles()!!.size)
        opened { keep("imported") }
    }
}
