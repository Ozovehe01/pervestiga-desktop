package app.pervestiga.desktop

import app.pervestiga.core.FriendlyException
import app.pervestiga.core.catchReturn
import app.pervestiga.core.looksLikeEmail
import app.pervestiga.core.normalizeUsername
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.net.ServerSocket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Something that isn't on this computer was asked for, and nobody is signed in. */
class NotSignedIn : FriendlyException("Sign in to your Pervestiga account first.")

/**
 * The user's Pervestiga account. Notes, cells and terminals have nothing to do with it: it is there for what runs or is
 * kept elsewhere (the Assistant, the cloud, sync), and is asked for when the user first wants one of those.
 */
class Account(private val file: File, private val computer: Computer, private val site: Site = Site.ours, private val open: (String) -> Unit) {
    /** Who is signed in. [name]: null until they have chosen one. */
    @Serializable data class Who(val id: String, val email: String, val name: String? = null)
    @Serializable private data class Kept(val who: Who, val token: String, val until: Long, val again: String)

    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var kept: Kept? = runCatching { json.decodeFromString(Kept.serializer(), computer.unsealed(file.readBytes()).decodeToString()) }.getOrNull()
    private val signedIn = MutableStateFlow(kept?.who)
    val who: StateFlow<Who?> = signedIn
    private val one = Mutex()

