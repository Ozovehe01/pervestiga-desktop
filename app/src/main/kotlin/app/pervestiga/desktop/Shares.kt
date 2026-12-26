package app.pervestiga.desktop

import app.pervestiga.core.SharedWithMe
import app.pervestiga.core.FriendlyException
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.Instant

/** A note's link, and what it lets its readers do. */
@Serializable
data class Share(
    @SerialName("note_id") val noteId: String, val token: String,
    @SerialName("show_code") val showCode: Boolean = true, @SerialName("allow_copy") val allowCopy: Boolean = true, val indexable: Boolean = false,
    @SerialName("expires_at") val expiresAt: String? = null,
    /** "people": only the people added; "link": anyone with the link. */
    val access: String = "people",
    val views: Int = 0,
)

/** Someone the note is shared with. [accepted]: they have answered the invitation. */
@Serializable
data class Reader(@SerialName("user_id") val userId: String, val username: String? = null, val accepted: Boolean = true)

/**
 * Read-only sharing, as the phone's app has it. What readers see is the copy in the owner's account, so a note that is
 * shared is one that syncs. Whatever ends or changes a link also empties the page the web has kept of it: it holds at once.
 */
class Shares(private val account: Account, private val cloud: Cloud, private val sync: Sync, private val site: Site) {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    fun link(s: Share) = "${site.web}/s/${s.token}"

    private suspend fun rows(method: String, path: String, body: JsonElement? = null): Share? = said {
        json.decodeFromString(ListSerializer(Share.serializer()), account.rows(method, "/rest/v1/note_shares$path", body, if (method == "GET") emptyMap() else mapOf("prefer" to "return=representation"))).firstOrNull()
    }
    private suspend fun call(name: String, body: JsonObject): String = said { account.rows("POST", "/rest/v1/rpc/$name", body) }

    /** What the database says of something the user can put right is said as it is ("No one has that username"). */
    private suspend fun <T> said(what: suspend () -> T): T = try { what() } catch (e: Refused) {
        if (e.code in setOf("P0002", "22023")) throw FriendlyException(e.message!!.trimEnd('.') + ".") else throw e
    }

    /** The notes other people share with the user, and those they were asked to read. */
    suspend fun withMe(): List<SharedWithMe> = json.decodeFromString(ListSerializer(SharedWithMe.serializer()), call("shared_with_me", buildJsonObject { }))
    suspend fun respond(noteId: String, accept: Boolean) { call("share_respond", buildJsonObject { put("note", noteId); put("accept", accept) }) }
    fun link(s: SharedWithMe) = "${site.web}/s/${s.token}"

    suspend fun of(noteId: String): Share? = rows("GET", "?note_id=eq.$noteId")
    suspend fun readers(noteId: String): List<Reader> = json.decodeFromString(ListSerializer(Reader.serializer()), call("share_people", buildJsonObject { put("note", noteId) }))

    /** Starts sharing a note, as it is now. Until it is opened to anyone with the link, only the people added can read it. */
    suspend fun start(noteId: String, access: String = "people"): Share {
        val who = account.who.value ?: throw NotSignedIn()
        sync.send(noteId)
        return rows("POST", "", buildJsonObject { put("note_id", noteId); put("user_id", who.id); put("access", access) }) ?: throw FriendlyException("The note couldn’t be shared. Try again.")
    }

    private suspend fun change(s: Share, vararg to: Pair<String, JsonElement>): Share =
        (rows("PATCH", "?note_id=eq.${s.noteId}", JsonObject(mapOf(*to))) ?: throw FriendlyException("This note is no longer shared.")).also { forget(s) }
    suspend fun access(s: Share, access: String) = change(s, "access" to JsonPrimitive(access))
    suspend fun showCode(s: Share, yes: Boolean) = change(s, "show_code" to JsonPrimitive(yes))
    suspend fun allowCopy(s: Share, yes: Boolean) = change(s, "allow_copy" to JsonPrimitive(yes))
    suspend fun indexable(s: Share, yes: Boolean) = change(s, "indexable" to JsonPrimitive(yes))
    /** When the link ends by itself; null: it doesn't. */
    suspend fun ends(s: Share, at: Instant?) = change(s, "expires_at" to (at?.let { JsonPrimitive(it.toString()) } ?: JsonNull))

    /** A new link; the old one ends. The people added keep their access. */
    suspend fun renew(s: Share): Share? {
        call("share_reset", buildJsonObject { put("note", s.noteId) })
        return of(s.noteId).also { forget(*listOfNotNull(s, it).toTypedArray()) }
    }
    /** The link and everyone's access end. */
    suspend fun stop(s: Share) { rows("DELETE", "?note_id=eq.${s.noteId}"); forget(s) }

    /** Who was invited, by the name they have. */
    suspend fun invite(noteId: String, username: String): String = cloud.invite(noteId, username.trim().removePrefix("@"))
    suspend fun remove(s: Share, who: Reader) { call("share_remove", buildJsonObject { put("note", s.noteId); put("person", who.userId) }); forget(s) }

    /** The kept page ends by itself within half a minute: that this didn't work is no failure of what was asked. */
    private suspend fun forget(vararg of: Share) { try { cloud.forgetShared(of.map { it.token }) } catch (e: CancellationException) { throw e } catch (e: Exception) { System.err.println("refresh: $e") } }
}
