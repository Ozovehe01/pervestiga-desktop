package app.pervestiga.desktop

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import java.io.File
import kotlin.system.exitProcess

/** Everything the app is made of on one computer, without a window. */
class Workbench(computer: Computer, scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)) {
    val library = Library(computer.notes, computer.own)
    val environments = Environments(computer, program(computer, "uv"))
    val cells = Cells(computer, library, environments, computer.own, scope)
    val shells = Shells(computer, library, environments, scope)
}

/** A program that comes with the app. The installers don't keep what makes it one, so it is run from the app's own folder. */
private fun program(computer: Computer, name: String): File {
    val came = File(System.getProperty("compose.application.resources.dir") ?: ".", computer.program(name))
    if (came.canExecute() || !came.isFile) return came
    val to = File(computer.own, "programs/${came.name}")
    if (to.length() != came.length() || to.lastModified() != came.lastModified()) {
        to.parentFile.mkdirs()
        came.copyTo(to, overwrite = true)
        to.setExecutable(true)
        to.setLastModified(came.lastModified())
    }
    return to
}

/** The program: each system's own main() starts it with its [Computer]. */
fun pervestiga(computer: Computer, args: Array<String> = emptyArray()) {
    if (args.firstOrNull() == "--check") exitProcess(check(computer, File(args[1])))
    val bench = Workbench(computer)
    application {
        Window(onCloseRequest = { bench.shells.closeAll(); exitApplication() }, title = "Pervestiga") {}
    }
}
