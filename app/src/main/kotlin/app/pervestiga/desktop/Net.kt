package app.pervestiga.desktop

import app.pervestiga.core.ErrorFacts
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.StatusFailure
import app.pervestiga.core.userText
import kotlinx.coroutines.future.await
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.HttpTimeoutException
import java.time.Duration
import java.util.Properties

/** Where Pervestiga is, as the phone's app has it. The key says which project a request is for; it opens nothing. */
class Site(val web: String, val accounts: String, val key: String) {
    companion object {
        val ours: Site by lazy {
            val p = Properties().apply { Site::class.java.getResourceAsStream("/pervestiga.properties")!!.use(::load) }
            Site(p.getProperty("webUrl"), p.getProperty("supabaseUrl"), p.getProperty("supabaseAnonKey"))
        }
    }
}

/** The answer was no. What the user is told of it is [said]. */
class Refused(message: String, override val status: Int, override val code: String? = null, override val retryAfter: Double? = null) : Exception(message), StatusFailure

class Answer(val status: Int, val text: String, val retryAfter: Double?) { val ok get() = status in 200..299 }

/** Requests to our own servers. Nothing is sent before the user asks for something that is there. */
object Net {
    private val http by lazy { HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NORMAL).build() }

    /** Leaving it ends the request. */
    suspend fun ask(method: String, url: String, headers: Map<String, String> = emptyMap(), body: String? = null, seconds: Long = 30): Answer {
        val r = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(seconds))
            .method(method, if (body == null) HttpRequest.BodyPublishers.noBody() else HttpRequest.BodyPublishers.ofString(body))
        if (body != null) r.header("content-type", "application/json")
        headers.forEach(r::header)
        val a = http.sendAsync(r.build(), HttpResponse.BodyHandlers.ofString()).await()
        return Answer(a.statusCode(), a.body(), a.headers().firstValue("retry-after").orElse(null)?.toDoubleOrNull())
    }

    /** Sends [from] there, or brings what is there into [to]. */
    suspend fun file(url: String, headers: Map<String, String>, from: File? = null, to: File? = null): Answer {
        val r = HttpRequest.newBuilder(URI(url)).timeout(Duration.ofSeconds(120))
        if (from != null) r.POST(HttpRequest.BodyPublishers.ofFile(from.toPath()))
        headers.forEach(r::header)
        // Whole or not at all: an answer that isn't the file is read as text.
        val a = http.sendAsync(r.build(), HttpResponse.BodyHandlers.ofByteArray()).await()
        if (to != null && a.statusCode() in 200..299) withContext(Dispatchers.IO) { to.parentFile.mkdirs(); to.writeBytes(a.body()) }
        return Answer(a.statusCode(), if (to != null && a.statusCode() in 200..299) "" else a.body().decodeToString(), a.headers().firstValue("retry-after").orElse(null)?.toDoubleOrNull())
    }
}

/** What the user is told of a failure, in the words both apps have for it. What is ours to know goes to the console. */
fun said(e: Throwable, action: String? = null): String {
    val facts = when (e) {
        is CancellationException -> throw e
        is FriendlyException -> ErrorFacts(friendly = e.message)
        is Refused -> ErrorFacts(status = e.status, code = e.code, message = e.message, retryAfter = e.retryAfter)
        is HttpTimeoutException -> ErrorFacts(code = "timeout")
        is IOException -> ErrorFacts(code = "network")
        else -> ErrorFacts(message = e.message)
    }
    if (facts.friendly == null) System.err.println("${action ?: "failed"}: $e")
    return userText(facts, action)
}
