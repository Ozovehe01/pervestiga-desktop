package app.pervestiga.desktop

import app.pervestiga.core.RunOutcome
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.util.concurrent.CopyOnWriteArrayList

/** Cells in the cloud, against a server of the test's own that answers as ours does. */
class CloudTest {
    @get:Rule val tmp = TemporaryFolder()
    private val asked = CopyOnWriteArrayList<String>()
    @Volatile private var going = true
    @Volatile private var full = false
    @Volatile private var kind = "image"
    private val at = "2026-12-24T10:00:00Z"
    private val done get() = """{"id":"r1","status":"done","startedAt":"$at","notice":"[Pervestiga] Ran on a T4 GPU.\n","result":{"outcome":"ok","stdout":"3 epochs\n","ms":1200,"outputs":{"manifest":{"version":1,"items":[{"kind":"$kind","files":{"png":"1.png"},"title":"Loss"}],"notes":[]},"files":{"1.png":"iVBORw0KGgo="}}}}"""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val what = "${x.requestMethod} ${x.requestURI}"
            asked += what + " " + x.requestBody.readBytes().decodeToString()
            val (status, text) = when {
                "grant_type=password" in what -> 200 to """{"access_token":"t1","expires_in":3600,"refresh_token":"r","user":{"id":"u1","email":"ada@example.com"}}"""
                "profiles" in what -> 200 to """[{"username":"ada"}]"""
                what == "POST /api/runs" -> if (full) 429 to """{"error":"You’ve used today’s 20 GPU runs.","code":"notice","retryAfter":60}""" else 200 to """{"id":"r1","status":"running","startedAt":"$at"}"""
                what == "GET /api/runs/r1" -> 200 to if (going) """{"id":"r1","status":"running","startedAt":"$at","live":{"phase":"running","elapsedSec":3,"line":"epoch 1"}}""" else done
                what == "DELETE /api/runs/r1" -> 200 to """{"id":"r1","status":"stopped","startedAt":"$at"}"""
                else -> 200 to "{}"
            }
            val bytes = text.toByteArray()
            x.sendResponseHeaders(status, bytes.size.toLong())
            x.responseBody.use { it.write(bytes) }
        }
        start()
    }
    @After fun end() = server.stop(0)

    private val computer = object : Computer {
        override val own get() = File(tmp.root, "own")
        override val notes get() = File(tmp.root, "notes")
        override fun shell(environment: File?, work: File) = ShellStart(emptyList())
        override fun reveal(file: File) {}
    }
    private fun bench(): Workbench = "http://127.0.0.1:${server.address.port}".let { Workbench(computer, CoroutineScope(SupervisorJob() + Dispatchers.Default), Site(it, it, "key")) }.also { runBlocking { it.library.open() } }
    private fun Workbench.cell(code: String): Pair<String, String> = runBlocking {
        account.signIn("ada@example.com", "right pass")
        val p = Page(library.create("Cloud"), library)
        val c = p.add(code = code); p.flush()
        p.id to c
    }
    private fun Workbench.last(cell: String) = library.data.value.cells.getValue(cell).lastRun
    private fun until(what: () -> Boolean) = runBlocking { withTimeout(20_000) { while (!what()) delay(20) } }

    @Test fun itsOutputAndFilesAreTheNotes() = runBlocking {
        val b = bench()
        val (note, cell) = b.cell("# gpu: T4\nprint('x')")
        val job = b.cells.run(note, cell)
        until { b.cells.going.value[cell]?.status == "Running in the cloud · epoch 1" }
        assertFalse(b.busy) // nothing of it is in the folder
        going = false
        job.join()
        val last = b.last(cell)!!
        assertEquals(RunOutcome.Ok, last.outcome)
        assertEquals("server", last.where)
        assertEquals("3 epochs\n", last.stdout)
        assertEquals("[Pervestiga] Ran on a T4 GPU.\n", last.stderr)
        assertEquals(1200, last.ms)
        assertEquals(8L, File(b.library.made(note, last.outputs!!.dir), "1.png").length())
        assertTrue(asked.last().startsWith("PATCH /rest/v1/server_runs?id=eq.r1 {\"result\":null}")) // ours is gone
        assertTrue(File(b.library.folder(note), "results").walk().any { it.extension == "png" })
    }

    @Test fun aFigureThatCantBeReadLeavesTheText() = runBlocking {
        val b = bench()
        val (note, cell) = b.cell("print('x')")
        going = false; kind = "hologram"
        b.cells.run(note, cell, away = true).join()
        assertEquals("3 epochs\n", b.last(cell)!!.stdout)
        assertTrue("figures" in b.cells.refusals.value.getValue(cell))
    }

    @Test fun aLimitIsNotTheCodesError() = runBlocking {
        val b = bench()
        val (note, cell) = b.cell("print('x')")
        full = true
        b.cells.run(note, cell, away = true).join()
        assertEquals("You’ve used today’s 20 GPU runs.", b.cells.refusals.value[cell])
        assertNull(b.last(cell))
        b.account.signOut()
        b.cells.run(note, cell, away = true).join()
        assertEquals("Sign in to your Pervestiga account first.", b.cells.refusals.value[cell])
    }

    @Test fun stoppingItStopsItThere() = runBlocking {
        val b = bench()
        val (note, cell) = b.cell("print('x')")
        val job = b.cells.run(note, cell, away = true)
        until { "GET /api/runs/r1 " in asked }
        b.cells.stop(cell)
        job.join()
        until { b.last(cell) != null }
        assertEquals(1, asked.count { it.startsWith("DELETE /api/runs/r1") })
        assertEquals(RunOutcome.Stopped, b.last(cell)!!.outcome)
    }

    @Test fun itGoesOnWhileTheAppIsClosed() = runBlocking {
        val b = bench()
        val (note, cell) = b.cell("print('x')")
        b.cells.run(note, cell, away = true)
        until { "GET /api/runs/r1 " in asked }
        b.end(); b.scope.cancel()
        delay(300)
        assertFalse(asked.any { it.startsWith("DELETE") })
        going = false
        val again = bench()
        again.cells.resume()
        until { again.last(cell) != null }
        assertEquals("3 epochs\n", again.last(cell)!!.stdout)
        assertEquals(1, asked.count { it.startsWith("POST /api/runs ") })
        until { "r1" !in File(computer.own, "cloud.json").readText() } // crossed off once its results are in the note
    }
}
