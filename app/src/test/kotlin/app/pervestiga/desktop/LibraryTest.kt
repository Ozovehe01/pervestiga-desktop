package app.pervestiga.desktop

import app.pervestiga.core.Cell
import app.pervestiga.core.LastRun
import app.pervestiga.core.Op
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.cellsOf
import app.pervestiga.core.codeHash
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The notes are the folders: what is done to them in the app or anywhere else is seen on the other side. */
class LibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val root by lazy { File(tmp.root, "Pervestiga") }
    private val own by lazy { File(tmp.root, "own") }
    private fun library() = Library(root, own).also { runBlocking { it.open() } }
    private val Library.titles get() = data.value.notes.values.map { it.title }.sorted()
    private fun Library.id(title: String) = data.value.notes.values.single { it.title == title }.id
    private fun Library.add(note: String, name: String, code: String) {
        change(Op.CreateCells(listOf(Cell("cell-$name", Library.ME, note, name, "python", code, data.value.cellsOf(note).size, createdAt = "", updatedAt = ""))))
        runBlocking { inStep(note) }
    }
    /** Old enough not to be a file someone is still writing. */
    private fun File.quiet() = apply { setLastModified(System.currentTimeMillis() - 60_000); parentFile.setLastModified(System.currentTimeMillis() - 60_000) }

    @Test fun aNoteIsAFolder() = runBlocking {
        val lib = library()
        val project = lib.createProject("Steel")
        val a = lib.create("Annealing", project)
        val b = lib.create("Annealing", project)
        lib.create("What: if?")
        lib.add(a, "train.py", "print(1)")
        assertEquals("print(1)\n", File(root, "Steel/Annealing/cells/train.py").readText())
        assertEquals("# Annealing\n", File(root, "Steel/Annealing 2/note.md").readText())
        assertEquals("# What: if?\n", File(root, "What- if/note.md").readText())
        assertTrue(File(root, "Steel/Annealing/data").isDirectory)
        assertEquals(File(root, "Steel/Annealing 2"), lib.folder(b))
        // The app closed and opened again: the same notes and cells.
        val again = library()
        assertEquals(lib.data.value.notes.keys, again.data.value.notes.keys)
        assertEquals("print(1)", again.data.value.cellsOf(a).single().content)
        assertEquals("Steel", again.data.value.notes[a]!!.projectId)
    }

    @Test fun anExportGoesWhereTheUserSaid() {
        val lib = library()
        val html = app.pervestiga.core.ExportFormat.Html
        assertEquals("What-if.html", lib.exportName(runBlocking { lib.create("What if?") }, html))
        val dir = tmp.newFolder()
        assertEquals(File(dir, "a.HTML"), exportFile(File(dir, "a.HTML"), html)) // the system asked about it, if it was there
        assertEquals(File(dir, "a.b.html"), exportFile(File(dir, "a.b"), html))
        File(dir, "a.b.html").writeText("mine")
        assertEquals(File(dir, "a.b (2).html"), exportFile(File(dir, "a.b"), html))
    }

    @Test fun aFolderPutThereIsANote() = runBlocking {
        val lib = library()
        File(root, "Course/Week 1/cells").mkdirs()
        File(root, "Course/Week 1/note.md").apply { writeText("# Week one\n\nReadings.\n") }.quiet()
        File(root, "Course/Week 1/cells/a.py").apply { writeText("x = 1\n") }.quiet()
        File(root, "Course/papers").mkdirs() // only a folder
        lib.look()
        val note = lib.data.value.notes.values.single()
        assertEquals(listOf("Week one", "Readings.", "Course"), listOf(note.title, note.notes, note.projectId))
        assertEquals("x = 1", lib.data.value.cellsOf(note.id).single().content)
        assertEquals(listOf("Course"), lib.data.value.projects.map { it.id })
    }

    @Test fun aFolderRenamedOrMovedIsTheSameNote() = runBlocking {
        val lib = library()
        val a = lib.create("Annealing")
        lib.add(a, "train.py", "print(1)")
        File(root, "Annealing").renameTo(File(root, "Quenching"))
        lib.look()
        assertEquals(listOf(a), lib.data.value.notes.keys.toList())
        assertEquals("Quenching", lib.data.value.notes[a]!!.title) // it had the note's name, and has it still
        lib.inStep(a)
        assertEquals("# Quenching\n", File(root, "Quenching/note.md").readText())
        File(root, "Steel").mkdirs()
        File(root, "Quenching").renameTo(File(root, "Steel/Quenching"))
        lib.look()
        assertEquals("Steel", lib.data.value.notes[a]!!.projectId)
        assertEquals("cell-train.py", lib.data.value.cellsOf(a).single().id)
        // Moved while the app was closed.
        File(root, "Steel/Quenching").renameTo(File(root, "Quenching"))
        assertEquals(listOf(a to null), library().data.value.notes.values.map { it.id to it.projectId })
    }

    @Test fun aCopyIsAnotherNote() = runBlocking {
        val lib = library()
        val a = lib.create("Annealing")
        lib.add(a, "train.py", "print(1)")
        File(root, "Annealing").copyRecursively(File(root, "Annealing copy"))
        File(root, "Annealing copy").walk().filter { it.isFile }.forEach { it.quiet() }
        lib.look()
        assertEquals(2, lib.data.value.notes.size)
        assertEquals(listOf("print(1)", "print(1)"), lib.data.value.cells.values.map { it.content })
        assertEquals(lib.folder(a), File(root, "Annealing"))
    }

    @Test fun aFolderTakenAwayComesBackWhole() = runBlocking {
        val lib = library()
        val a = lib.create("Annealing")
        lib.add(a, "train.py", "print(1)")
        val aside = File(tmp.root, "aside")
        File(root, "Annealing").renameTo(aside)
        lib.look()
        assertEquals(emptyList<String>(), lib.titles)
        assertFalse(lib.inStep(a))
        assertFalse(File(root, "Annealing").exists()) // not made again behind the user's back
        aside.renameTo(File(root, "Annealing"))
        lib.look()
        assertEquals(a, lib.id("Annealing"))
        assertEquals("cell-train.py", lib.data.value.cellsOf(a).single().id)
    }

    /** Set up again after it was removed: with what the app kept of its own, and on a computer where that is gone too. */
    @Test fun theAppInstalledAgainHasItsNotes() = runBlocking {
        val lib = library()
        lib.createProject("Empty")
        val a = lib.create("Annealing", lib.createProject("Steel"))
        lib.create("Ideas")
        lib.change(Op.PatchNote(a, JsonObject(mapOf("notes" to JsonPrimitive("Slow cooling.")))))
        lib.add(a, "train.py", "print(1)")
        lib.add(a, "load.py", "x = 1")
        lib.change(Op.PatchCell("cell-train.py", JsonObject(mapOf("note_before" to JsonPrimitive("Expect one."), "note_after" to JsonPrimitive("It was.")))))
        val ran = LastRun(RunOutcome.Ok, "1\n", "", null, null, 5, "computer", codeHash("print(1)"), "2026-12-25T00:00:00Z")
        lib.alter { d -> d.copy(cells = d.cells + ("cell-train.py" to d.cells.getValue("cell-train.py").copy(lastRun = ran))) }
        lib.inStep(a)
        File(root, "Steel/Annealing/data/runs.csv").writeText("t\n1\n")

        val same = library()
        assertEquals(lib.data.value.notes, same.data.value.notes)
        assertEquals(lib.data.value.cellsOf(a), same.data.value.cellsOf(a))
        assertEquals(lib.data.value.projects, same.data.value.projects)

        own.deleteRecursively()
        root.walk().filter { it.isFile }.toList().forEach { it.quiet() }
        val again = library()
        assertEquals(listOf("Annealing", "Ideas"), again.titles)
        assertEquals(listOf("Empty", "Steel"), again.data.value.projects.map { it.id }.sorted())
        val note = again.data.value.notes.values.single { it.title == "Annealing" }
        assertEquals("Steel" to "Slow cooling.", note.projectId to note.notes)
        again.inStep(note.id) // as it is opened
        val cells = again.data.value.cellsOf(note.id)
        assertEquals(setOf("train.py" to "print(1)", "load.py" to "x = 1"), cells.map { it.filename to it.content }.toSet())
        assertEquals("Expect one." to "It was.", cells.single { it.filename == "train.py" }.let { it.noteBefore to it.noteAfter })
        assertEquals("t\n1\n", File(root, "Steel/Annealing/data/runs.csv").readText())
        assertEquals("1", File(root, "Steel/Annealing/results/train.txt").readText().trim())
        assertFalse(File(root, "Steel/Annealing/kept").exists())
    }

    /** The Store's app keeps its records with the notes: they are no note or project themselves, and say all of it again. */
    @Test fun recordsWithTheNotesAreNoNote() = runBlocking {
        val records = File(root, ".pervestiga")
        fun open() = Library(root, records).also { runBlocking { it.open() } }
        val lib = open()
        val a = lib.create("Annealing", lib.createProject("Steel"))
        lib.add(a, "train.py", "print(1)")
        lib.add(a, "load.py", "x = 1")
        assertTrue(records.isDirectory)
        lib.look()
        assertEquals(listOf("Annealing") to listOf("Steel"), lib.titles to lib.data.value.projects.map { it.id })
        val again = open()
        assertEquals(lib.data.value, again.data.value)
        assertEquals(listOf("train.py", "load.py"), again.data.value.cellsOf(a).map { it.filename })
    }

    @Test fun aNewTitleNamesTheFolder() = runBlocking {
        val lib = library()
        val a = lib.create("")
        assertTrue(File(root, "Untitled/note.md").isFile)
        lib.change(Op.PatchNote(a, JsonObject(mapOf("title" to JsonPrimitive("Tempering")))))
        lib.inStep(a)
        assertTrue(lib.place(a))
        assertEquals("# Tempering\n", File(root, "Tempering/note.md").readText())
        assertFalse(File(root, "Untitled").exists())
        lib.createProject("Steel")
        assertTrue(lib.place(a, "Steel"))
        assertEquals("Steel", lib.data.value.notes[a]!!.projectId)
        lib.look()
        assertEquals(listOf(a), lib.data.value.notes.keys.toList())
        assertTrue(File(root, "Steel/Tempering/note.md").isFile)
    }

    @Test fun filesBroughtToANoteAreItsData() = runBlocking {
        val lib = library()
        val a = lib.create("Annealing")
        val from = File(tmp.root, "sales.csv").apply { writeText("a,b") }
        val folder = File(tmp.root, "raw").apply { mkdirs(); File(this, "x.txt").writeText("x") }
        assertEquals(listOf("sales.csv", "raw"), lib.bring(a, listOf(from, folder)))
        assertEquals(listOf("sales 2.csv"), lib.bring(a, listOf(from))) // what is there already is never written over
        assertEquals(listOf("raw", "sales 2.csv", "sales.csv"), File(lib.folder(a), "data").list()!!.sorted())
        assertEquals("x", File(lib.folder(a), "data/raw/x.txt").readText())
        assertTrue(from.exists())
    }
}
