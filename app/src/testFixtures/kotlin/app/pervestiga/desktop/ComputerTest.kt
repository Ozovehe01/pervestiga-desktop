package app.pervestiga.desktop

import app.pervestiga.core.Cell
import app.pervestiga.core.LastRun
import app.pervestiga.core.Op
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.ShellOutput
import app.pervestiga.core.Tty
import app.pervestiga.core.cellsOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

/** What has to work on every system, tried on the real one: its own shell, its own Python, its own files. */
abstract class ComputerTest(private val computer: Computer) {
    private val dir = java.nio.file.Files.createTempDirectory("pervestiga").toFile().canonicalFile
    private val computerNotes = File(dir, "My notes") // a space, as in many people's folders
    private val bench = Workbench(object : Computer by computer {
        override val own = File(dir, "own")
        override val records get() = own
        override val notes = computerNotes
    })
    private lateinit var note: String
    /** What the tests themselves run in has its own (a console, on Windows). */
    private val there = ProcessHandle.current().descendants().map { it.pid() }.toList().toSet()

    @Before fun open() = runBlocking { bench.library.open(); note = bench.library.create("Année 1") }
    @After fun close() {
        bench.shells.closeAll()
        dir.deleteRecursively()
        // What a note's cells and terminals ran ends with them.
        assertEquals(emptyList<String>(), left())
    }

    /** What the app has started, and is running still; waits a little for it to end. */
    private fun left(seconds: Int = 10): List<String> {
        fun now() = ProcessHandle.current().descendants().filter { it.isAlive && it.pid() !in there }.map { "${it.pid()}, since ${it.info().startInstant().orElse(null)}, of ${it.parent().map { p -> p.pid() }.orElse(0)}: ${it.info().command().orElse("?")} ${it.info().commandLine().orElse("")}" }.toList()
        repeat(seconds * 10) { if (now().isEmpty()) return emptyList(); Thread.sleep(100) }
        return now()
    }

    private fun run(code: String): LastRun = runBlocking {
        val lib = bench.library
        val id = UUID.randomUUID().toString()
        lib.change(Op.CreateCells(listOf(Cell(id, Library.ME, note, "", "python", code, lib.data.value.cellsOf(note).size, createdAt = "", updatedAt = ""))))
        bench.cells.run(note, id).join()
        lib.data.value.cells.getValue(id).lastRun!!
    }
    private fun LastRun.said() = "$outcome\n$stdout\n$stderr\n${errorLine.orEmpty()}"

    private fun Shell.text() = synchronized(screen) { screen.text() } + problem.value.orEmpty()
    private fun Shell.until(what: String, seconds: Int = 120, sees: (String) -> Boolean) = runBlocking {
        repeat(seconds * 10) { if (sees(text())) return@runBlocking; delay(100) }
        throw AssertionError("The terminal never showed $what:\n${text()}")
    }

    /** Until the command ends, or [sees]: all it printed, and how it ended. */
    private suspend fun LocalMachine.watch(first: ShellOutput, sees: (String) -> Boolean = { false }): Pair<String, ShellOutput> {
        var o = first
        val text = StringBuilder(o.text)
        repeat(120) { if (o.done == null && !sees(text.toString())) { o = poll(first.job, o.at, 1.0, null); text.append(o.text) } }
        return text.toString() to o
    }

