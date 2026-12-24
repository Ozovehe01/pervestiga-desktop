package app.pervestiga.desktop

import app.pervestiga.core.Screen
import app.pervestiga.core.TerminalAnswers
import app.pervestiga.core.Tty
import com.pty4j.PtyProcess
import com.pty4j.PtyProcessBuilder
import com.pty4j.WinSize
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.LinkedBlockingQueue

/**
 * One terminal: the user's own shell, in the note's folder, with the note's Python in use. It is a terminal as any
 * other on the computer: every program works in it, with the sign-ins the user already has.
 */
class Shell internal constructor(private val computer: Computer, private val environments: Environments, private val folder: File, private val work: File, val number: Int, size: Tty, private val scope: CoroutineScope, /** One program of the Assistant's instead of the shell. */ private val program: Program? = null) {
    /** A program to run in it: how it starts, where, what is told of its output, and what it is called. */
    class Program(val start: ShellStart, val at: File, val name: String, val heard: (String) -> Unit)
    /** What it is called when it isn't the user's shell. */
    val name: String? get() = program?.name
    /** How its program ended, once it has; null when it was closed. */
    @Volatile var exit: Int? = null; private set
    /** What it shows. Held (synchronized) while it is read or written. */
    val screen = Screen(size.columns, size.lines)
    /** Goes up each time the screen has changed. */
    val drawn: StateFlow<Long> get() = draws
    private val draws = MutableStateFlow(0L)
    /** Its shell has ended: it takes nothing more. */
    val ended: StateFlow<Boolean> get() = over
    private val over = MutableStateFlow(false)

    /** What is done before the shell can start (the note's Python, the first time). Said beside the screen, which is the shell's alone. */
    val getting: StateFlow<String?> get() = doing
    private val doing = MutableStateFlow<String?>(null)
    /** What went wrong, in words. */
    val problem: StateFlow<String?> get() = wrong
    private val wrong = MutableStateFlow<String?>(null)

    @Volatile private var size = size
    /** Its view has said how large it is. */
    @Volatile var sized = false; private set
    @Volatile private var process: PtyProcess? = null
    @Volatile private var closed = false
    private val answers = TerminalAnswers()
    /** What is typed, in its order; also what is typed before the shell is there. */
    private val keys = LinkedBlockingQueue<ByteArray>()

    /** The user has written in it. */
    @Volatile var used = program != null; private set
    /** The note's Python is made when the terminal is first written in, not for whoever only looks: the first line waits for it. */
    private val python = scope.async(Dispatchers.IO, CoroutineStart.LAZY) {
        try {
            environments.make(folder) { doing.value = it }
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            wrong.value = e.message // a terminal without the note's Python is still a terminal
        } finally { doing.value = null }
    }

    internal fun start() = scope.launch(Dispatchers.IO) {
        // Its view knows how large it is in a moment; what a shell writes for another size has to be written again.
        withTimeoutOrNull(500) { while (!sized && !closed) delay(10) }
        if (closed) return@launch end()
        try {
            val start = program?.start ?: computer.shell(environments.of(folder), work)
            val env = HashMap(System.getenv())
            env.keys.removeAll { it == "PYTHONHOME" || it == "VIRTUAL_ENV" || (start.env.containsKey("PATH") && it.equals("PATH", true)) }
            env += mapOf("TERM" to "xterm-256color", "COLORTERM" to "truecolor", "TERM_PROGRAM" to "Pervestiga")
            env += start.env
            val at = size
            val p = PtyProcessBuilder(start.command.toTypedArray()).setEnvironment(env).setDirectory((program?.at ?: folder).path)
                .setInitialColumns(at.columns).setInitialRows(at.lines).setUseWinConPty(true).start()
            process = p
            if (size != at) resize(size)
            if (closed) end(p)
            Thread { runCatching { while (true) {
                val b = keys.take()
                if (b.isEmpty()) break
                // What is typed is seen at once; the line itself goes when the note's Python is there.
                val line = b.indexOf(ENTER).takeIf { it >= 0 && python.isActive } ?: 0
                if (python.isActive && ENTER in b) { p.outputStream.write(b, 0, line); p.outputStream.flush(); runBlocking { python.await() } }
                p.outputStream.write(b, line, b.size - line)
                if (keys.isEmpty()) p.outputStream.flush()
            } } }.apply { isDaemon = true; start() }
            val out = p.inputStream.reader()
            val part = CharArray(1 shl 16)
            while (true) {
                val n = try { out.read(part) } catch (_: java.io.IOException) { -1 } // how Linux says the shell has ended
                if (n < 0) break
                String(part, 0, n).let { show(it); program?.heard?.invoke(it) }
            }
            if (program != null && !closed) exit = runCatching { p.waitFor() }.getOrNull()
        } catch (e: CancellationException) { throw e } catch (e: Exception) {
            wrong.value = "The terminal couldn’t be opened: ${e.message}"
        } finally { end() }
    }

