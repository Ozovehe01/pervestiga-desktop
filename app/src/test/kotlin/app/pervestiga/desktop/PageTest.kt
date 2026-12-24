package app.pervestiga.desktop

import app.pervestiga.core.cellsOf
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** What is written in the window is in the folder, and what another program writes there is in the window. */
class PageTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root by lazy { File(tmp.root, "Pervestiga") }
    private val library by lazy { Library(root, File(tmp.root, "own")).also { runBlocking { it.open() } } }
    private fun page() = runBlocking { Page(library.create("Rust"), library) }
    private val Page.cells get() = library.data.value.cellsOf(id)
    private fun Page.written(code: String) = add(code = code).let { cell(library.data.value.cells.getValue(it)) }
    private fun File.quiet() = apply { setLastModified(System.currentTimeMillis() - 60_000); parentFile.setLastModified(System.currentTimeMillis() - 60_000) }

    @Test fun whatIsWrittenIsInTheFolder() = runBlocking {
        val p = page()
        p.body.replace("Does salt speed it up?", 0)
        val c = p.written("")
        c.code.replaceAll("print('salt')"); c.edited()
        c.before.replace("Two nails.", 0)
        p.write()
        assertFalse(p.saved)
        p.flush()
        val folder = library.folder(p.id)
        assertEquals("print('salt')\n", File(folder, "cells").listFiles()!!.single { it.name.endsWith(".py") }.readText())
        assertTrue("Does salt speed it up?" in File(folder, "note.md").readText())
        assertEquals("Two nails.", p.cells.single().noteBefore)
    }

    @Test fun aChangeFromOutsideIsTakenInUnlessTheUserWroteThere() = runBlocking {
        val p = page()
        val c = p.written("a = 1")
        p.flush()
        val going = launch { p.follow() }
        val file = File(library.folder(p.id), "cells").listFiles()!!.single { it.name.endsWith(".py") }
        file.writeText("a = 2\n"); file.quiet()
        repeat(100) { if (c.code.text != "a = 2") delay(50) }
        assertEquals("a = 2", c.code.text)
        going.cancelAndJoin()
        // Changed there and here: what the user wrote stays.
        c.code.replaceAll("a = 3")
        file.writeText("a = 4\n"); file.quiet()
        library.inStep(p.id)
        p.write()
        assertEquals("a = 3", c.code.text)
    }

    @Test fun cellsKeepTheirPlaces() = runBlocking {
        val p = page()
        val b = p.add(code = "b"); val d = p.add(code = "d")
        val a = p.add(-1, "a"); val c = p.add(1, "c")
        assertEquals(listOf(a, b, c, d), p.cells.map { it.id })
        p.move(d, -1); p.move(a, -1); p.move(c, 1)
        assertEquals(listOf(a, b, d, c), p.cells.map { it.id })
        p.remove(b)
        p.flush()
        // Opened again, they are where they were.
        val again = Library(root, File(tmp.root, "own")).also { it.open() }
        assertEquals(listOf("a", "d", "c"), again.data.value.cellsOf(p.id).map { it.content })
    }
}
