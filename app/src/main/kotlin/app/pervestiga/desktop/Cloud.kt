package app.pervestiga.desktop

import app.pervestiga.core.BackgroundRun
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.RunPlan
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** Our own server's word for why not, to be shown as it is. [after]: seconds until it may be asked again. */
class Notice(message: String, val after: Double? = null) : FriendlyException(message)

/** What Pervestiga's cloud does for whoever is signed in. */
class Cloud(private val account: Account, private val site: Site = Site.ours) {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun <T> ask(method: String, path: String, body: JsonObject?, of: KSerializer<T>): T {
        suspend fun once(fresh: Boolean) = Net.ask(method, site.web + path, mapOf("authorization" to "Bearer ${account.token(fresh)}", "cache-control" to "no-store"), body?.toString(), 310)
        val a = once(false).let { if (it.status == 401) once(true) else it }
        if (a.ok) return json.decodeFromString(of, a.text)
        val o = runCatching { json.parseToJsonElement(a.text).jsonObject }.getOrNull()
        fun word(name: String) = o?.get(name) as? JsonPrimitive
        val after = word("retryAfter")?.doubleOrNull ?: a.retryAfter
        val error = word("error")?.contentOrNull
        if (word("code")?.contentOrNull == "notice" && !error.isNullOrBlank()) throw Notice(error, after)
        throw Refused("$path answered ${a.status}", a.status, word("code")?.contentOrNull, after)
    }

    private fun cell(language: String, code: String) = buildJsonObject { put("language", language); put("code", code) }

    /** The machine this code would get, how long it may take and what it counts as. Nothing starts. */
    suspend fun plan(language: String, code: String): RunPlan = ask("POST", "/api/runs/plan", cell(language, code), RunPlan.serializer())
    suspend fun start(language: String, code: String): BackgroundRun = ask("POST", "/api/runs", cell(language, code), BackgroundRun.serializer())
    /** The run as it is now; null: it is no longer there. */
    suspend fun run(id: String): BackgroundRun? = try { ask("GET", "/api/runs/$id", null, BackgroundRun.serializer()) } catch (e: Refused) { if (e.status == 404) null else throw e }
    suspend fun forget(id: String) = account.forgetRun(id)
    suspend fun stop(id: String): BackgroundRun = ask("DELETE", "/api/runs/$id", null, BackgroundRun.serializer())
}
