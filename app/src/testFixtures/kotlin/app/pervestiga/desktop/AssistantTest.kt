package app.pervestiga.desktop

import app.pervestiga.core.AgentCall
import app.pervestiga.core.AgentReply
import app.pervestiga.core.AgentRequest
import app.pervestiga.core.AgentState
import app.pervestiga.core.Op
import app.pervestiga.core.Tty
import app.pervestiga.core.cellsOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** The Assistant in a note on this computer, in its own shell, with a server that says what the test wrote for it. */
abstract class AssistantTest(private val here: Computer) {
    @get:Rule val tmp = TemporaryFolder()
    private val computer = object : Computer by here {
        override val own get() = File(tmp.root, "own")
        override val records get() = own
        override val notes get() = File(tmp.root, "notes")
    }
    private val asked = CopyOnWriteArrayList<AgentRequest>()
    private fun bench(vararg steps: AgentReply) = Workbench(computer, CoroutineScope(SupervisorJob() + Dispatchers.Default)).also { b ->
        runBlocking { b.library.open() }
        val left = ArrayDeque(steps.toList())
        b.assistants.ask = { r -> asked += r; left.removeFirstOrNull() ?: AgentReply("Done.", finished = true) }
    }
    /** Long enough for a new computer: the first command of a note brings Python to it. */
    private fun until(what: () -> Boolean) = runBlocking { withTimeout(60_000) { while (!what()) delay(10) } }
    private fun does(vararg calls: AgentCall) = AgentReply("Working on it.", calls.toList(), done = false)
    private fun shell(command: String, interactive: Boolean? = null) = AgentCall("shell", command = command, about = "Testing", interactive = interactive)
    private fun Workbench.note() = runBlocking { library.create("Work") }
    /** Sends it, says yes to all it asks, and waits for its end. */
    private fun Assistant.go(text: String, yes: Boolean = true) { start(text); until { asking?.let { answer(yes) }; !working } }
    private fun Assistant.results() = asked.last().let { r -> r.steps.lastOrNull()?.results ?: r.results.orEmpty().map { it.text } }

    @Test fun aCommandRunsInTheNoteAndIsUndone() {
        val b = bench(does(shell("echo new > made.txt; echo changed > data/table.csv; mkdir sub; cd sub; echo é")), does(shell("exit 3")))
        val id = b.note()
        val dir = b.library.folder(id)
        File(dir, "data/table.csv").writeText("first\n")
        val a = b.assistants.of(id)
        a.start("go")
        until { a.asking != null }
        assertFalse(File(dir, "made.txt").exists()) // nothing before the user says so
        assertEquals(Wish.Kind.Command, a.asking!!.wish.kind)
        until { a.asking?.let { a.answer(true) }; !a.working }
        assertTrue(a.items.last().state.toString(), a.items.last().state is AgentState.Done)
        assertTrue("new" in File(dir, "made.txt").readText())
        val said = asked.flatMap { r -> r.steps.flatMap { it.results } + r.results.orEmpty().map { it.text } }.joinToString("\n")
        assertTrue(said, "é" in said && Regex("Folder: .*sub").containsMatchIn(said) && "Exit code 3" in said && "made.txt" in said)
        a.undo(a.items.last())
        until { a.items.last().undone == "done" }
        assertFalse(File(dir, "made.txt").exists())
        assertEquals("first\n", File(dir, "data/table.csv").readText())
        // The conversation is there when the app is opened again.
        val again = bench().assistants.of(id)
        assertEquals("go", again.turns.single().request)
        assertEquals(true, again.turns.single().answer.undone)
    }

    @Test fun noMeansNo() {
        val b = bench(does(shell("echo x > made.txt")))
        val id = b.note()
        b.assistants.of(id).go("go", yes = false)
        assertFalse(File(b.library.folder(id), "made.txt").exists())
        assertTrue("didn't allow" in asked.flatMap { r -> r.steps.flatMap { it.results } + r.results.orEmpty().map { it.text } }.joinToString())
    }