    private fun end() { keys.put(ByteArray(0)); python.cancel(); over.value = true }

    private fun show(text: String) {
        val said = synchronized(screen) {
            screen.feed(text)
            answers.to(text, size) + screen.replies.also { screen.replies = "" }
        }
        if (said.isNotEmpty()) send(said)
        draws.update { it + 1 }
    }

    private fun send(text: String) { if (!over.value && text.isNotEmpty()) keys.put(text.toByteArray()) }

    fun type(text: String) { used = true; if (program == null) python.start(); send(text) }

    /** Text from the clipboard: marked as pasted for a program that asks for that, so it isn't run line by line. */
    fun paste(text: String) {
        val marked = synchronized(screen) { screen.marksPaste }
        // Enter is what a terminal sends for a line's end; the mark's own end can't be among what is pasted.
        val t = text.replace("\r\n", "\r").replace('\n', '\r')
        type(if (marked) "\u001b[200~${t.replace("\u001b[201~", "")}\u001b[201~" else t)
    }

    fun resize(to: Tty) {
        if (to.columns < 2 || to.lines < 2) return
        sized = true
        if (to == size) return
        size = to
        synchronized(screen) { screen.resize(to.columns, to.lines) }
        process?.let { p -> runCatching { p.winSize = WinSize(to.columns, to.lines) } }
        draws.update { it + 1 }
    }

    /** Whether a program is running in it, besides the shell. */
    val busy: Boolean get() = if (program != null) !over.value else process?.let { p -> runCatching { ProcessHandle.of(p.pid()).map { h -> h.children().anyMatch { it.isAlive } }.orElse(false) }.getOrDefault(false) } == true

    /** The program running in it, by its own name; null when the shell waits for a command. */
    val running: String? get() = process?.let { p ->
        runCatching { ProcessHandle.of(p.pid()).flatMap { h -> h.children().filter { it.isAlive }.max(compareBy { it.info().startInstant().orElse(null) }) }.map { it.info().command().map { c -> File(c).name.let { n -> if (n.endsWith(".exe", ignoreCase = true)) n.dropLast(4).lowercase() else n } }.orElse("") }.orElse(null) }.getOrNull()
    }

    /** Closes it, with what runs in it. */
    fun close() {
        closed = true
        process?.let(::end)
    }

    /** A shell that is just starting may not hear that it is to end: one that is still there a moment later is ended. */
    private fun end(p: PtyProcess) {
        val all = runCatching { ProcessHandle.of(p.pid()).map { h -> h.descendants().toList() + h }.orElse(emptyList()) }.getOrDefault(emptyList())
        all.dropLast(1).forEach { runCatching { it.destroy() } }
        runCatching { p.destroy() }
        val by = System.nanoTime() + 700_000_000
        while (all.any { it.isAlive } && System.nanoTime() < by) Thread.sleep(10)
        all.forEach { if (it.isAlive) runCatching { it.destroyForcibly() } }
    }

    private companion object { const val ENTER = '\r'.code.toByte() }
}

/** The terminals of the open notes. They go on while the app is open, whatever note the user is in. */
class Shells(private val computer: Computer, private val library: Library, private val environments: Environments, private val scope: CoroutineScope) {
    private val open = MutableStateFlow<Map<String, List<Shell>>>(emptyMap())
    val all: StateFlow<Map<String, List<Shell>>> = open

    fun new(noteId: String, size: Tty = Tty(80, 24)): Shell {
        val number = (open.value[noteId].orEmpty().maxOfOrNull { it.number } ?: 0) + 1
        val shell = Shell(computer, environments, library.folder(noteId), File(library.work(noteId), "shell-$number"), number, size, scope)
        open.update { it + (noteId to it[noteId].orEmpty() + shell) }
        shell.start()
        return shell
    }

    /** Opens a terminal in which only [program] runs. */
    fun run(noteId: String, program: Shell.Program, size: Tty): Shell {
        val shell = Shell(computer, environments, library.folder(noteId), library.work(noteId), 0, size, scope, program)
        open.update { it + (noteId to it[noteId].orEmpty() + shell) }
        shell.start()
        return shell
    }

    fun close(noteId: String, shell: Shell) {
        scope.launch(Dispatchers.IO) { shell.close() }
        open.update { m -> (m[noteId].orEmpty() - shell).let { if (it.isEmpty()) m - noteId else m + (noteId to it) } }
    }

    fun closeAll(noteId: String) = open.value[noteId].orEmpty().forEach { close(noteId, it) }
    /** For good: they have ended when this is done. */
    fun closeAll() { open.value.values.flatten().also { open.value = emptyMap() }.map { s -> Thread { s.close() }.apply { start() } }.forEach { it.join() } }
}
