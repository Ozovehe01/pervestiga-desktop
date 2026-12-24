package app.pervestiga.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList

/** Signing in, against a server of the test's own that answers as the accounts' does. */
class AccountTest {
    @get:Rule val tmp = TemporaryFolder()
    private val asked = CopyOnWriteArrayList<Pair<String, String>>()
    private var seconds = 3600
    private var renews = true
    private var name = "\"ada\""
    private var made = 0
    private fun session() = """{"access_token":"t${++made}","expires_in":$seconds,"refresh_token":"r$made","user":{"id":"u1","email":"ada@example.com"}}"""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val path = x.requestURI.toString()
            val body = x.requestBody.readBytes().decodeToString()
            asked += path to body
            val (status, text) = when {
                "grant_type=password" in path -> when { "right" in body -> 200 to session(); "new" in body -> 400 to """{"code":400,"error_code":"email_not_confirmed","msg":"Email not confirmed"}"""; else -> 400 to """{"code":400,"error_code":"invalid_credentials","msg":"Invalid login credentials"}""" }
                "grant_type=refresh_token" in path -> if (renews) 200 to session() else 400 to """{"code":400,"error_code":"refresh_token_not_found","msg":"Invalid Refresh Token"}"""
                "grant_type=pkce" in path -> 200 to session()
                "login_email" in path -> 200 to if ("right" in body) "\"ada@example.com\"" else "null"
                "username_available" in path -> 200 to if ("taken" in body) "false" else "true"
                "signup" in path -> 200 to """{"id":"u2","email":"new@example.com"}"""
                "profiles" in path -> 200 to """[{"username":$name}]"""
                else -> 200 to "{}"
            }
            x.sendResponseHeaders(status, text.length.toLong())
            x.responseBody.use { it.write(text.toByteArray()) }
        }
        start()
    }
    @After fun end() = server.stop(0)

    private val computer = object : Computer {
        override val own get() = tmp.root
        override fun shell(environment: File?, work: File) = ShellStart(emptyList())
        override fun reveal(file: File) {}
        override fun sealed(bytes: ByteArray) = bytes.reversedArray()
        override fun unsealed(bytes: ByteArray) = bytes.reversedArray()
    }
    private val file by lazy { File(tmp.root, "own/account") }
    private fun account(open: (String) -> Unit = {}) = Account(file, computer, Site("http://web", "http://127.0.0.1:${server.address.port}", "key"), open)

    @Test fun emailOrUsername() = runBlocking {
        for (who in listOf("ada@example.com", "@Ada")) {
            val a = account()
            assertEquals(Account.Outcome.Wrong, a.signIn(who, "wrong pass"))
            assertEquals(Account.Outcome.In, a.signIn(who, "right pass"))
            assertEquals(Account.Who("u1", "ada@example.com", "ada"), a.who.value)
            a.signOut()
        }
        assertEquals(Account.Outcome.Confirm("new@example.com", false), account().signIn("new@example.com", "the new one"))
    }

    @Test fun itIsKeptSealedAndForgotten() = runBlocking {
        account().signIn("ada@example.com", "right pass")
        assertFalse("ada@example.com" in file.readText())
        val again = account()
        assertEquals("ada", again.who.value?.name)
        assertEquals("t1", again.token())
        again.signOut()
        assertFalse(file.exists())
        assertNull(account().who.value)
        try { again.token(); fail() } catch (_: NotSignedIn) {}
    }

    @Test fun itIsRenewedOnceAndEndsWhenItCant() = runBlocking {
        seconds = 30
        val a = account().also { it.signIn("ada@example.com", "right pass") }
        seconds = 3600
        assertEquals("t2", a.token())
        assertEquals("t2", a.token())
        assertEquals("ada", a.who.value?.name)
        renews = false
        try { a.token(fresh = true); fail() } catch (e: Exception) { assertEquals("Your sign-in has ended. Sign in again.", said(e)) }
        assertNull(a.who.value)
    }

    @Test fun aNewAccount() = runBlocking {
        val a = account()
        try { a.signUp("new@example.com", "right pass", "taken"); fail() } catch (e: Exception) { assertEquals("That username is taken.", said(e)) }
        assertEquals(Account.Outcome.Confirm("new@example.com", true), a.signUp("new@example.com", "right pass", "newt"))
        assertNull(a.who.value)
    }

    @Test fun withGoogleOnlyTheOneItStarted() = runBlocking {
        name = "null"
        fun knock(at: String) = (URI(at).toURL().openConnection() as HttpURLConnection).run { inputStream.use { it.readBytes().decodeToString() } }
        val pages = CopyOnWriteArrayList<String>()
        val a = account { page ->
            val back = URLDecoder.decode(page.substringAfter("redirect_to=").substringBefore("&"), "UTF-8")
            assertTrue("code_challenge_method=s256" in page)
            Thread { pages += knock(back.substringBefore("mark=") + "mark=other&code=stolen"); pages += knock("$back&code=good") }.start()
        }
        a.google()
        assertEquals("u1", a.who.value?.id)
        assertNull(a.who.value?.name)
        assertTrue("isn’t the one" in pages[0])
        assertFalse(asked.any { "stolen" in it.second })
        assertTrue(asked.single { "pkce" in it.first }.second.contains("good"))
        a.chooseName("ada")
        assertEquals("ada", account().who.value?.name)
    }
}
