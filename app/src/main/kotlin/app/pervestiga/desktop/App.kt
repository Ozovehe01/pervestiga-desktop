package app.pervestiga.desktop

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import app.pervestiga.core.displayTitle
import app.pervestiga.ui.ConfirmDialog
import app.pervestiga.ui.Desk
import app.pervestiga.ui.MainWindow
import app.pervestiga.ui.PervestigaTheme
import app.pervestiga.ui.markPainter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Dimension
import java.io.File
import kotlin.system.exitProcess

/** The program: each system's own main() starts it with its [Computer]. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
fun pervestiga(computer: Computer, args: Array<String> = emptyArray()) {
    if (args.firstOrNull() == "--check") exitProcess(check(computer, File(args[1])))
    val bench = Workbench(computer)
    var open: Desk? = null
    // Ended by the system (it shuts down, or a setup has it closed): what was just written is saved, and nothing of ours goes on alone.
    Runtime.getRuntime().addShutdownHook(Thread {
        runCatching { runBlocking { withTimeoutOrNull(4_000) { open?.save() } } }
        bench.shells.closeAll()
    })
    application {
        CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides WindowExceptionHandlerFactory { WindowExceptionHandler { failed(bench, it) } }) {
            val scope = rememberCoroutineScope()
            val desk = remember { Desk(bench, scope).also { open = it } }
            val window = remember { MainWindow(desk) }
            val s = remember { desk.settings }
            val at = rememberWindowState(
                if (s.large) WindowPlacement.Maximized else WindowPlacement.Floating,
                position = if (s.x != null && s.y != null && onScreen(s.x, s.y)) WindowPosition(s.x.dp, s.y.dp) else WindowPosition(Alignment.Center), size = fitting(s.width, s.height),
            )
            var asking by remember { mutableStateOf(false) }
            fun quit() {
                desk.set { it.copy(large = at.placement == WindowPlacement.Maximized).let { n -> if (n.large) n else n.copy(width = at.size.width.value, height = at.size.height.value, x = at.position.x.value.takeIf { v -> !v.isNaN() }, y = at.position.y.value.takeIf { v -> !v.isNaN() }) } }
                scope.launch {
                    withTimeoutOrNull(8_000) { desk.end() }
                    if (desk.restarting) (bench.updates.now.value as? Updates.Ready)?.let { runCatching { bench.updates.install(it) } }
                    exitApplication()
                }
            }
            Window(
                onCloseRequest = { if (bench.busy) asking = true else quit() }, state = at, icon = remember { markPainter() },
                title = desk.page?.let { "${displayTitle(it.title)} – Pervestiga" } ?: "Pervestiga", onPreviewKeyEvent = window::key,
            ) {
                LaunchedEffect(Unit) { this@Window.window.minimumSize = Dimension(860, 560) }
                LaunchedEffect(Unit) {
                    desk.begin()
                    while (true) { delay(3_000); desk.look() }
                }
                val front = androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused
                LaunchedEffect(front) { bench.sync.near = front }
                LaunchedEffect(desk.restarting) { if (desk.restarting) if (bench.busy) asking = true else quit() }
                window.Content(this@Window.window)
                if (asking) PervestigaTheme { ConfirmDialog(
                    if (desk.restarting) "A program or a cell is still running. Restarting Pervestiga stops it." else "A program or a cell is still running. Closing Pervestiga stops it.",
                    if (desk.restarting) "Restart Pervestiga?" else "Close Pervestiga?", if (desk.restarting) "Restart" else "Close",
                ) { asking = false; if (it) quit() else desk.restarting = false } }
            }
        }
    }
}

/** A mistake of ours that the window can't go on from. What was written is saved, and what went wrong is kept to be read. */
private fun failed(bench: Workbench, e: Throwable) {
    val log = File(bench.computer.own, "error.txt")
    runCatching { log.parentFile.mkdirs(); log.writeText("${java.time.Instant.now()}\n${e.stackTraceToString()}") }
    e.printStackTrace()
    runCatching { runBlocking { withTimeoutOrNull(8_000) { bench.library.data.value.notes.keys.forEach { bench.library.inStep(it) }; bench.end() } } }
    javax.swing.JOptionPane.showMessageDialog(null, "Pervestiga has to close. What you wrote is saved.\n\n${e.message ?: e::class.simpleName}\n${log.path}", "Pervestiga", javax.swing.JOptionPane.ERROR_MESSAGE)
    exitProcess(1)
}

/** As large as it was, on a screen that has the room. */
private fun fitting(width: Float, height: Float): DpSize {
    val room = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
    return DpSize(minOf(width, room.width.toFloat()).dp, minOf(height, room.height.toFloat()).dp)
}

/** Whether a window there could be seen: the screen it was on may be gone. */
private fun onScreen(x: Float, y: Float) = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.any { it.defaultConfiguration.bounds.contains(x.toInt() + 60, y.toInt() + 20) }
