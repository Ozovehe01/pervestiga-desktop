package app.pervestiga.desktop

import app.pervestiga.core.OfferException
import app.pervestiga.core.LabReply
import app.pervestiga.core.LabPushed
import app.pervestiga.core.LabList
import app.pervestiga.core.LabEntry
import app.pervestiga.core.Lab
import app.pervestiga.core.FoundFiles
import app.pervestiga.core.FoundDatasets
import app.pervestiga.core.DataPlaces
import app.pervestiga.core.DATA_SOURCES
import app.pervestiga.core.FixAnswer
import app.pervestiga.core.FixRequest
import app.pervestiga.core.AgentReply
import app.pervestiga.core.AgentRequest
import app.pervestiga.core.BackgroundRun
import app.pervestiga.core.DatasetFind
import app.pervestiga.core.FoundData
import app.pervestiga.core.FoundModel
import app.pervestiga.core.FoundModels
import app.pervestiga.core.FoundRef
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.PaperFind
import app.pervestiga.core.RunPlan
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URLEncoder

/** Our own server's word for why not, to be shown as it is. [after]: seconds until it may be asked again. */
class Notice(message: String, val after: Double? = null) : FriendlyException(message)

/** What the account has used, each against its limit: AI requests in the last 24 hours, AI credits this month, GPU runs today. */
@Serializable
data class Usage(
    @SerialName("ai_own_24h") val used: Int = 0, @SerialName("ai_per_day") val perDay: Int = 100, @SerialName("ai_extra_per_day") val extra: Int? = null,
    @SerialName("ai_oldest_at") val oldestAt: String? = null,
    @SerialName("ai_credits_month") val credits: Double = 0.0, @SerialName("ai_credits_per_month") val creditsPerMonth: Int = 1000, @SerialName("ai_month_resets_at") val renewsAt: String? = null,
    @SerialName("server_runs_24h") val gpuRuns: Int = 0, @SerialName("gpu_runs_per_day") val gpuPerDay: Int = 20, @SerialName("gpu_extra_per_day") val gpuExtra: Int? = null,
) {
    val most get() = maxOf(perDay, extra ?: 0)
    val mostGpu get() = maxOf(gpuPerDay, gpuExtra ?: 0)
}

/** What Pervestiga's cloud does for whoever is signed in. */
class Cloud(private val account: Account, private val site: Site = Site.ours) {
    private val json = Json { ignoreUnknownKeys = true }

    private suspend fun <T> ask(method: String, path: String, body: JsonElement?, of: KSerializer<T>, headers: Map<String, String> = emptyMap()): T = json.decodeFromString(of, answer(method, path, body, headers))
    private suspend fun answer(method: String, path: String, body: JsonElement?, headers: Map<String, String> = emptyMap()): String {
        suspend fun once(fresh: Boolean) = Net.ask(method, site.web + path, headers + mapOf("authorization" to "Bearer ${account.token(fresh)}", "cache-control" to "no-store"), body?.toString(), 310)
        val a = once(false).let { if (it.status == 401) once(true) else it }
        if (a.ok) return a.text
        val o = runCatching { json.parseToJsonElement(a.text).jsonObject }.getOrNull()
        fun word(name: String) = o?.get(name) as? JsonPrimitive
        val after = word("retryAfter")?.doubleOrNull ?: a.retryAfter
        val error = word("error")?.contentOrNull
        if (word("code")?.contentOrNull == "notice" && !error.isNullOrBlank()) throw word("offer")?.contentOrNull?.let { OfferException(error, it) } ?: Notice(error, after)
        throw Refused("$path answered ${a.status}", a.status, word("code")?.contentOrNull, after)
    }

    private fun cell(language: String, code: String) = buildJsonObject { put("language", language); put("code", code) }

    /** The machine this code would get, how long it may take and what it counts as. Nothing starts. */
    suspend fun plan(language: String, code: String): RunPlan = ask("POST", "/api/runs/plan", cell(language, code), RunPlan.serializer())
    /** [gpuOk]: the Assistant starts it, and whether the user agreed to a GPU. */
    suspend fun start(language: String, code: String, gpuOk: Boolean? = null): BackgroundRun =
        ask("POST", "/api/runs", JsonObject(cell(language, code) + if (gpuOk == null) emptyMap() else mapOf("agent" to buildJsonObject { put("gpuOk", gpuOk) })), BackgroundRun.serializer())
    /** The run as it is now; null: it is no longer there. */
    suspend fun run(id: String): BackgroundRun? = try { ask("GET", "/api/runs/$id", null, BackgroundRun.serializer()) } catch (e: Refused) { if (e.status == 404) null else throw e }
    suspend fun forget(id: String) = account.forgetRun(id)
    suspend fun stop(id: String): BackgroundRun = ask("DELETE", "/api/runs/$id", null, BackgroundRun.serializer())

    // ---------------------------------------------------------------- the Assistant

    private val steps = Json(json) { explicitNulls = false; encodeDefaults = true }
    /** One step of the Assistant's, on the model the user chose. */
    suspend fun step(request: AgentRequest, model: String): AgentReply = ask("POST", "/api/agent", steps.encodeToJsonElement(AgentRequest.serializer(), request), AgentReply.serializer(), mapOf("x-pervestiga-model" to model))
    @Serializable private data class Invited(val username: String = "")
    suspend fun invite(noteId: String, username: String): String = ask("POST", "/api/share/invite", buildJsonObject { put("noteId", noteId); put("username", username) }, Invited.serializer()).username
    /** The web forgets the pages it has kept of these links. */
    suspend fun forgetShared(tokens: List<String>) { answer("POST", "/api/share/refresh", buildJsonObject { putJsonArray("tokens") { tokens.forEach { add(it) } } }) }

