package app.pervestiga.desktop

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/** How the user left the window. */
@Serializable
data class Settings(
    val theme: String = "System",
    val note: String? = null,
    val sidebar: Float = 248f,
    /** The list of notes is open. */
    val list: Boolean = true,
    /** The terminal is beside the note, or below it. */
    val beside: Boolean = true,
    /** How much of the room the terminal has, beside and below. */
    val across: Float = 0.42f,
    val down: Float = 0.38f,
    val terminal: Boolean = true,
    /** The note is folded: its terminal has the room. */
    val alone: Boolean = false,
    /** The Assistant is open beside the note, and how wide. */
    val assistant: Boolean = false,
    val assistantWidth: Float = 400f,
    val width: Float = 1360f,
    val height: Float = 860f,
    val x: Float? = null,
    val y: Float? = null,
    val large: Boolean = false,
    /** Projects that are folded in the list. */
    val folded: Set<String> = emptySet(),
    /** The user is asked before a cell runs in the cloud. */
    val askCloud: Boolean = true,
    /** Notes whose cells run only when told to; in all others they run again when what they run on has changed. */
    val manual: Set<String> = emptySet(),
    /** A new version is downloaded as soon as it is out. */
    val updates: Boolean = true,
)

class SettingsFile(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; coerceInputValues = true }
    fun read(): Settings = runCatching { json.decodeFromString(Settings.serializer(), file.readText()) }.getOrDefault(Settings())
    fun write(s: Settings) {
        file.parentFile.mkdirs()
        runCatching { file.writeText(json.encodeToString(Settings.serializer(), s)) }
    }
}
