package app.pervestiga.ui

import kotlinx.coroutines.launch
import org.junit.After
import java.net.InetSocketAddress
import com.sun.net.httpserver.HttpServer
import app.pervestiga.desktop.Site
import app.pervestiga.core.codeHash
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import app.pervestiga.core.LastRun
import app.pervestiga.core.Op
import app.pervestiga.core.OutputItem
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.SavedOutputs
import app.pervestiga.core.cellsOf
import app.pervestiga.core.formatLink
import app.pervestiga.desktop.Computer
import app.pervestiga.desktop.Page
import app.pervestiga.desktop.ShellStart
import app.pervestiga.desktop.Workbench
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO

/** What cells read, the user's models, and what others share with them. */
@OptIn(ExperimentalComposeUiApi::class)
class DataPagesTest : WindowTest() {
    private val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
    private val stored = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    @Volatile private var pending = true
    @Volatile private var connected = false
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val body = x.requestBody.readBytes()
            val what = "${x.requestMethod} ${x.requestURI}"
            asked += "$what ${if (body.size < 2000) body.decodeToString() else "…"}"
            var status = 200
            val out: ByteArray = when {
                "token" in what -> """{"access_token":"t","expires_in":3600,"refresh_token":"r","user":{"id":"u","email":"ada@example.com"}}"""
                "profiles" in what -> """[{"username":"ada"}]"""
                "/object/list/datasets" in what -> stored.entries.joinToString(",", "[", "]") { (n, b) -> """{"name":"$n","updated_at":"2026-12-24T10:00:00Z","metadata":{"size":${b.size}}}""" }
                "/object/authenticated/datasets/u/" in what -> null.also { x.sendResponseHeaders(200, 0); x.responseBody.use { o -> o.write(stored.getValue(java.net.URLDecoder.decode(x.requestURI.path.substringAfterLast('/'), "UTF-8"))) } } ?: return@createContext
                "POST /storage/v1/object/datasets/u/" in what -> "{}".also { stored[java.net.URLDecoder.decode(x.requestURI.path.substringAfterLast('/'), "UTF-8")] = body }
                "DELETE /storage/v1/object/datasets" in what -> "[]".also { Json.parseToJsonElement(body.decodeToString()).let { it as JsonObject }.getValue("prefixes").toString().let { p -> stored.keys.removeIf { it in p } } }
                "shared_with_me" in what -> """[{"note_id":"n1","title":"Salt","token":"tok","author":"grace","added_at":"2026-12-24T10:00:00Z","pending":$pending},{"note_id":"n2","title":"Learning rates","token":"tok2","author":"alan","added_at":"2026-12-24T10:00:00Z"}]"""
                "share_respond" in what -> "null".also { pending = false }
                "/api/data/search?q=" in what -> """{"results":[{"source":"openml","id":"61","title":"iris","detail":"150 rows","page":"https://www.openml.org/d/61"},{"source":"zenodo","id":"9","title":"Iris images","detail":"2 files"}],"missed":["figshare"]}"""
                "/api/data/search?source=openml" in what -> """{"files":[{"name":"iris.csv","size":4551,"url":"https://example.com/iris.csv"}]}"""
                "/api/usage" in what -> """{"ai_own_24h":100,"ai_oldest_at":"2026-12-24T10:00:00.123+00:00","ai_credits_month":212.5,"ai_month_resets_at":"2027-01-01T12:00:00Z","server_runs_24h":3}"""
                "DELETE /api/account" in what -> """{"deleted":true}"""
                "/api/data-keys" in what -> """{"hf":$connected,"hfUser":${if (connected) "\"ada\"" else "null"}}"""
                "/api/lab/models" in what -> """{"models":[{"id":"openai-community/gpt2","task":"text-generation","library":"transformers","params":137000000,"downloads":16000000}]}"""
                "/api/lab/push" in what -> { status = 403; """{"error":"Connect Hugging Face first.","code":"notice","offer":"hf"}""" }
                "/api/lab" in what -> """{"entries":[{"path":"models/tiny","kind":"transformers","size":52428800,"modified":"2026-12-20T10:00:00Z","base":"LlamaForCausalLM","generates":true}]}"""
                "/api/connect/app" in what -> """{"url":"${"http://127.0.0.1:${x.localAddress.port}"}/go"}"""
                "/api/connect/finish" in what -> """{"provider":"hf"}""".also { connected = true }
                else -> "[]"
            }.encodeToByteArray()
            x.sendResponseHeaders(status, out.size.toLong()); x.responseBody.use { it.write(out) }
        }
        start()
    }
    override val site get() = "http://127.0.0.1:${server.address.port}".let { Site(it, it, "key") }
    @After fun end() = server.stop(0)
    private fun signIn() = runBlocking { bench.account.signIn("ada@example.com", "secret") }
    private fun until(what: String, sees: () -> Boolean) { repeat(200) { if (sees()) return; Thread.sleep(50) }; throw AssertionError("$what: $asked") }

    @Test fun whatTheNoteReads() {
        val id = note("Rust in salt water")
        File(library.folder(id), "data/raw").mkdirs()
        File(library.folder(id), "data/nails.csv").writeText("a,b\n1,2\n"); File(library.folder(id), "data/raw/week 1.parquet").writeBytes(ByteArray(3_000_000))
        desk.open(id); desk.show(Desk.Over.Data)
        window({ DataPage(desk) }) {
            wait("nails.csv"); wait("raw/week 1.parquet"); wait("Sign in")
            assertTrue(asked.isEmpty()) // nothing of it is anyone's before the user signs in
            keep("data")
            signIn(); bench.datasets.begin()
            wait("Upload files")
            runBlocking { bench.datasets.keep(listOf(File(tmp.root, "my scores.csv").apply { writeText("x\n1\n") })) }
            wait("my scores.csv")
            type("iris"); click("Search", last = true)
            wait("Iris images")
            click("150 rows"); wait("iris.csv")
            keep("data-found")
        }
        // In another theme, with no note.
        dark = false
        runBlocking { bench.datasets.remove("my scores.csv") }
        assertTrue(stored.isEmpty())
        window({ DataPage(desk) }) { wait("nails.csv"); keep("data-light") }
    }

    @Test fun whatACellNamesComesFromTheAccount() = runBlocking {
        val id = note("Reads"); val dir = library.folder(id)
        signIn(); stored["scores.csv"] = "x\n1\n".encodeToByteArray(); stored["my own.csv"] = byteArrayOf(1); stored["other.csv"] = byteArrayOf(1)
        File(dir, "data").mkdirs(); File(dir, "data/my own.csv").writeText("mine")
        val said = mutableListOf<String>()
        bench.datasets.place("open('scores.csv')", dir) { said += it } // not known yet: nothing waits for it
        assertTrue(said.isEmpty())
        bench.datasets.refresh()
        bench.datasets.place("open('scores.csv'); open('my own.csv')", dir) { said += it }
        assertEquals(listOf("Loading scores.csv"), said)
        assertEquals("x\n1\n", File(dir, "scores.csv").readText())
        assertTrue(!File(dir, "my own.csv").exists() && !File(dir, "other.csv").exists())
        File(dir, "scores.csv").writeText("changed here")
        bench.datasets.place("open('scores.csv')", dir) { said += it }
        assertEquals("changed here", File(dir, "scores.csv").readText())
    }

    @Test fun theUsersModels() {
        desk.show(Desk.Over.Models)
        window({ ModelsPage(desk) }) { wait("Sign in"); keep("models-out"); assertTrue(asked.none { "/api/lab" in it }) }
        signIn()
        window({ ModelsPage(desk) }) {
            wait("tiny"); wait("Connect Hugging Face")
            type("gpt2"); click("Any task"); wait("Text generation"); keep("tasks"); click("Text generation")
            wait("openai-community/gpt2")
            keep("models")
        }
    }

    @Test fun huggingFaceIsConnectedInTheBrowser() = runBlocking {
        val opened = java.util.concurrent.CopyOnWriteArrayList<String>()
        val cloud = app.pervestiga.desktop.Cloud(app.pervestiga.desktop.Account(File(tmp.root, "hf"), computer, site) { opened += it }.also { it.signIn("ada@example.com", "secret") }, site)
        val going = CoroutineScope(Dispatchers.IO).let { s -> kotlinx.coroutines.CompletableDeferred<Unit>().also { d -> s.launch { try { cloud.connectHuggingFace(); d.complete(Unit) } catch (e: Exception) { d.completeExceptionally(e) } } } }
        until("asked for the way") { asked.any { "/api/connect/app" in it } }
        val b = Json.parseToJsonElement(asked.first { "/api/connect/app" in it }.substringAfter("app ")) as JsonObject
        val port = b.getValue("port").toString().toInt(); val mark = (b.getValue("nonce") as JsonPrimitive).content
        fun visit(q: String) = java.net.URI("http://127.0.0.1:$port/connected?$q").toURL().readText()
        until("listens") { runCatching { visit("n=someone-else&r=x") }.isSuccess }
        assertTrue(asked.none { "/api/connect/finish" in it })
        visit("p=hf&n=$mark&r=sealed")
        kotlinx.coroutines.withTimeout(5_000) { going.await() }
        assertTrue(asked.any { "/api/connect/finish" in it && "sealed" in it })
        assertTrue(opened.single().endsWith("/go"))
        assertEquals("ada", cloud.huggingFace().user)
    }

    @Test fun whatOthersShare() {
        val id = note("Mine"); desk.open(id); signIn()
        window({ DataPage(desk) }) {
            wait("Shared with me"); wait("@grace shared “Salt”"); wait("Learning rates")
            keep("shared")
            click("Accept")
            until("answered") { !pending }
            wait("@grace"); draw()
            repeat(50) { if (find("Invitations") != null) draw() }
            assertNull(find("Invitations"))
        }
    }

    @Test fun theAccountsOwn() {
        val id = note("Mine"); desk.open(id)
        window({ DataPage(desk) }) { click("Settings"); wait("Sign up"); assertNull(find("Usage")); assertNull(find("Delete account")); keep("menu-out") }
        signIn()
        window({ DataPage(desk) }) {
            click("Settings"); wait("Delete account"); keep("menu-in"); click("Usage")
            wait("Limit reached · 100"); wait("212.5 / 1,000"); wait("3 / 20"); wait("Renews 1 Jan"); wait("Next one at")
            keep("usage")
            click("Close", last = true); draw()
            click("Settings"); click("Delete account"); wait("Type ada to confirm")
            click("Delete account", last = true); draw() // its name isn't there yet
            assertTrue(asked.none { "/api/account" in it })
            type("Ada"); keep("delete"); click("Delete account", last = true)
            until("deleted") { asked.any { "DELETE /api/account" in it && "Ada" in it } && bench.account.who.value == null }
            assertTrue("Your account was deleted" in desk.told!!) // which the window itself shows
            assertTrue(library.folder(id).isDirectory && library.data.value.notes[id] != null)
        }
    }
}