    /** What the Assistant runs: this system's own shell, in the note's folder, with the note's own Python. */
    @Test fun theAssistantsCommandsRunHere() = runBlocking {
        assertEquals(RunOutcome.Ok, run("print(1)").outcome) // the note has its Python
        val folder = bench.library.folder(note)
        val m = bench.assistants.of(note).note.machine
        try {
            val mark = m.mark("before")
            val (said, first) = m.watch(m.run("cd data; echo \"é ✓\"; echo one > made.txt; exit 3", 60.0, null, mark, null, 0, null))
            assertEquals(said, 3, first.done?.exit)
            assertTrue(said, "é ✓" in said)
            assertEquals(File(folder, "data").path, File(first.cwd).canonicalPath)
            assertEquals(listOf("data/made.txt"), first.files?.map { it.path })
            // The next one begins where that one ended.
            val (where, second) = m.watch(m.run("python -c \"import os, sys; print(os.path.basename(os.getcwd()), sys.prefix)\"", 60.0, null, null, null, 0, null))
            assertEquals(where, "data ${File(folder, ".venv").path}", where.trim())
            assertEquals(where, 0, second.done?.exit)
            m.undo(mark, listOf("data/made.txt"))
            assertFalse(File(folder, "data/made.txt").exists())
            // A command that doesn't exist says so.
            val (none, bad) = m.watch(m.run("no-such-program-here", 60.0, null, null, null, 0, null))
            assertTrue("$none ${bad.done}", "no-such-program-here" in none && bad.done?.exit != 0)
            // One that asks something is typed to, in a terminal the user sees.
            val asks = m.run("python -c \"print('Hello', input('Name? '))\"", 5.0, null, null, Tty(100, 30), 0, null)
            val (asked, now) = m.watch(asks) { "Name?" in it }
            assertTrue(asked, "Name?" in asked)
            m.type(asks.job, "Ada\r")
            val (greeted, end) = m.watch(m.poll(asks.job, now.at, 1.0, null))
            assertTrue(greeted, "Hello Ada" in greeted)
            assertEquals(0, end.done?.exit)
            // Stopped: it ends, with what it started (the end of the test looks for what is left).
            val long = m.run("python -c \"import time; print('on', flush=True); time.sleep(300)\"", 1.0, null, null, null, 0, null)
            m.watch(long) { "on" in it }
            assertEquals("stopped", m.stop(long.job).done?.why)
        } finally { m.close() }
    }

    @Test fun cellsRunWithTheNotesOwnPython() {
        val folder = bench.library.folder(note)
        val first = run("import os, sys\nprint(sys.prefix)\nprint(os.getcwd(), 'é ✓')\nopen('data/x.txt', 'w').write('é ✓')")
        assertEquals(first.said(), RunOutcome.Ok, first.outcome)
        assertEquals(first.said(), listOf(File(folder, ".venv").path, "${folder.path} é ✓"), first.stdout.lines().take(2))
        assertEquals("é ✓", File(folder, "data/x.txt").readText())

        // A library everyone uses is there when it is first needed, and a figure is kept beside the cells.
        val figure = run("import matplotlib.pyplot as plt\nplt.plot([1, 2, 3])\nplt.title('Growth')\nplt.show()")
        assertEquals(figure.said(), RunOutcome.Ok, figure.outcome)
        assertEquals("Growth", figure.outputs!!.items.single().title)
        assertEquals(listOf("figure-1.pdf", "figure-1.png", "figure-1.svg"), File(folder, "results/cell-2").list()!!.sorted())
        assertTrue(File(bench.library.made(note, figure.outputs!!.dir), figure.outputs!!.items.single().files.getValue("png")).isFile)

        // The whole note as a file, its figure and what was printed in it.
        runBlocking {
            val png = File(folder, "results/cell-2/figure-1.png").readBytes()
            val book = String(bench.library.exported(note, app.pervestiga.core.ExportFormat.Ipynb))
            assertTrue(java.util.Base64.getEncoder().encodeToString(png) in book && "é ✓" in book)
            assertTrue("plt.title" in String(bench.library.exported(note, app.pervestiga.core.ExportFormat.Html)))
            val zip = java.util.zip.ZipInputStream(bench.library.exported(note, app.pervestiga.core.ExportFormat.Md).inputStream())
            assertTrue(generateSequence { zip.nextEntry }.map { it.name to zip.readBytes() }.toList().any { it.first.endsWith(".png") && it.second.contentEquals(png) })
        }

        // Jupyter's own way to install and to run a command.
        val missing = run("import humanize")
        assertEquals("ModuleNotFoundError: No module named 'humanize'", missing.errorLine)
        val pip = run("!pip install humanize==4.12.0")
        assertTrue(pip.said(), "Successfully installed humanize-4.12.0" in pip.stdout)
        assertEquals("1.0 MB\n", run("import humanize\nprint(humanize.naturalsize(1e6))").stdout)
        val lines = run("x = 'there'\n!echo hello {x}\nfound = !echo a\nprint(found)\n%cd data\n!python -c \"import os; print(os.path.basename(os.getcwd()))\"")
        assertEquals(lines.said(), RunOutcome.Ok, lines.outcome)
        assertEquals(lines.said(), listOf("hello there", "['a']"), lines.stdout.lines().take(2))
        assertEquals(lines.said(), "data", lines.stdout.trim().lines().last())

        val wrong = run("print('a')\n1 / 0")
        assertEquals(RunOutcome.Error to 2, wrong.outcome to wrong.line)
        assertTrue(wrong.said(), "ZeroDivisionError" in wrong.errorLine!!)
    }

