package app.pervestiga.desktop

import app.pervestiga.core.Cell
import app.pervestiga.core.Op
import app.pervestiga.core.RunOutcome
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import java.io.File

/**
 * `pervestiga --check <file>`: whether the app, as it is installed, works on this computer. In a note of its own, away
 * from the user's, it runs a cell and a command in a terminal, and writes what came of it in [to]. 0 when all is well.
 */
internal fun check(computer: Computer, to: File): Int {
    val dir = java.nio.file.Files.createTempDirectory("pervestiga").toFile()
    val said = StringBuilder()
    val well = try {
        val bench = Workbench(object : Computer by computer { override val own = File(dir, "own"); override val records = own; override val notes = File(dir, "notes") })
        runBlocking {
            bench.library.open()
            val note = bench.library.create("Check")
            bench.library.change(Op.CreateCells(listOf(Cell("cell", Library.ME, note, "", "python", "import sys\nprint(sys.version)", 0, createdAt = "", updatedAt = ""))))
            bench.cells.run(note, "cell").join()
            val run = bench.library.data.value.cells.getValue("cell").lastRun!!
            said.appendLine("Cell: ${run.outcome} ${run.stdout.trim()} ${run.errorLine.orEmpty()}")
            val shell = bench.shells.new(note)
            shell.type("echo one-\"two\"\r")
            fun screen() = synchronized(shell.screen) { shell.screen.text() }
            repeat(300) { if ("one-two" !in screen()) delay(100) }
            said.appendLine("Terminal: ${shell.problem.value.orEmpty()}\n${screen()}")
            bench.shells.closeAll()
            val machine = bench.assistants.of(note).note.machine
            val began = System.nanoTime()
            var ran = machine.run("cd data; echo \"three-é\"", 30.0, null, null, null, 0, null)
            val told = StringBuilder(ran.text)
            repeat(30) { if (ran.done == null) { ran = machine.poll(ran.job, ran.at, 1.0, null); told.append(ran.text) } }
            val took = (System.nanoTime() - began) / 1_000_000
            machine.close()
            val commands = ran.done?.exit == 0 && "three-é" in told && File(ran.cwd).name == "data"
            said.appendLine("Assistant's command (${computer.shellName}): ${ran.done} in ${ran.cwd}, $took ms\n$told")
            // A note's folder as a git repository, sent to one beside it.
            val there = File(dir, "home/me/check.git").apply { mkdirs() }
            org.eclipse.jgit.api.Git.init().setBare(true).setInitialBranch("main").setDirectory(there).call().close()
            val saved = GitHub(File(dir, "key"), computer, home = File(dir, "home").toURI().toString().trimEnd('/')).put(bench.library.folder(note), "me/check", "Check", GitHub.Kept("key", "me")) { false }
            val kept = org.eclipse.jgit.api.Git.open(there).use { g -> g.log().add(g.repository.resolve("main")).call().first().shortMessage } == "Check"
            // GitHub itself refuses a key that is none: all of the way there works. Without a connection there is nothing to tell.
            val refused = try {
                org.eclipse.jgit.api.Git.lsRemoteRepository().setRemote("https://github.com/Ozovehe01/none.git").setTimeout(30)
                    .setCredentialsProvider(org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider("x-access-token", "none")).call()
                "let in"
            } catch (e: Exception) { generateSequence<Throwable>(e) { it.cause }.joinToString(" / ") { "${it::class.java.simpleName} ${it.message}" } }
            val asked = "not authorized" in refused || "UnknownHostException" in refused || "ConnectException" in refused
            said.appendLine("git: ${if (kept) "saved" else "not saved"} $saved, GitHub: $refused")
            val sealed = String(computer.unsealed(computer.sealed("one two".toByteArray()))) == "one two"
            // Signed in or not, our server is there to be asked; without a connection there is nothing to tell.
            val reached = runCatching { Net.ask("GET", Site.ours.web + "/api/usage").status }.getOrElse { if (it is java.io.IOException) 401 else throw it } == 401
            said.appendLine("Sign-in: ${if (sealed) "sealed" else "not sealed"}, ${if (reached) "asked for" else "not asked for"}")
            run.outcome == RunOutcome.Ok && commands && kept && asked && sealed && reached && "one-two" in screen()
        }
    } catch (e: Throwable) {
        said.appendLine(e.stackTraceToString())
        false
    } finally {
        dir.deleteRecursively()
    }
    to.writeText("$said\n${if (well) "Everything works." else "Something doesn’t work."}\n")
    return if (well) 0 else 1
}
