package app.pervestiga.desktop

import app.pervestiga.core.LastRun
import app.pervestiga.core.Op
import app.pervestiga.core.OutputItem
import app.pervestiga.core.RunOutcome
import app.pervestiga.core.SavedOutputs
import app.pervestiga.core.cellsOf
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

/** The same notes on two computers of one account, with an account that keeps rows and files as the real one does. */
class SyncTest {
    @get:Rule val tmp = TemporaryFolder()

    private val tables = mapOf("notes" to LinkedHashMap<String, JsonObject>(), "cells" to LinkedHashMap(), "projects" to LinkedHashMap(), "experiment_runs" to LinkedHashMap(), "run_code" to LinkedHashMap())
    private val files = LinkedHashMap<String, ByteArray>()
    private val gone = ArrayList<Triple<String, String, Instant>>()
    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var down = false
    private var clock = Instant.parse("2026-12-24T10:00:00Z")
    private fun tick(): String { clock = clock.plusSeconds(200); return clock.toString().replace("Z", "+00:00") }
    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.path
            val body = x.requestBody.readBytes()
            asked += "${x.requestMethod} ${x.requestURI} ${if (body.size < 5_000) body.decodeToString() else ""}"
            val (status, out) = try { if (down) 503 to ByteArray(0) else answer(x.requestMethod, path, x.requestURI.rawQuery.orEmpty(), body) } catch (e: Throwable) { e.printStackTrace(); 500 to ByteArray(0) }
            x.sendResponseHeaders(status, if (out.isEmpty()) -1 else out.size.toLong())
            x.responseBody.use { it.write(out) }
        }
        start()
    }
    @After fun end() = server.stop(0)

    @Synchronized private fun answer(method: String, path: String, query: String, body: ByteArray): Pair<Int, ByteArray> {
        fun ok(e: JsonElement) = 200 to e.toString().encodeToByteArray()
        fun sent() = Json.parseToJsonElement(body.decodeToString())
        if ("token" in path) return 200 to """{"access_token":"t","expires_in":3600,"refresh_token":"r","user":{"id":"$WHO","email":"ada@example.com"}}""".encodeToByteArray()
        if ("profiles" in path) return 200 to """[{"username":"ada"}]""".encodeToByteArray()
        if ("/storage/" in path) {
            val name = path.substringAfter("run-outputs").trim('/')
            return when (method) {
                "POST" -> { files[name] = body; 200 to "{}".encodeToByteArray() }
                "DELETE" -> { sent().jsonObject.getValue("prefixes").jsonArray.forEach { files.remove(it.jsonPrimitive.content) }; 200 to "[]".encodeToByteArray() }
                else -> files[name]?.let { 200 to it } ?: (404 to "{}".encodeToByteArray())
            }
        }
        if ("sync_changes" in path) {
            val since = Instant.parse(sent().jsonObject.text("since")!!)
            fun news(t: String, k: String) = JsonArray(tables.getValue(t).values.filter { Instant.parse(it.text(k)) > since })
            return ok(buildJsonObject {
                put("at", clock.toString()); put("complete", true); put("notes", news("notes", "changed_at")); put("cells", news("cells", "updated_at"))
                put("deleted", JsonArray(gone.filter { it.third > since }.map { (k, id, _) -> buildJsonObject { put("kind", k); put("id", id) } }))
            })
        }
        if ("keep_run_code" in path) {
            val b = sent().jsonObject
            if (b.text("cell") in tables.getValue("cells")) tables.getValue("run_code").compute("${b.text("cell")} ${b.text("hash")}") { _, had ->
                buildJsonObject { put("cell_id", b.text("cell")); put("code_hash", b.text("hash")); put("code", b.text("ran")); put("last_ran_at", tick()); put("runs", (had?.text("runs")?.toInt() ?: 0) + 1) }
            }
            return 204 to ByteArray(0)
        }
        // The account gives each run its id itself, and has only those of cells that are there.
        if (path.endsWith("experiment_runs") && method == "POST") {
            val new = sent().jsonArray.map { it.jsonObject }
            if (new.any { "id" in it }) return 403 to """{"code":"42501","message":"permission denied for table experiment_runs"}""".encodeToByteArray()
            if (new.any { it.text("cell_id") !in tables.getValue("cells") }) return 409 to """{"code":"23503","message":"not there"}""".encodeToByteArray()
            return 201 to JsonArray(new.map { r -> java.util.UUID.randomUUID().toString().let { id -> JsonObject(r + mapOf("id" to JsonPrimitive(id), "ran_at" to JsonPrimitive(r.text("ran_at")!!.replace("Z", "+00:00")))).also { tables.getValue("experiment_runs")[id] = it } } }).toString().encodeToByteArray()
        }
        if ("share" in path) return shared(method, path, query, if (body.isEmpty()) JsonObject(emptyMap()) else sent().jsonObject)
        val table = path.substringAfterLast('/')
        val rows = tables.getValue(table)
        val where = query.split('&').filter { it.isNotEmpty() }.map { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }.filter { it.first !in setOf("select", "order", "limit") }
        val found = rows.values.filter { r -> where.all { (k, v) -> if (v == "is.null") r.text(k) == null else r.text(k) == v.removePrefix("eq.") } }
        return when (method) {
            "GET" -> ok(JsonArray(found))
            "POST" -> {
                val new = sent().let { if (it is JsonArray) it.map { r -> r.jsonObject } else listOf(it.jsonObject) }.map { r -> val t = tick(); JsonObject(r + mapOf("user_id" to JsonPrimitive(WHO), "created_at" to JsonPrimitive(t), "updated_at" to JsonPrimitive(t), "changed_at" to JsonPrimitive(t))) }
                if (new.any { it.text("id") in rows }) return 409 to """{"code":"23505","message":"duplicate key"}""".encodeToByteArray()
                new.forEach { rows[it.text("id")!!] = it }
                ok(JsonArray(new))
            }
            "PATCH" -> ok(JsonArray(found.map { r ->
                val t = JsonPrimitive(tick())
                val f = sent().jsonObject
                JsonObject(r + f + (if (f.keys == setOf("deleted_at")) mapOf("changed_at" to t) else mapOf("updated_at" to t, "changed_at" to t))).also { rows[r.text("id")!!] = it }
            }))
            else -> { found.forEach { rows.remove(it.text("id")); gone += Triple(table.dropLast(1), it.text("id")!!, Instant.parse(tick())) }; ok(JsonArray(found)) }
        }
    }

    /** What the account and the web do for sharing. */
    private var share: JsonObject? = null
    private val invited = LinkedHashSet<String>()
    private val forgotten = ArrayList<String>()
    private fun shared(method: String, path: String, query: String, body: JsonObject): Pair<Int, ByteArray> {
        fun no(status: Int, text: String) = status to text.encodeToByteArray()
        fun link(token: String, more: Map<String, JsonElement>) = JsonObject(mapOf("token" to JsonPrimitive(token), "show_code" to JsonPrimitive(true), "allow_copy" to JsonPrimitive(true), "indexable" to JsonPrimitive(false), "expires_at" to JsonNull, "views" to JsonPrimitive(0)) + more)
        when (path.substringAfterLast('/')) {
            "refresh" -> { body.getValue("tokens").jsonArray.mapTo(forgotten) { it.jsonPrimitive.content }; return no(204, "") }
            "invite" -> return if (body.text("username") == "grace") { invited += "grace"; no(200, """{"username":"grace"}""") } else no(400, """{"error":"No one has that username","code":"notice"}""")
            "share_people" -> return no(200, JsonArray(invited.map { buildJsonObject { put("user_id", "id-$it"); put("username", it); put("added_at", "2026-12-24T10:00:00Z"); put("accepted", false) } }).toString())
            "share_remove" -> { invited -= body.text("person")!!.removePrefix("id-"); return no(200, "null") }
            "share_reset" -> { share = share?.let { JsonObject(it + ("token" to JsonPrimitive("second"))) } ?: return no(400, """{"code":"P0002","message":"This note isn't shared"}"""); return no(200, "\"second\"") }
        }
        if (method == "POST") {
            // As the database has it: only a note that is there can be shared.
            if (body.text("note_id") !in tables.getValue("notes")) return no(409, """{"code":"23503","message":"not there"}""")
            share = link("first", body)
        }
        assertTrue(method == "POST" || query == "note_id=eq.${share?.text("note_id") ?: query.substringAfter("eq.")}")
        if (method == "PATCH") share = share?.let { JsonObject(it + body) }
        val now = listOfNotNull(share)
        if (method == "DELETE") share = null
        return no(200, JsonArray(now).toString())
    }

    private fun bench(name: String): Workbench {
        val computer = object : Computer {
            override val own get() = File(tmp.root, "$name/own")
            override val notes get() = File(tmp.root, "$name/Pervestiga")
            override fun shell(environment: File?, work: File) = ShellStart(emptyList())
            override fun reveal(file: File) {}
            override fun trash(file: File) = file.deleteRecursively()
        }
        return "http://127.0.0.1:${server.address.port}".let { Workbench(computer, CoroutineScope(SupervisorJob() + Dispatchers.Default), Site(it, it, "key")) }.also { runBlocking { it.library.open(); it.account.signIn("ada@example.com", "right pass") } }
    }
    private suspend fun Workbench.note(title: String, text: String, vararg code: String): String {
        val p = Page(library.create(title), library)
        p.body.replace(text, 0); p.write()
        code.forEach { p.add(code = it) }
        p.flush()
        return p.id
    }
    private fun Workbench.write(id: String, text: String) = library.change(Op.PatchNote(id, JsonObject(mapOf("notes" to JsonPrimitive(text)))))
    private fun Workbench.code(cell: String, text: String) = library.change(Op.PatchCell(cell, JsonObject(mapOf("content" to JsonPrimitive(text)))))
    private fun Workbench.cells(id: String) = library.data.value.cellsOf(id)
    private fun Workbench.text(id: String) = library.data.value.notes.getValue(id).notes
    private suspend fun Workbench.sync() = assertTrue(sync.notes.value.toString(), sync.look())
    /** One note on both computers. */
    private suspend fun both(vararg code: String): Triple<Workbench, Workbench, String> {
        val a = bench("a"); val b = bench("b")
        val id = a.note("Loss", "first", *code)
        a.sync.on(listOf(id)); a.sync()
        b.sync.bring(id)
        return Triple(a, b, id)
    }

    @Test fun onlyWhatWasChosenIsSent() = runBlocking {
        val a = bench("a")
        a.note("Private", "nobody sees this", "secret = 1")
        val id = a.note("Loss", "text", "print(1)")
        asked.clear()
        a.sync()
        assertEquals(emptyList<String>(), asked.toList())
        a.sync.on(listOf(id)); a.sync()
        assertEquals(setOf(id), tables.getValue("notes").keys)
        assertFalse(asked.any { "secret" in it || "nobody" in it || "Private" in it })
        assertEquals(Sync.State.Synced, a.sync.notes.value[id])
        // In step: it is not sent again.
        asked.clear(); a.sync()
        assertEquals(listOf("POST"), asked.map { it.substringBefore(' ') })
        // All of them, once the user says so.
        a.sync.everything(true); a.sync()
        assertEquals(2, tables.getValue("notes").size)
    }

    @Test fun aSharedNoteIsInTheAccount() = runBlocking {
        val a = bench("a")
        a.note("Private", "nobody sees this")
        val id = a.note("Loss", "text", "print(1)")
        assertNull(a.shares.of(id))
        // Looking at whether it is shared sends nothing.
        assertTrue(tables.getValue("notes").isEmpty())
        val s = a.shares.start(id)
        assertEquals(setOf(id), tables.getValue("notes").keys)
        assertEquals(Sync.State.Synced, a.sync.notes.value[id])
        assertEquals("people", s.access)
        assertTrue(a.shares.link(s).endsWith("/s/first"))
        // Each change is the account's, and the page the web kept is let go.
        val open = a.shares.showCode(a.shares.access(s, "link"), false)
        assertEquals("link", open.access); assertFalse(open.showCode)
        assertEquals("2027-01-01T00:00:00Z", a.shares.ends(open, Instant.parse("2027-01-01T00:00:00Z")).expiresAt)
        assertNull(a.shares.ends(open, null).expiresAt)
        assertEquals(List(4) { "first" }, forgotten)
        assertEquals("grace", a.shares.invite(id, " @grace "))
        val grace = a.shares.readers(id).single()
        assertFalse(grace.accepted)
        assertEquals("No one has that username", runCatching { a.shares.invite(id, "nobody") }.exceptionOrNull()!!.message)
        a.shares.remove(open, grace)
        assertTrue(a.shares.readers(id).isEmpty())
        assertEquals("second", a.shares.renew(open)!!.token)
        assertEquals(setOf("first", "second"), forgotten.toSet())
        a.shares.stop(a.shares.of(id)!!)
        assertNull(a.shares.of(id))
        assertEquals("This note isn't shared.", runCatching { a.shares.renew(open) }.exceptionOrNull()!!.message)
        assertEquals("This note is no longer shared.", runCatching { a.shares.access(open, "link") }.exceptionOrNull()!!.message)
        // Without a connection nothing is shared, and it says why.
        val other = a.note("Second", "text")
        down = true
        assertTrue(runCatching { a.shares.start(other) }.isFailure)
        down = false
        assertNull(share)
    }

    @Test fun aNoteIsTheSameOnBoth() = runBlocking {
        val (a, b, id) = both("x = 1", "y = 2")
        assertEquals("first", b.text(id))
        assertEquals(Sync.State.Synced, b.sync.notes.value[id])
        assertEquals(listOf("x = 1", "y = 2"), b.cells(id).map { it.content })
        assertTrue(File(b.library.folder(id), "cells").list()!!.size == 2)
        // Different cells changed on each, and the text: all of it is there on both.
        a.code(a.cells(id)[0].id, "x = 10"); b.code(b.cells(id)[1].id, "y = 20"); b.write(id, "second")
        a.sync(); b.sync(); a.sync()
        for (w in listOf(a, b)) { assertEquals(listOf("x = 10", "y = 20"), w.cells(id).map { it.content }); assertEquals("second", w.text(id)); assertEquals(1, w.library.data.value.notes.size) }
        // The order, a title and a project.
        a.library.arrange(a.cells(id).map { it.id }.reversed())
        a.library.rename(id, "Loss curve"); a.library.createProject("Steel"); assertNull(a.move(id, "Steel"))
        a.sync(); b.sync()
        assertEquals(listOf("y = 20", "x = 10"), b.cells(id).map { it.content })
        assertEquals("Steel/Loss curve", b.library.folder(id).relativeTo(b.library.root).invariantSeparatorsPath)
        assertEquals("Steel", tables.getValue("projects").values.single().text("name"))
    }

    @Test fun figuresGoAlong() = runBlocking {
        val (a, b, id) = both("plot()")
        val cell = a.cells(id)[0].id
        suspend fun ran(at: String, bytes: ByteArray) {
            val out = a.library.run(id, cell, java.util.UUID.randomUUID().toString()).apply { mkdirs() }
            File(out, "1.png").writeBytes(bytes)
            val r = LastRun(RunOutcome.Ok, "done\n", "", null, null, 5, "computer", "h", at, SavedOutputs(items = listOf(OutputItem("image", files = mapOf("png" to "1.png"))), dir = "$cell/${out.name}"))
            a.library.change(Op.PatchCell(cell, JsonObject(mapOf("last_run" to Json { encodeDefaults = true }.encodeToJsonElement(LastRun.serializer(), r)))))
        }
        ran("2026-12-24T10:00:00Z", byteArrayOf(1, 2, 3))
        a.sync(); b.sync()
        val r = b.cells(id)[0].lastRun!!
        assertEquals("done\n", r.stdout)
        assertEquals("browser", tables.getValue("cells").values.single().getValue("last_run").jsonObject.text("where"))
        assertEquals(3L, File(b.library.made(id, r.outputs!!.dir), "1.png").length())
        assertTrue(File(b.library.folder(id), "results").walk().any { it.extension == "png" })
        // The next run takes the last one's place, there too.
        ran("2026-12-24T11:00:00Z", byteArrayOf(1, 2, 3, 4))
        a.sync(); b.sync()
        assertEquals(4, files.values.single().size)
        assertEquals(4L, File(b.library.made(id, b.cells(id)[0].lastRun!!.outputs!!.dir), "1.png").length())
        asked.clear(); b.sync(); a.sync()
        assertFalse(asked.any { it.startsWith("PATCH") })
    }

    /** A run of a cell, as the app keeps one. */
    private suspend fun Workbench.ran(id: String, cell: String, at: String, accuracy: Double) {
        val code = library.data.value.cells.getValue(cell).content
        val r = LastRun(RunOutcome.Ok, "", "", null, null, 5, "computer", app.pervestiga.core.codeHash(code), at, null, mapOf("accuracy" to JsonPrimitive(accuracy)))
        library.change(Op.PatchCell(cell, JsonObject(mapOf("last_run" to Json { encodeDefaults = true }.encodeToJsonElement(LastRun.serializer(), r)))))
        log.keep(id, cell, code, r)
    }
    private fun Workbench.scores(id: String) = log.runs(id).value.map { it.logged.getValue("accuracy").jsonPrimitive.content }

    @Test fun theRunsOfEveryDeviceAreOnEach() = runBlocking {
        val a = bench("a"); val b = bench("b")
        val id = a.note("Loss", "first", "x = 1", "gone = 1")
        val (cell, other) = a.cells(id).map { it.id }
        // Before it syncs they are here alone, and nobody is told.
        a.ran(id, cell, "2026-12-24T10:00:00.120Z", 0.5); a.ran(id, other, "2026-12-24T10:01:00.120Z", 0.55)
        a.library.change(Op.DeleteCell(other))
        assertTrue(asked.none { "experiment_runs" in it || "run_code" in it })
        a.sync.on(listOf(id)); a.sync(); a.log.refresh(id)
        assertEquals(listOf("0.5"), tables.getValue("experiment_runs").values.map { it.getValue("logged").jsonObject.text("accuracy") })
        assertEquals(listOf("0.55", "0.5"), a.scores(id)) // the one of a cell that has gone stays here
        b.sync.bring(id); b.log.refresh(id)
        assertEquals(listOf("0.5"), b.scores(id))
        // One more on each, with other code.
        a.ran(id, cell, "2026-12-24T11:00:00.120Z", 0.6)
        b.code(cell, "x = 2"); b.ran(id, cell, "2026-12-24T12:00:00.120Z", 0.7)
        a.sync(); b.sync(); a.sync(); a.log.refresh(id); b.log.refresh(id); a.log.refresh(id)
        assertEquals(listOf("0.7", "0.6", "0.55", "0.5"), a.scores(id)); assertEquals(listOf("0.7", "0.6", "0.5"), b.scores(id))
        assertEquals(3, tables.getValue("experiment_runs").size)
        // The code of a run there is read here, whole.
        val ran = a.log.list(cell).first { it.hash == app.pervestiga.core.codeHash("x = 2") }
        assertEquals("x = 2", a.log.read(cell, ran.hash))
        assertEquals("x = 1", b.log.read(cell, app.pervestiga.core.codeHash("x = 1")))
        // Removed on one, it goes from both.
        a.log.remove(id, a.log.runs(id).value.first { it.logged.getValue("accuracy").jsonPrimitive.content == "0.7" }.id); b.log.refresh(id)
        assertEquals(listOf("0.6", "0.5"), b.scores(id))
        // Without a connection a run is kept here, and goes once there is one.
        down = true
        b.ran(id, cell, "2026-12-24T13:00:00.120Z", 0.8); b.sync.look(); b.log.refresh(id)
        assertEquals(listOf("0.8", "0.6", "0.5"), b.scores(id))
        assertEquals("x = 2", b.log.read(cell, app.pervestiga.core.codeHash("x = 2")))
        down = false
        b.sync(); b.log.refresh(id); a.sync(); a.log.refresh(id)
        assertEquals("0.8", a.scores(id).first())
    }

    @Test fun aNewAttemptIsOneOnEveryDevice() = runBlocking {
        val (a, b, id) = both("lr = 0.1")
        File(a.library.folder(id), "helper.py").writeText("rate = 1")
        File(a.library.folder(id), "data/in.csv").writeText("x")
        a.library.create("Below", null, parent = id)
        val new = a.library.attempt(id, "Lower the rate")
        // What its code imports and reads came with it; the note's results and sub-notes didn't.
        assertEquals("rate = 1" to "x", File(a.library.folder(new), "helper.py").readText() to File(a.library.folder(new), "data/in.csv").readText())
        assertFalse(File(a.library.folder(new), "Below").exists())
        val n = a.library.data.value.notes.getValue(new)
        assertEquals("Loss (attempt 2)", n.title); assertEquals(id, n.derivedFrom)
        assertTrue("Lower the rate" in n.notes && "first" in n.notes)
        assertEquals(listOf("lr = 0.1"), a.cells(new).map { it.content })
        assertTrue(File(a.library.folder(new), "note.md").readText().contains("Lower the rate"))
        // The app is opened again: it still is one.
        assertEquals(id, Library(a.library.root, a.computer.records).also { it.open() }.data.value.notes.getValue(new).derivedFrom)
        a.sync.on(listOf(new)); a.sync()
        assertEquals(id, tables.getValue("notes").getValue(new).text("derived_from"))
        b.sync.bring(new)
        assertEquals(id, b.library.data.value.notes.getValue(new).derivedFrom)
        // One of a note that wasn't there yet: told once that one is.
        val c = a.note("Alone", "text"); val d = a.library.attempt(c, "Something")
        a.sync.on(listOf(d)); a.sync()
        assertNull(tables.getValue("notes").getValue(d).text("derived_from"))
        a.sync.on(listOf(c)); a.sync(); a.sync(); a.sync()
        assertEquals(c, tables.getValue("notes").getValue(d).text("derived_from"))
        asked.clear(); a.sync()
        assertFalse(asked.any { it.startsWith("PATCH") })
    }

    @Test fun theSameTextWrittenOnBothIsKeptTwice() = runBlocking {
        val (a, b, id) = both("x = 1")
        a.write(id, "from a"); b.write(id, "from b")
        a.sync(); b.sync(); b.sync(); a.sync()
        a.sync.look()
        assertEquals("from b", b.text(id)); assertEquals("from b", a.text(id))
        val copy = b.library.data.value.notes.values.single { it.id != id }
        assertEquals("Loss (Conflicted copy)", copy.title)
        assertEquals("from a", copy.notes)
        assertEquals("x = 1", b.cells(copy.id).single().content)
        assertTrue(copy.id in tables.getValue("notes"))
        assertTrue(b.library.said.value.getValue(id).single().contains("Conflicted copy"))
        assertEquals(1, a.sync.there().size)
    }

    @Test fun aCellDeletedInOnePlaceAndChangedInTheOtherStays() = runBlocking {
        val (a, b, id) = both("x = 1", "y = 2", "z = 3")
        a.cells(id).take(2).forEach { a.library.change(Op.DeleteCell(it.id)) }
        b.code(b.cells(id)[0].id, "x = 100")
        a.sync(); b.sync(); a.sync()
        assertEquals(b.cells(id).map { it.content }.toSet(), a.cells(id).map { it.content }.toSet())
        assertTrue("x = 100" in a.cells(id).map { it.content })
        assertEquals(2, a.cells(id).size)
    }

    @Test fun nothingIsDeletedBecauseSomethingIsMissing() = runBlocking {
        val (a, b, id) = both("x = 1")
        // Taken away in the file manager: the account keeps it.
        a.library.folder(id).deleteRecursively(); a.library.look(); a.sync()
        assertNull(tables.getValue("notes").getValue(id).text("deleted_at"))
        // Deleted in the app: it goes to Recently deleted, also when there was no connection then.
        down = true
        assertNull(b.delete(id)); assertFalse(b.sync.look())
        down = false
        b.sync()
        assertTrue(tables.getValue("notes").getValue(id).text("deleted_at") != null)
        assertFalse(id in b.sync.notes.value)
    }

    @Test fun aNoteDeletedInTheAccountStaysHere() = runBlocking {
        val (a, b, id) = both("x = 1")
        assertNull(a.delete(id)); a.sync(); b.sync()
        assertEquals("first", b.text(id))
        assertFalse(id in b.sync.notes.value)
        assertTrue(b.library.said.value.getValue(id).single().startsWith("This note was deleted from the cloud"))
        b.write(id, "goes on here"); asked.clear(); b.sync()
        assertFalse(asked.any { "goes on" in it })
    }

    @Test fun turnedOffItIsNotSent() = runBlocking {
        val (a, _, id) = both("x = 1")
        a.sync.off(id, delete = false)
        a.write(id, "only here"); asked.clear(); a.sync()
        assertEquals(emptyList<String>(), asked.toList())
        assertEquals("first", tables.getValue("notes").getValue(id).text("notes"))
        // Chosen again, with the other one as it was: both are kept.
        a.sync.on(listOf(id)); a.sync(); a.sync.look()
        assertEquals("only here", tables.getValue("notes").getValue(id).text("notes"))
        a.sync.off(id, delete = true)
        assertTrue(tables.getValue("notes").getValue(id).text("deleted_at") != null)
        assertEquals("only here", a.text(id))
    }

    @Test fun whatWasWrittenWithoutAConnectionGoesLater() = runBlocking {
        val (a, b, id) = both("x = 1")
        a.account.signOut()
        a.write(id, "later"); a.sync.look()
        assertEquals(Sync.State.Waiting("Sign in to save to cloud"), a.sync.notes.value[id])
        a.account.signIn("ada@example.com", "right pass")
        down = true; assertFalse(a.sync.look()); assertTrue(a.sync.notes.value[id] is Sync.State.Waiting)
        down = false; a.sync(); b.sync()
        assertEquals("later", b.text(id))
    }

    private companion object { const val WHO = "11111111-1111-1111-1111-111111111111" }

    private fun Workbench.up(id: String) = library.data.value.notes.getValue(id).parentId
    private fun Workbench.at(id: String) = library.folder(id).relativeTo(library.root).invariantSeparatorsPath
    private fun cloud(id: String) = tables.getValue("notes").getValue(id).text("parent_id")

    @Test fun aSubNoteIsUnderItsNoteOnBoth() = runBlocking {
        val a = bench("a"); val b = bench("b")
        a.library.createProject("Steel")
        val main = a.library.create("Main", "Steel")
        val sub = a.library.create("Sub", parent = main)
        a.sync.on(listOf(sub, main)); a.sync()
        assertEquals(main, cloud(sub))
        // The sub-note came first: it goes in its note's folder once that is here too.
        b.sync.bring(sub)
        assertEquals("Steel/Sub", b.at(sub))
        b.sync.bring(main); b.sync(); b.sync()
        assertEquals("Steel/Main/Sub" to main, b.at(sub) to b.up(sub))
        assertEquals(main, cloud(sub))
        // Moved out on one, it is out on the other; and in again.
        assertEquals(null, b.move(sub, null)); b.sync(); a.sync()
        assertEquals(null, cloud(sub))
        assertEquals("Sub" to null, a.at(sub) to a.up(sub))
        assertEquals(null, a.move(sub, null, main)); a.sync(); b.sync()
        assertEquals("Steel/Main/Sub", b.at(sub))
        // In step: nothing goes back and forth.
        a.sync(); b.sync(); asked.clear(); a.sync(); b.sync()
        assertFalse(asked.toString(), asked.any { it.startsWith("PATCH") })
        // The note goes on one: its sub-note stays on both.
        assertEquals(null, a.delete(main)); a.sync(); b.sync(); a.sync()
        assertEquals(null, cloud(sub))
        assertEquals("Steel/Sub", a.at(sub))
        assertTrue(sub in b.library.data.value.notes)
    }

    @Test fun whatEarlierVersionsBroughtGoesUnderItsNote() = runBlocking {
        val a = bench("a")
        val main = a.library.create("Main"); val sub = a.library.create("Sub")
        a.sync.on(listOf(main, sub)); a.sync()
        // As an earlier version left it: the account says it is a sub-note, and here it is beside its note.
        tables.getValue("notes").let { n -> n[sub] = JsonObject(n.getValue(sub) + ("parent_id" to JsonPrimitive(main))) }
        a.write(sub, "x"); a.sync()
        assertEquals("Main/Sub" to main, a.at(sub) to cloud(sub))
    }

    @Test fun aNoteThatIsOnlyHereIsNotNamedInTheAccount() = runBlocking {
        val a = bench("a")
        val main = a.library.create("Private"); val sub = a.library.create("Sub", parent = main)
        a.sync.on(listOf(sub)); a.sync()
        assertEquals(null, cloud(sub))
        assertEquals("Private/Sub", a.at(sub))
        a.sync.on(listOf(main)); a.sync(); a.sync()
        assertEquals(main, cloud(sub))
    }
}
