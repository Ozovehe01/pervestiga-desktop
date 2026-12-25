package app.pervestiga.desktop

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The app's own updates. A new version is downloaded while the user works and installed when they restart the app from
 * its notice, never on its own. On a connection they pay for by the amount, it is downloaded only when they say so.
 */
class Updates(private val computer: Computer, private val mine: String? = Release.VERSION) {
    sealed interface State { val version: String }
    /** It is out, and the user is asked whether to download it. */
    data class Out(override val version: String) : State
    /** [part]: how much of it is here, of 1. [asked]: the user had it downloaded. */
    data class Coming(override val version: String, val part: Float, val asked: Boolean) : State
    /** It is here: restarting the app installs it. */
    data class Ready(override val version: String, val installer: File) : State
    /** It was to be installed, and wasn't. */
    data class Failed(override val version: String) : State

    private val state = MutableStateFlow<State?>(null)
    val now = state.asStateFlow()

    private val dir = File(computer.own, "updates")
    private val ended = File(dir, "failed.txt")
    private fun at(version: String) = File(dir, "Pervestiga-$version.exe")

    /** Looks whether a newer version is out. [auto]: it is downloaded at once. */
    suspend fun look(auto: Boolean) {
        val release = computer.release ?: return
        if (state.value is Coming || state.value is Ready) return // one at a time: the next is seen after the restart
        val here = withContext(Dispatchers.IO) { tidy() }
        val v = release.newer(mine) ?: here
        when {
            v == null -> state.value = null
            withContext(Dispatchers.IO) { runCatching { ended.readText().substringBefore(' ') }.getOrNull() } == v -> state.value = Failed(v)
            v == here -> state.value = Ready(v, at(v))
            auto && withContext(Dispatchers.IO) { !computer.metered() } -> try { bring(v, asked = false) } catch (e: CancellationException) { throw e } catch (_: Exception) { state.value = Out(v) }
            else -> state.value = Out(v)
        }
    }

    /** Downloads [version]; throws when it can't. */
    suspend fun bring(version: String, asked: Boolean = true) {
        val release = computer.release ?: return
        val was = state.value
        state.value = Coming(version, 0f, asked)
        try {
            release.bring(at(version)) { state.value = Coming(version, it, asked) }
            state.value = Ready(version, at(version))
        } catch (e: Throwable) { state.value = was; throw e }
    }

    /** Starts the installer, which waits for this app to end and opens the new one. */
    fun install(r: Ready) = computer.install(r.installer, r.version, ended)

    /** The newest installer that is here for later; what is no longer needed goes. */
    private fun tidy(): String? {
        val me = mine ?: return null
        val files = dir.listFiles().orEmpty().filter { it.name.startsWith("Pervestiga-") }
        val best = files.map { it.name.removePrefix("Pervestiga-").removeSuffix(".exe") }.filter { Release.isNewer(it, me) }.reduceOrNull { a, b -> if (Release.isNewer(b, a)) b else a }
        files.filter { best == null || it != at(best) }.forEach { it.delete() }
        if (runCatching { ended.readText().substringBefore(' ') }.getOrNull()?.let { Release.isNewer(it, me) } == false) ended.delete()
        return best
    }
}