    /** Another program changes the note's folder: what depends on it runs again, and nothing else does. */
    @Test fun whatChangesInTheFolderRunsByItself() = runBlocking {
        val lib = bench.library
        val page = Page(note, lib)
        var on = true
        val open = listOf(launch { page.follow() }, launch { bench.auto.follow(note, { on }) { page.writing } })
        fun cells() = lib.data.value.cellsOf(note)
        fun file(id: String) = File(lib.folder(note), "cells").listFiles().orEmpty().single { it.isFile && it.readText().contains(id) }
        suspend fun until(what: String, sees: () -> Boolean) { repeat(300) { if (sees()) return; delay(100) }; throw AssertionError("$what:\n" + cells().joinToString("\n") { "${it.content} -> ${it.lastRun?.said()}" }) }
        try {
            File(lib.folder(note), "data").mkdirs()
            val data = File(lib.folder(note), "data/x.txt").apply { writeText("ten") }
            assertEquals(RunOutcome.Ok, run("# first\nrate = 1\nprint('rate', rate)").outcome)
            assertEquals("ten", run("# reads\nprint(open('data/x.txt').read())").stdout.trim())
            val alone = run("# alone\nprint('alone')").ranAt
            until("The cells never got to their files") { File(lib.folder(note), "cells").listFiles().orEmpty().count { it.isFile } == 3 }
            fun said(id: String) = cells().single { it.content.contains(id) }.lastRun?.stdout.orEmpty().trim()

            file("# first").run { writeText(readText().replace("rate = 1", "rate = 2")) }
            until("A changed cell didn't run") { said("# first") == "rate 2" }
            data.writeText("eleven")
            until("A cell whose data changed didn't run") { said("# reads") == "eleven" }
            // Twice more, each time in the very moment the result is there. More than that at once is taken for cells that set each other off (core AutoRun).
            for (word in listOf("twelve", "thirteen")) {
                data.writeText(word)
                withTimeout(30_000) { while (said("# reads") != word) delay(1) }
            }
            delay(4_000)
            data.writeText("eleven")
            until("A cell whose data changed back didn't run") { said("# reads") == "eleven" }
            File(lib.folder(note), "cells/added.py").writeText("# added\nprint('new')\n")
            until("A new cell didn't run") { cells().any { it.content.contains("# added") } && said("# added") == "new" }

            // While it is typed, no; once the user is done, yes.
            val c = page.cell(cells().single { it.content.contains("# first") })
            c.code.replaceAll("# first\nprint('typed')"); c.edited()
            delay(5_000)
            assertEquals("rate 2", said("# first"))
            c.writing = false
            until("What was typed didn't run") { said("# first") == "typed" }

            on = false
            data.writeText("twelve")
            delay(5_000)
            assertEquals("eleven", said("# reads"))
            on = true
            until("Turned on again, it didn't catch up") { said("# reads") == "twelve" }
            assertEquals(alone, cells().single { it.content.contains("# alone") }.lastRun!!.ranAt)
        } finally { open.forEach { it.cancel() } }
    }

    @Test fun aStoppedCellLeavesNothingRunning() = runBlocking {
        val lib = bench.library
        lib.change(Op.CreateCells(listOf(Cell("c", Library.ME, note, "", "python", "import subprocess, sys, time\nprint('on', flush=True)\nsubprocess.run([sys.executable, '-c', 'import time; time.sleep(300)'])", 0, createdAt = "", updatedAt = ""))))
        val job = bench.cells.run(note, "c")
        repeat(1200) { if (bench.cells.going.value["c"]?.printed.orEmpty().isEmpty()) delay(100) }
        delay(1_000)
        assertTrue("${bench.cells.going.value}", left(0).isNotEmpty())
        bench.cells.stop("c")
        job.join()
        assertEquals(RunOutcome.Stopped, lib.data.value.cells.getValue("c").lastRun!!.outcome)
        assertEquals("on\n", lib.data.value.cells.getValue("c").lastRun!!.stdout)
        assertEquals(emptyList<String>(), left())
        assertNull(bench.cells.going.value["c"])
    }

