package app.pervestiga.desktop

import app.pervestiga.core.DATA_BUCKET
import app.pervestiga.core.DATA_FILE_MAX
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.cleanDataName
import app.pervestiga.core.datasetsIn
import app.pervestiga.core.putInPlace
import app.pervestiga.core.validDataName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File

/**
 * What cells read: the files in each note's own data folder, and those the user keeps in their account, which cells in
 * the cloud and on their phone open by name. Here one of those is brought to the note's folder when a cell names it.
 */
class Datasets(private val library: Library, private val account: Account, private val scope: CoroutineScope) {
    data class Kept(val name: String, val size: Long, val changed: String)
    @Serializable private data class Stored(val name: String, @SerialName("updated_at") val updatedAt: String? = null, @SerialName("created_at") val createdAt: String? = null, val metadata: JsonObject? = null)

    private val json = Json { ignoreUnknownKeys = true }
    private val kept = MutableStateFlow<List<Kept>?>(null)
    /** Those in the account, newest first; null until they are known. */
    val files: StateFlow<List<Kept>?> = kept

    /** They are known before a cell asks for one, so that none waits to hear there is none. */
    fun begin() { scope.launch { account.who.map { it?.id }.distinctUntilChanged().collect { id -> kept.value = null; if (id != null) try { refresh() } catch (e: CancellationException) { throw e } catch (e: Exception) { System.err.println("data: $e") } } } }

    private fun me() = account.who.value?.id ?: throw NotSignedIn()

    suspend fun refresh() {
        val me = me()
        val all = json.decodeFromString(ListSerializer(Stored.serializer()), account.rows("POST", "/storage/v1/object/list/$DATA_BUCKET", buildJsonObject { put("prefix", me); put("limit", 1000) }))
        kept.value = all.filter { it.name.isNotBlank() && !it.name.startsWith(".") }.map { Kept(it.name, (it.metadata?.get("size") as? JsonPrimitive)?.longOrNull ?: 0, it.updatedAt ?: it.createdAt.orEmpty()) }.sortedByDescending { it.changed }
    }

    /** Keeps files in the account. One of the same name is replaced. */
    suspend fun keep(files: List<File>) {
        for (f in files) {
            val name = cleanDataName(f.name)
            if (!validDataName(name)) throw FriendlyException("“${f.name}” needs a plain name with an extension, like iris.csv.")
            if (f.length() > DATA_FILE_MAX) throw FriendlyException("“${f.name}” is over 50 MB, the most one file there can be.")
            try { account.upload("$DATA_BUCKET/${me()}/${name.replace(" ", "%20")}", f, "application/octet-stream") } catch (e: Refused) {
                throw if (Regex("row-level security|policy", RegexOption.IGNORE_CASE).containsMatchIn(e.message.orEmpty())) FriendlyException("Your 250 MB there are full. Remove a file to make room.") else e
            }
        }
        refresh()
    }

    suspend fun remove(name: String) {
        account.rows("DELETE", "/storage/v1/object/$DATA_BUCKET", buildJsonObject { putJsonArray("prefixes") { add("${me()}/$name") } })
        refresh()
    }

    /** Brings those the code names to [dir], where it runs. One that is there already stays as it is. */
    suspend fun place(code: String, dir: File, status: (String) -> Unit) {
        val there = kept.value?.map { it.name } ?: return
        for (name in datasetsIn(code, there)) {
            val to = File(dir, name)
            if (to.exists() || File(dir, "data/$name").exists()) continue
            status("Loading $name")
            try {
                val part = withContext(Dispatchers.IO) { File.createTempFile("getting", null) }
                try { account.download("$DATA_BUCKET/${me()}/${name.replace(" ", "%20")}", part); withContext(Dispatchers.IO) { putInPlace(part, to) } } finally { part.delete() }
            } catch (e: CancellationException) { throw e } catch (e: Exception) { System.err.println("$name: $e") } // the cell says what it misses
        }
    }

    /** What is in the note's own data folder: its path there, and the file. */
    suspend fun of(noteId: String): List<Pair<String, File>> = withContext(Dispatchers.IO) {
        val data = File(library.folder(noteId), "data")
        data.walk().filter { it.isFile && !it.isHidden && !it.name.endsWith(".part") }.take(MOST).map { it.relativeTo(data).invariantSeparatorsPath to it }.sortedBy { it.first.lowercase() }.toList()
    }

    /** Downloads a public file into the note's data folder, of any size; its name there. */
    suspend fun download(noteId: String, address: String, name: String? = null): String = Net.download(address, name, File(library.folder(noteId), "data")).name

    private companion object { const val MOST = 500 }
}