    /** What the AI would change in a cell that failed. */
    suspend fun fix(request: FixRequest): FixAnswer = ask("POST", "/api/fix", steps.encodeToJsonElement(FixRequest.serializer(), request), FixAnswer.serializer())

    suspend fun usage(): Usage = ask("GET", "/api/usage", null, Usage.serializer())
    /** Deletes the account and all it holds in the cloud, for good. [typed]: its name, as the user wrote it. */
    suspend fun deleteAccount(typed: String) { answer("DELETE", "/api/account", buildJsonObject { put("confirm", typed.trim()) }) }

    private fun q(s: String) = URLEncoder.encode(s, "UTF-8")
    suspend fun papers(words: String, since: Int?): PaperFind = ask("GET", "/api/papers/search?q=${q(words)}" + (since?.let { "&since=$it" } ?: ""), null, PaperFind.serializer())
    suspend fun models(words: String, task: String?): List<FoundModel> = ask("GET", "/api/lab/models?q=${q(words)}" + (task?.let { "&task=${q(it)}" } ?: ""), null, FoundModels.serializer()).models

    @Serializable private data class Link(val url: String)
    /** Models and Find datasets, as the pages both apps share ask for them. */
    val data: DataPlaces = object : DataPlaces {
        override suspend fun search(words: String) = ask("GET", "/api/data/search?q=${q(words)}", null, FoundDatasets.serializer())
        override suspend fun files(source: String, id: String) = ask("GET", "/api/data/search?source=$source&id=${q(id)}", null, FoundFiles.serializer()).files
    }
    val lab: Lab = object : Lab {
        override suspend fun list() = ask("GET", "/api/lab", null, LabList.serializer()).entries
        override suspend fun models(words: String, task: String?) = this@Cloud.models(words, task)
        override suspend fun get(repo: String) { answer("POST", "/api/lab/get", buildJsonObject { put("repo", repo) }) }
        override suspend fun download(path: String, kind: String) = ask("POST", "/api/lab/download", buildJsonObject { put("path", path); put("kind", kind) }, Link.serializer()).url
        override suspend fun ask(path: String, kind: String, base: String?, prompt: String) = ask("POST", "/api/lab/try", buildJsonObject { put("path", path); put("kind", kind); if (!base.isNullOrEmpty()) put("base", base); put("prompt", prompt) }, LabReply.serializer())
        override suspend fun push(e: LabEntry, repo: String, private: Boolean) = ask("POST", "/api/lab/push", buildJsonObject {
            put("path", e.path); put("kind", e.kind); if (!e.base.isNullOrEmpty()) put("base", e.base); e.generates?.let { put("generates", it) }; put("repo", repo); put("private", private)
        }, LabPushed.serializer())
    }

    /** The user's Hugging Face account, once it is connected: for gated and private models, and to put their own there. */
    @Serializable data class HuggingFace(@SerialName("hf") val on: Boolean = false, @SerialName("hfUser") val user: String? = null)
    suspend fun huggingFace(): HuggingFace = ask("GET", "/api/data-keys", null, HuggingFace.serializer())
    suspend fun leaveHuggingFace() { account.rows("POST", "/rest/v1/rpc/set_data_tokens", buildJsonObject { put("hf_token", "") }) }
    /** Connects it in the user's browser, which ends at an address of this computer's own that only answers while this waits. */
    suspend fun connectHuggingFace() {
        val mark = account.random()
        val port = freePort()
        val link = ask("POST", "/api/connect/app", buildJsonObject { put("provider", "hf"); put("nonce", mark); put("port", port) }, Link.serializer()).url
        val didnt = "Hugging Face wasn’t connected. Try again."
        throughBrowser(port, link, didnt, account.open) { q ->
            when {
                q["n"] != mark -> null // another program's knock on the door
                q["r"] == null -> throw FriendlyException(if (q["error"] == "cancelled") "Nothing was connected." else didnt)
                else -> { answer("POST", "/api/connect/finish", buildJsonObject { put("r", q.getValue("r")) }); true }
            }
        }
    }

    private val sources = DATA_SOURCES
    /** Datasets for these words, or the files of one that was found ("zenodo:123"). */
    suspend fun datasets(words: String): DatasetFind {
        val of = words.trim()
        if (of.substringBefore(':') in sources && of.substringAfter(':', "").isNotBlank())
            return DatasetFind.Files(of, ask("GET", "/api/data/search?source=${of.substringBefore(':')}&id=${q(of.substringAfter(':').trim())}", null, FoundFiles.serializer()).files.map { FoundData(it.name, it.url, it.size) })
        val r = ask("GET", "/api/data/search?q=${q(of)}", null, FoundDatasets.serializer())
        return DatasetFind.Datasets(r.results.map { FoundRef("${it.source}:${it.id}", it.title, sources[it.source] ?: it.source, it.detail) }, r.missed.map { sources[it] ?: it })
    }
}
