package app.pervestiga.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest

class UpdatesTest {
    @get:Rule val folder = TemporaryFolder()
    private val setup = ByteArray(300_000) { (it % 251).toByte() }
    private val files = mutableMapOf<String, ByteArray>()
    private val asked = mutableListOf<String>()
    private lateinit var server: HttpServer
    private var paid = false
    private lateinit var computer: Computer

    @Before fun release() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { x ->
                val name = x.requestURI.path.trim('/')
                asked += name
                val b = files[name]
                x.sendResponseHeaders(if (b == null) 404 else 200, b?.size?.toLong() ?: -1)
                b?.let { x.responseBody.write(it) }
                x.close()
            }
            start()
        }
        put("0.1.9")
        computer = object : Computer {
            override val own = folder.root
            override val release = Release("http://127.0.0.1:${server.address.port}", "Setup.exe")
            override fun shell(environment: File?, work: File) = error("")
            override fun reveal(file: File) {}
            override fun metered() = paid
        }
    }
    @After fun stop() { server.stop(0) }

    private fun put(version: String, sum: String = MessageDigest.getInstance("SHA-256").digest(setup).joinToString("") { "%02x".format(it) }) {
        files["version.txt"] = "$version\n".toByteArray(); files["Setup.exe"] = setup; files["Setup.exe.sha256"] = "$sum  Setup.exe\n".toByteArray()
    }
    private fun updates() = Updates(computer, "0.1.5")
    private val here get() = File(folder.root, "updates").list().orEmpty().toList()

    @Test fun aNewVersionIsHereOnceItHasAllCome() = runBlocking {
        val u = updates()
        u.look(auto = true)
        val r = u.now.value as Updates.Ready
        assertEquals("0.1.9", r.version)
        assertArrayEquals(setup, r.installer.readBytes())
        assertEquals(listOf("Pervestiga-0.1.9.exe"), here)
        // The app is closed and opened: it isn't downloaded again.
        asked.clear()
        updates().also { it.look(auto = true); assertTrue(it.now.value is Updates.Ready) }
        assertFalse("Setup.exe" in asked)
    }

    @Test fun oneThatIsntAsReleasedIsNeverKept() = runBlocking {
        put("0.1.9", sum = "0".repeat(64))
        val u = updates()
        u.look(auto = true)
        assertEquals(Updates.Out("0.1.9"), u.now.value)
        assertEquals(emptyList<String>(), here)
        assertTrue(runCatching { u.bring("0.1.9") }.exceptionOrNull() is IOException)
        assertEquals(Updates.Out("0.1.9"), u.now.value)
    }

    @Test fun nothingIsDownloadedWhereItCostsOrWasTurnedOff() = runBlocking {
        paid = true
        val u = updates()
        u.look(auto = true)
        assertEquals(Updates.Out("0.1.9"), u.now.value)
        paid = false
        u.look(auto = false)
        assertEquals(Updates.Out("0.1.9"), u.now.value)
        assertFalse("Setup.exe" in asked)
        u.bring("0.1.9") // the user said so
        assertTrue(u.now.value is Updates.Ready)
    }

    @Test fun oneThatWasntInstalledIsntTriedAgainOnItsOwn() = runBlocking {
        File(folder.root, "updates").mkdirs()
        File(folder.root, "updates/failed.txt").writeText("0.1.9 1603\n")
        val u = updates()
        u.look(auto = true)
        assertEquals(Updates.Failed("0.1.9"), u.now.value)
        put("0.1.10")
        u.look(auto = true)
        assertEquals("0.1.10", (u.now.value as Updates.Ready).version)
    }

    @Test fun whatWasInstalledIsClearedAway() = runBlocking {
        File(folder.root, "updates").mkdirs()
        File(folder.root, "updates/Pervestiga-0.1.5.exe").writeText("old"); File(folder.root, "updates/failed.txt").writeText("0.1.4 1603")
        put("0.1.5")
        val u = updates()
        u.look(auto = true)
        assertNull(u.now.value)
        assertEquals(emptyList<String>(), here)
    }
}