    private suspend fun keep(k: Kept?) = withContext(Dispatchers.IO) {
        kept = k
        // Kept or not on the disk, it holds for as long as the app is open.
        runCatching {
            if (k == null) file.delete()
            else {
                val part = File(file.path + ".part").apply { parentFile.mkdirs(); delete(); createNewFile(); setReadable(false, false); setReadable(true, true) }
                part.writeBytes(computer.sealed(json.encodeToString(Kept.serializer(), k).encodeToByteArray()))
                java.nio.file.Files.move(part.toPath(), file.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            }
        }
        signedIn.value = k?.who
    }

    // ---------------------------------------------------------------- asking

    private fun headers(token: String?) = mapOf("apikey" to site.key, "authorization" to "Bearer ${token ?: site.key}")

    private suspend fun ask(method: String, path: String, body: JsonElement? = null, token: String? = null, more: Map<String, String> = emptyMap()): String =
        read(Net.ask(method, site.accounts + path, headers(token) + more, body?.toString()))

    /** What the account keeps, as whoever is signed in. The login is renewed once if it turns out to have ended. */
    suspend fun rows(method: String, path: String, body: JsonElement? = null, more: Map<String, String> = emptyMap()): String =
        renewing { ask(method, path, body, it, more) }
    suspend fun upload(path: String, from: File, type: String) { renewing { read(Net.file("${site.accounts}/storage/v1/object/$path", headers(it) + mapOf("content-type" to type, "x-upsert" to "true"), from = from)) } }
    suspend fun download(path: String, to: File) { renewing { read(Net.file("${site.accounts}/storage/v1/object/authenticated/$path", headers(it), to = to)) } }
    private suspend fun renewing(what: suspend (String) -> String): String = try { what(token()) } catch (e: Refused) { if (e.status != 401) throw e; what(token(fresh = true)) }

    private fun read(a: Answer): String {
        if (a.ok) return a.text
        val o = runCatching { json.parseToJsonElement(a.text).jsonObject }.getOrNull()
        fun of(name: String) = (o?.get(name) as? JsonPrimitive)?.contentOrNull
        throw Refused(of("msg") ?: of("message") ?: of("error_description") ?: "answered ${a.status}", a.status, of("error_code") ?: of("code")?.takeIf { it.length == 5 || it.toIntOrNull() == null } ?: of("error"), a.retryAfter)
    }

    /** What signing in answers with. Null when there is no session in it: the email is to be confirmed first. */
    private fun session(text: String, name: String? = null): Kept? {
        val o = json.parseToJsonElement(text).jsonObject
        val token = o["access_token"]?.jsonPrimitive?.contentOrNull ?: return null
        val user = o.getValue("user").jsonObject
        val seconds = o["expires_in"]?.jsonPrimitive?.longOrNull ?: 3600
        return Kept(Who(user.getValue("id").jsonPrimitive.content, user["email"]?.jsonPrimitive?.contentOrNull.orEmpty(), name), token, System.currentTimeMillis() + seconds * 1_000, o.getValue("refresh_token").jsonPrimitive.content)
    }

    private suspend fun enter(text: String) {
        val k = session(text) ?: throw Refused("no session in the answer", 500)
        val name = json.parseToJsonElement(ask("GET", "/rest/v1/profiles?select=username&user_id=eq.${k.who.id}", token = k.token)).jsonArray.firstOrNull()?.jsonObject?.get("username")?.jsonPrimitive?.contentOrNull
        one.withLock { keep(k.copy(who = k.who.copy(name = name))) }
    }

    /** What our own servers know the user by: renewed a minute before it runs out. Throws [NotSignedIn]. */
    suspend fun token(fresh: Boolean = false): String {
        val seen = kept ?: throw NotSignedIn()
        if (!fresh && seen.until - System.currentTimeMillis() > 60_000) return seen.token
        return one.withLock {
            val k = kept ?: throw NotSignedIn()
            // Someone else has just renewed it.
            if (k.token != seen.token) return@withLock k.token
            val next = try { ask("POST", "/auth/v1/token?grant_type=refresh_token", buildJsonObject { put("refresh_token", k.again) }) } catch (e: Refused) {
                if (e.status !in 400..403) throw e
                keep(null) // signed out from elsewhere, or the account is gone
                throw FriendlyException("Your sign-in has ended. Sign in again.")
            }
            session(next, k.who.name)!!.also { keep(it) }.token
        }
    }

    // ---------------------------------------------------------------- signing in

    sealed interface Outcome {
        data object In : Outcome
        /** The email isn't confirmed; [sent]: a link has just gone out. */
        data class Confirm(val email: String, val sent: Boolean) : Outcome
        data object Wrong : Outcome
    }

    /** By email, or by username, which the server turns into the email only when the password is right. */
    suspend fun signIn(who: String, password: String): Outcome {
        val email = if (looksLikeEmail(who.trim())) who.trim()
            else (json.parseToJsonElement(ask("POST", "/rest/v1/rpc/login_email", buildJsonObject { put("username", normalizeUsername(who)); put("password", password) })) as? JsonPrimitive)?.contentOrNull?.ifEmpty { null } ?: return Outcome.Wrong
        return try {
            enter(ask("POST", "/auth/v1/token?grant_type=password", buildJsonObject { put("email", email); put("password", password) }))
            Outcome.In
        } catch (e: Refused) {
            when (e.code) { "invalid_credentials" -> Outcome.Wrong; "email_not_confirmed" -> Outcome.Confirm(email, false); else -> throw e }
        }
    }

    suspend fun signUp(email: String, password: String, name: String): Outcome {
        if (ask("POST", "/rest/v1/rpc/username_available", buildJsonObject { put("name", name) }).trim() != "true") throw FriendlyException("That username is taken.")
        val a = ask("POST", "/auth/v1/signup?redirect_to=" + url("${site.web}/auth/confirm?next=%2F"), buildJsonObject {
            put("email", email); put("password", password); put("data", buildJsonObject { put("username", name) })
        })
        if (session(a) == null) return Outcome.Confirm(email, true)
        enter(a)
        return Outcome.In
    }

    suspend fun resend(email: String) { ask("POST", "/auth/v1/resend", buildJsonObject { put("type", "signup"); put("email", email) }) }

    suspend fun chooseName(name: String) {
        ask("POST", "/rest/v1/rpc/set_username", buildJsonObject { put("name", name) }, token())
        one.withLock { kept?.let { keep(it.copy(who = it.who.copy(name = name))) } }
    }

    /**
     * With Google, in the user's own browser. It ends at an address on this computer that only answers while this waits,
     * and what comes there is of use only with the secret that stays here (OAuth for installed apps, RFC 8252 and 7636).
     */
    suspend fun google() {
        val secret = random()
        val mark = random()
        val proof = Base64.getUrlEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(secret.toByteArray()))
        val port = withContext(Dispatchers.IO) { ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort } }
        val back = "http://127.0.0.1:$port/signed-in?mark=$mark"
        val done = CompletableDeferred<Unit>()
        val came = withTimeoutOrNull(10 * 60_000L) {
            coroutineScope {
                val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
                    catchReturn(port) { address ->
                        val q = query(address)
                        // Another program's knock on the door ends nothing.
                        if (q["mark"] != mark) return@catchReturn "This sign-in isn’t the one Pervestiga started."
                        val code = q["code"]
                        val why = if (code == null) DIDNT_FINISH else try {
                            enter(ask("POST", "/auth/v1/token?grant_type=pkce", buildJsonObject { put("auth_code", code); put("code_verifier", secret) }))
                            null
                        } catch (e: CancellationException) { throw e } catch (e: Exception) { said(e, "sign_in") }
                        if (why == null) done.complete(Unit) else done.completeExceptionally(FriendlyException(why))
                        why
                    }
                }
                open("${site.accounts}/auth/v1/authorize?provider=google&redirect_to=${url(back)}&code_challenge=$proof&code_challenge_method=s256")
                try { done.await() } finally { waiting.cancel() }
            }
        }
        if (came == null) throw FriendlyException(DIDNT_FINISH)
    }

    /** What a run in the cloud ended with is on this computer now: our copy of it goes. */
    suspend fun forgetRun(id: String) { ask("PATCH", "/rest/v1/server_runs?id=eq.$id", buildJsonObject { put("result", JsonNull) }, token()) }

    /** Signs out on this computer. The notes stay as they are. */
    suspend fun signOut() {
        val k = kept ?: return
        one.withLock { keep(null) }
        runCatching { ask("POST", "/auth/v1/logout?scope=local", token = k.token) }.onFailure { if (it is CancellationException) throw it }
    }

    private fun random() = ByteArray(32).also(SecureRandom()::nextBytes).let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
    private fun url(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun query(address: String) = address.substringAfter('?', "").split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }

    private companion object { const val DIDNT_FINISH = "Google sign-in didn’t finish. Try again." }
}