    @Test fun alwaysIsForThisNoteAndNotForOtherFiles() {
        val away = File(tmp.root, "private.txt").apply { writeText("secret") }
        val b = bench(does(shell("echo one")), does(shell("echo two > two.txt")), does(AgentCall("read_file", path = away.path)))
        val id = b.note()
        val a = b.assistants.of(id)
        a.start("go")
        until { a.asking != null }
        a.answer(true, always = true)
        until { a.asking?.wish?.kind == Wish.Kind.Reading }
        assertTrue(File(b.library.folder(id), "two.txt").exists())
        assertEquals(away.path, a.asking!!.wish.what)
        a.answer(false)
        until { !a.working }
        assertTrue(asked.none { r -> "secret" in r.toString() })
        assertTrue(id in bench().assistants.choices.value.freely)
        assertTrue(b.note() !in b.assistants.choices.value.freely)
    }

    @Test fun itWritesInTheNoteAndUndoLeavesTheUsersWords() {
        val b = bench(
            does(AgentCall("add_cell", language = "python", code = "print(1)"), AgentCall("write_note", after = "", text = "It printed one."), AgentCall("write_file", path = "src/tool.py", text = "x = 1\n")),
            does(AgentCall("edit_file", path = "src/tool.py", find = "x = 1", replace = "x = 2"), AgentCall("write_file", path = "note.md", text = "gone")),
        )
        val id = b.note()
        b.library.change(Op.PatchNote(id, JsonObject(mapOf("notes" to JsonPrimitive("My own words.")))))
        val a = b.assistants.of(id)
        a.go("go")
        val d = b.library.data.value
        assertEquals("print(1)", d.cellsOf(id).single().content)
        assertTrue("It printed one." in d.notes.getValue(id).notes && "My own words." in d.notes.getValue(id).notes)
        assertEquals("x = 2\n", File(b.library.folder(id), "src/tool.py").readText())
        assertTrue("My own words." in File(b.library.folder(id), "note.md").readText())
        a.undo(a.items.last())
        until { a.items.last().undone == "done" }
        assertEquals("My own words.", b.library.data.value.notes.getValue(id).notes.trim())
        assertTrue(b.library.data.value.cellsOf(id).isEmpty())
        assertFalse(File(b.library.folder(id), "src/tool.py").exists())
    }

    /** What the user changes while it works is theirs: Undo doesn't touch it. */
    @Test fun undoLeavesWhatTheUserDidMeanwhile() {
        val b = bench(does(shell("echo a > a.txt")), does(shell("echo b > b.txt")))
        val id = b.note()
        val dir = b.library.folder(id)
        val a = b.assistants.of(id)
        a.start("go")
        until { a.asking != null }; val first = a.asking; a.answer(true)
        until { a.asking != null && a.asking !== first }
        File(dir, "mine.txt").writeText("mine")
        b.library.change(Op.PatchNote(id, JsonObject(mapOf("notes" to JsonPrimitive("Typed meanwhile.")))))
        a.answer(true)
        until { !a.working }
        a.undo(a.items.last())
        until { a.items.last().undone == "done" }
        assertFalse(File(dir, "a.txt").exists() || File(dir, "b.txt").exists())
        assertEquals("mine", File(dir, "mine.txt").readText())
        assertEquals("Typed meanwhile.", b.library.data.value.notes.getValue(id).notes)
    }

    @Test fun stopEndsWhatRuns() {
        val b = bench(does(shell("echo on > on.txt; sleep 300")))
        val id = b.note()
        val a = b.assistants.of(id)
        a.start("go")
        val before = ProcessHandle.current().descendants().toList().toSet()
        until { a.asking?.let { a.answer(true) }; File(b.library.folder(id), "on.txt").isFile }
        val its = ProcessHandle.current().descendants().toList() - before
        assertTrue(its.isNotEmpty())
        assertTrue(b.busy(id))
        a.stop()
        until { !a.working && its.none { it.isAlive } }
        assertTrue(a.items.last().state is AgentState.Stopped)
        until { !b.busy(id) }
    }