    @Test fun theTerminalIsTheUsersOwnInTheNotesFolder() {
        val folder = bench.library.folder(note)
        val shell = bench.shells.new(note, Tty(200, 30))
        shell.type("python -c \"import os, sys; print('at', os.getcwd(), sys.prefix, sys.stdout.isatty(), os.get_terminal_size().columns)\"\r")
        shell.until("where it is") { "at ${folder.path} ${File(folder, ".venv").path} True 200" in it.replace("\n", "") }
        shell.resize(Tty(150, 40))
        shell.type("python -c \"import os; print('now', *os.get_terminal_size())\"\r")
        shell.until("its new size") { "now 150 40" in it }
        // What is installed there is there for the cells.
        shell.type("pip install humanize==4.12.0\r")
        shell.until("pip's end") { "Successfully installed humanize-4.12.0" in it }
        assertEquals("1.0 MB\n", run("import humanize\nprint(humanize.naturalsize(1e6))").stdout)
        // A program that asks is answered, and one that is running can be stopped.
        shell.type("python -c \"print('hello', input('name? '))\"\r")
        shell.until("a question") { it.trimEnd().endsWith("name?") }
        shell.type("Ada\r")
        shell.until("the answer") { "hello Ada" in it }
        shell.type("python -c \"import time; print('waiting'); time.sleep(300)\"\r")
        shell.until("it wait") { Regex("(?m)^waiting").containsMatchIn(it) }
        shell.type("\u0003")
        shell.until("it stop") { "KeyboardInterrupt" in it }
        // Windows drops what is typed while Ctrl C is being heard: the next command is for the prompt, once it is back.
        shell.until("the prompt again") { "KeyboardInterrupt" in it && it.substringAfterLast("KeyboardInterrupt").isNotBlank() }
        shell.type("exit\r")
        runBlocking { repeat(100) { if (!shell.ended.value) delay(100) } }
        assertTrue(shell.text(), shell.ended.value)
    }

    @Test fun aNoteThatWasRenamedGoesOnWorking() = runBlocking {
        run("!pip install humanize==4.12.0")
        val before = bench.library.folder(note)
        bench.library.rename(note, "Second name")
        assertTrue(bench.library.place(note))
        assertFalse(before.exists())
        assertEquals("1.0 MB\n", run("import humanize\nprint(humanize.naturalsize(1e6))").stdout)
        val pip = run("!pip --version")
        assertTrue(pip.said(), File(bench.library.folder(note), ".venv").path in pip.stdout)
    }

    @Test fun aNoteInUseIsLeftWhereItIsUntilItIsFree() = runBlocking {
        val lib = bench.library
        val before = lib.folder(note)
        val shell = bench.shells.new(note)
        assertFalse(shell.used) // only looked at so far: that keeps nothing in its place
        lib.rename(note, "Second name")
        bench.settle(note)
        assertEquals(File(computerNotes, "Second name"), lib.folder(note))
        assertFalse(before.exists())

        val used = bench.shells.new(note)
        used.type("python -c \"print('name', '?'); input()\"\r")
        used.until("a question") { "name ?" in it }
        assertTrue(used.busy)
        assertTrue(used.running, "python" in used.running.orEmpty())
        lib.rename(note, "Third name")
        bench.settle(note)
        assertEquals("Second name", lib.folder(note).name)
        assertEquals("Something is still running in this note. Stop it first.", bench.move(note, null))
        used.type("\r")
        repeat(100) { if (used.busy) delay(100) }
        assertNull(used.running)
        bench.close(note, used)
        assertEquals("Third name", lib.folder(note).name)

        // Deleted, it can be taken back from where the system keeps such things.
        if (java.awt.GraphicsEnvironment.isHeadless() || !java.awt.Desktop.getDesktop().isSupported(java.awt.Desktop.Action.MOVE_TO_TRASH)) return@runBlocking
        val folder = lib.folder(note)
        assertNull(bench.delete(note))
        assertFalse(folder.exists())
        assertFalse(note in lib.data.value.notes)
    }
}
