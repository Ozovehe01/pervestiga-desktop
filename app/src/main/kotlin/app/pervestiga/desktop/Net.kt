package app.pervestiga.desktop

import kotlinx.coroutines.launch
import app.pervestiga.core.ErrorFacts
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.StatusFailure
import app.pervestiga.core.safeName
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
class Site(val web: String, val accounts: String, val key: String, val github: String = "https://github.com", val githubApi: String = "https://api.github.com") {
    companion object {
        val ours: Site by lazy {
            val p = Properties().apply { Site::class.java.getResourceAsStream("/pervestiga.properties")!!.use(::load) }
            Site(p.getProperty("webUrl"), p.getProperty("supabaseUrl"), p.getProperty("supabaseAnonKey"), p.getProperty("github", "https://github.com"), p.getProperty("githubApi", "https://api.github.com"))
        }
    }
}

/** The answer was no. What the user is told of it is [said]. */
class Refused(message: String, override val status: Int, override val code: String? = null, override val retryAfter: Double? = null) : Exception(message), StatusFailure

/** A port of this computer's own that nothing listens at. */
suspend fun freePort(): Int = withContext(Dispatchers.IO) { java.net.ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1")).use { it.localPort } }

/**
 * Has the user do something in their own browser that ends at [port] here, which only answers while this waits. [take] has
 * what came back: true when it was that, null when it was another program's knock on the door, which ends nothing.
 */
suspend fun throughBrowser(port: Int, address: String, unfinished: String, open: (String) -> Unit, take: suspend (Map<String, String>) -> Boolean?) {
    val done = kotlinx.coroutines.CompletableDeferred<Unit>()
    kotlinx.coroutines.withTimeoutOrNull(10 * 60_000L) {
        kotlinx.coroutines.coroutineScope {
            val waiting = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                app.pervestiga.core.catchReturn(port) { came ->
                    val q = came.substringAfter('?', "").split('&').associate { it.substringBefore('=') to java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }
                    val why = try { if (take(q) == null) return@catchReturn "This isn’t the one Pervestiga started."; null } catch (e: CancellationException) { throw e } catch (e: Exception) { said(e, "sign_in") }
                    if (why == null) done.complete(Unit) else done.completeExceptionally(FriendlyException(why))
                    why
                }
            }
            open(address)
            try { done.await() } finally { waiting.cancel() }
        }
    } ?: throw FriendlyException(unfinished)
}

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

    /** Brings a file of any size from a public address into the folder [into]; what it is called there. */
    suspend fun download(address: String, name: String?, into: File): File {
        val from = runCatching { URI(address.trim()) }.getOrNull()?.takeIf { it.scheme.equals("https", true) && !it.host.isNullOrEmpty() } ?: throw Notice("Give a public https address.")
        suspend fun public(at: URI) = withContext(Dispatchers.IO) { if (runCatching { java.net.InetAddress.getAllByName(at.host) }.getOrDefault(emptyArray()).any { it.isLoopbackAddress || it.isSiteLocalAddress || it.isLinkLocalAddress || it.isAnyLocalAddress }) throw Notice("That address isn’t a public one.") }
        public(from)
        val part = withContext(Dispatchers.IO) { into.mkdirs(); File.createTempFile("getting", ".part", into) }
        try {
            val a = http.sendAsync(HttpRequest.newBuilder(from).timeout(Duration.ofHours(2)).build(), HttpResponse.BodyHandlers.ofFile(part.toPath())).await()
            public(a.uri())
            if (a.statusCode() !in 200..299) throw Notice("The address answered ${a.statusCode()}. Nothing was saved.")
            val said = a.headers().firstValue("content-disposition").orElse(null)?.let { Regex("filename\\*?=(?:UTF-8'')?\"?([^\";]+)").find(it)?.groupValues?.get(1) }
            val called = safeName((name?.ifBlank { null } ?: said ?: from.path.orEmpty().trimEnd('/').substringAfterLast('/')).substringAfterLast('/').substringAfterLast('\\'), "data")
            return withContext(Dispatchers.IO) {
                val to = generateSequence(1) { it + 1 }.map { File(into, if (it == 1) called else "${called.substringBeforeLast('.')} $it" + called.substringAfterLast('.', "").let { e -> if (e.isEmpty()) "" else ".$e" }) }.first { !it.exists() }
                java.nio.file.Files.move(part.toPath(), to.toPath())
                to
            }
        } finally { part.delete() }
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