    @Test fun aProgramThatAsksIsTypedTo() = runBlocking {
        val b = bench()
        val id = b.note()
        val m = b.assistants.of(id).note.machine
        val r = m.run(if (here.system.startsWith("Windows")) "\$n = Read-Host 'Name?'; echo \"Hello \$n\"" else "read -p 'Name? ' n; echo \"Hello \$n\"", 3.0, null, null, Tty(100, 30), 0, null)
        var text = r.text
        var at = r.at
        suspend fun more(what: String) = try { withTimeout(30_000) { while (what !in text) m.poll(r.job, at, 1.0, null).let { text += it.text; at = it.at; check(it.done == null || what in text) { "$text ${it.done}" } } } } catch (e: kotlinx.coroutines.TimeoutCancellationException) { error("not $what in: $text | ${b.shells.all.value[id]?.map { s -> s.problem.value to synchronized(s.screen) { s.screen.text() } }}") }
        more("Name?")
        assertEquals(1, b.shells.all.value[id]!!.size) // the user sees it, and can type too
        m.type(r.job, "Ada\r")
        more("Hello Ada")
        until { m.running.value.isEmpty() && b.shells.all.value[id].isNullOrEmpty() }
        assertEquals(0, m.poll(r.job, at, 1.0, null).done!!.exit)
    }

    @Test fun aRequestGoesOnWhereTheAppWasClosed() {
        val b = bench(does(shell("echo a > a.txt")), does(shell("echo b > b.txt")))
        val id = b.note()
        val a = b.assistants.of(id)
        a.start("go")
        until { a.asking != null }; val first = a.asking; a.answer(true)
        until { a.asking != null && a.asking !== first }
        b.assistants.leave()
        until { !a.working }
        val c = bench()
        val again = c.assistants.of(id)
        again.resume()
        assertTrue(again.working)
        until { !again.working }
        assertTrue(again.items.last().state is AgentState.Done)
        again.undo(again.items.last())
        until { again.items.last().undone == "done" }
        assertFalse(File(c.library.folder(id), "a.txt").exists())
    }

    @Test fun whatIsKnownOfTheNoteIsInItsFolder() = runBlocking {
        val b = bench()
        val id = b.note()
        val n = b.assistants.of(id).note
        assertNull(n.computer().memory)
        File(b.library.folder(id), MEMORY_FILE).writeText("Use the 2019 split.\n")
        assertEquals("Use the 2019 split.", n.computer().memory)
        n.standards("Report AUROC.")
        n.standards("Report AUROC and calibration.")
        assertEquals("Use the 2019 split.\n\n## Standards (Referee research)\n\nReport AUROC and calibration.\n", File(b.library.folder(id), MEMORY_FILE).readText())
        assertEquals("a\n\n## Standards (Referee research)\n\nnew\n\n## Mine\nb\n", withStandards("a\n\n## Standards (Referee research)\n\nold\n\n## Mine\nb", "new"))
    }

    @Test fun aLinkOutOfTheFolderIsOutside() = runBlocking {
        val b = bench()
        val id = b.note()
        val m = b.assistants.of(id).note.machine
        val away = File(tmp.root, "away").apply { mkdirs() }
        java.nio.file.Files.createSymbolicLink(File(b.library.folder(id), "link").toPath(), away.toPath())
        assertNull(m.inside("link/x.txt")); assertNull(m.inside("../x.txt")); assertNull(m.inside("."))
        assertEquals("data/x.txt", m.inside("data/x.txt"))
        // A link to what isn't there yet would make it there.
        java.nio.file.Files.createSymbolicLink(File(b.library.folder(id), "later").toPath(), File(tmp.root, "none.txt").toPath())
        assertNull(m.inside("later"))
        if (here.system.startsWith("Windows")) {
            assertEquals(0, ProcessBuilder("cmd", "/c", "mklink", "/J", File(b.library.folder(id), "joined").path, away.path).start().waitFor())
            assertNull(m.inside("joined/x.txt"))
            File(away, "theirs.txt").writeText("theirs")
            val mark = m.mark("before")
            val (_, end) = m.run("echo one > joined/theirs.txt", 30.0, null, mark, null, 0, null).let { r -> var o = r; while (o.done == null) o = m.poll(r.job, o.at, 1.0, null); "" to o }
            assertTrue("one" in File(away, "theirs.txt").readText())
            assertEquals(emptyList<Any>(), end.files) // not the note's: neither said nor undone to be
        }
        assertNotNull(m.inside(File(b.library.folder(id), "a b.txt").path))
    }
}
