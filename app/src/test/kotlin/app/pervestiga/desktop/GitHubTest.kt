package app.pervestiga.desktop

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.treewalk.TreeWalk
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/** Notes saved to a GitHub that is a folder here, with what its API answers. */
class GitHubTest {
    @get:Rule val tmp = TemporaryFolder()
    private val home get() = File(tmp.root, "github")
    private val asked = CopyOnWriteArrayList<String>()
    private fun bare(repo: String) = File(home, "$repo.git")
    private fun make(repo: String) { bare(repo).mkdirs(); Git.init().setBare(true).setInitialBranch("main").setDirectory(bare(repo)).call().close() }

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { x ->
            val body = x.requestBody.readBytes().decodeToString()
            val path = x.requestURI.path
            asked += "${x.requestMethod} $path $body".trim()
            fun said(repo: String, more: String = "") = """{"full_name":"$repo","private":true$more}"""
            val (status, out) = when {
                x.requestHeaders.getFirst("authorization") != "Bearer good" -> 401 to """{"message":"Bad credentials"}"""
                path == "/user" -> 200 to """{"login":"ada","id":7}"""
                path == "/user/repos" -> Regex("\"name\":\"([^\"]+)").find(body)!!.groupValues[1].let { if (it == "taken") 422 to """{"message":"Repository creation failed.","errors":[{"message":"name already exists on this account"}]}""" else { make("ada/$it"); 201 to said("ada/$it") } }
                path == "/repos/grace/hers" -> 200 to said("grace/hers", ""","permissions":{"push":false}""")
                path.startsWith("/repos/") && bare(path.removePrefix("/repos/")).exists() -> 200 to said(path.removePrefix("/repos/"), ""","permissions":{"push":true}""")
                else -> 404 to """{"message":"Not Found"}"""
            }
            x.sendResponseHeaders(status, out.toByteArray().size.toLong())
            x.responseBody.use { it.write(out.toByteArray()) }
        }
        start()
    }
    @After fun end() = server.stop(0)

    private val computer = object : Computer {
        override val own get() = File(tmp.root, "own")
        override fun shell(environment: File?, work: File) = ShellStart(emptyList())
        override fun reveal(file: File) {}
    }
    private fun gitHub() = GitHub(File(tmp.root, "own/github"), computer, "http://127.0.0.1:${server.address.port}", home.toURI().toString().trimEnd('/'))
    private val folder by lazy { File(tmp.root, "My notes/Loss é").apply { File(this, "cells").mkdirs(); write("note.md", "one\ntwo\nthree\nfour\nfive\n"); write("cells/1.py", "print(1)\n") } }
    private fun File.write(name: String, text: String) = File(this, name).apply { parentFile.mkdirs(); writeText(text) }
    private fun GitHub.saves(repo: String = "ada/loss", private: Boolean = true) = runBlocking { save("n", folder, repo, private, "Saved from Pervestiga") }
    private fun failing(what: () -> Unit): String = runCatching(what).exceptionOrNull()!!.message!!

    /** What is on GitHub, by path. */
    private fun there(repo: String = "ada/loss", branch: String = "main"): Map<String, String> = Git.open(bare(repo)).use { g ->
        val r = g.repository
        TreeWalk(r).use { w ->
            w.addTree(r.parseCommit(r.resolve("refs/heads/$branch")).tree); w.isRecursive = true
            buildMap { while (w.next()) put(w.pathString, r.open(w.getObjectId(0)).bytes.decodeToString()) }
        }
    }
    private fun commits(repo: String = "ada/loss") = Git.open(bare(repo)).use { g -> g.log().add(g.repository.resolve("main")).call().toList() }
    /** Someone else's work, sent there from another place. */
    private fun elsewhere(repo: String = "ada/loss", change: (File) -> Unit) {
        val at = tmp.newFolder()
        Git.cloneRepository().setURI(bare(repo).toURI().toString()).setDirectory(at).call().use { g ->
            change(at)
            g.add().addFilepattern(".").call()
            g.commit().setMessage("Elsewhere").setAuthor(PersonIdent("b", "b@example.com")).setCommitter(PersonIdent("b", "b@example.com")).setSign(false).call()
            g.push().setRemote("origin").add("HEAD:refs/heads/main").call()
        }
    }

    @Test fun aNoteIsSavedAndSavedAgain() {
        val g = gitHub()
        assertEquals("Connect GitHub first.", failing { g.saves() })
        assertFalse(runBlocking { g.accepted("bad") })
        assertNull(g.login.value)
        assertTrue(runBlocking { g.accepted(" good ") })
        assertEquals("ada", g.login.value)
        // What tools make, keys and what is too large stay here.
        folder.write(".env", "KEY=secret"); folder.write("data/my.key", "secret"); folder.write(".venv/lib/x.py", "x"); folder.write("results/1/plot.svg", "<svg/>")
        RandomAccessFile(folder.write("data/big [1].bin", ""), "rw").use { it.setLength(100_000L * 1024) }
        val s = g.saves()
        assertEquals("ada/loss", s.repo); assertTrue(s.link.endsWith("/ada/loss"))
        assertEquals(listOf("data/big [1].bin"), s.left)
        assertTrue(asked.any { it == """POST /user/repos {"name":"loss","private":true}""" })
        assertEquals(setOf("note.md", "cells/1.py", "results/1/plot.svg"), there().keys)
        val first = commits().single()
        assertEquals("7+ada@users.noreply.github.com", first.authorIdent.emailAddress); assertEquals(first.authorIdent.emailAddress, first.committerIdent.emailAddress)
        assertFalse(g.saving.value.contains("n"))
        // Nothing new: nothing is made of it.
        g.saves()
        assertEquals(1, commits().size)
        // A change, a new file and one that is gone; the app opened again.
        folder.write("note.md", "one\n"); folder.write("cells/2.py", "2"); File(folder, "cells/1.py").delete()
        val again = gitHub()
        assertEquals("ada", again.login.value)
        assertEquals("ada/loss", runBlocking { again.repoOf(folder) })
        again.saves()
        assertEquals(mapOf("note.md" to "one\n", "cells/2.py" to "2", "results/1/plot.svg" to "<svg/>"), there())
        assertEquals(2, commits().size)
        assertEquals(1, File(folder, ".git/info/exclude").readLines().count { it == ".venv/" })
        // The key is in nothing that git keeps.
        assertFalse(File(folder, ".git/config").readText().contains("good"))
        // Nothing holds on to the folder: the note can be renamed (Windows refuses it otherwise).
        java.nio.file.Files.move(folder.toPath(), File(tmp.root, "My notes/Another name").toPath())
        runBlocking { again.disconnect() }
        assertNull(again.login.value); assertNull(gitHub().login.value)
    }

    @Test fun whatIsThereIsNeverWrittenOver() = together()

    /** With git as it is set on most Windows computers, files come in as they are on GitHub all the same. */
    @Test fun lineEndingsStayAsTheyAre() {
        Git.init().setDirectory(folder).setInitialBranch("main").call().use { it.repository.config.apply { setString("core", null, "autocrlf", "true"); save() } }
        together()
        // A file git itself wrote with Windows' endings isn't a change; and the setting is still the user's.
        folder.write("README.md", "# Loss\r\n"); File(folder, "data/my.key").delete(); folder.write("note.md", "theirs\ntwo\nthree\nfour\nFIVE\n")
        gitHub().saves()
        assertEquals("# Loss\n", there()["README.md"])
        Git.open(folder).use { assertEquals("true", it.repository.config.getString("core", null, "autocrlf")); assertEquals("origin", it.repository.config.getString("branch", "main", "remote")) }
    }

    private fun together() {
        val g = gitHub(); assertTrue(runBlocking { g.accepted("good") })
        // A repository with work in it, and a folder that was never saved.
        make("ada/loss")
        elsewhere { it.write("README.md", "# Loss\n") }
        g.saves()
        assertEquals(setOf("README.md", "note.md", "cells/1.py"), there().keys)
        assertEquals("# Loss\n", File(folder, "README.md").readText())
        assertEquals(2, commits().size)
        // Changed on both, in different places: all of it is on both.
        elsewhere { it.write("note.md", "ONE\ntwo\nthree\nfour\nfive\n"); it.write("new.txt", "new") }
        folder.write("note.md", "one\ntwo\nthree\nfour\nFIVE\n")
        g.saves()
        assertEquals("ONE\ntwo\nthree\nfour\nFIVE\n", there()["note.md"])
        assertEquals(there()["note.md"], File(folder, "note.md").readText())
        assertEquals("new", File(folder, "new.txt").readText())
        assertTrue(commits().filter { it.fullMessage != "Elsewhere" }.all { it.committerIdent.emailAddress == "7+ada@users.noreply.github.com" })
        // The same line on both: nothing is sent, and the folder is as it was.
        elsewhere { it.write("note.md", "theirs\ntwo\nthree\nfour\nFIVE\n") }
        folder.write("note.md", "mine\ntwo\nthree\nfour\nFIVE\n")
        folder.write("data/my.key", "secret")
        repeat(2) { assertTrue(failing { g.saves() }.startsWith("The same lines were changed on GitHub and here, so nothing was sent.")) }
        assertEquals("theirs\ntwo\nthree\nfour\nFIVE\n", there()["note.md"])
        assertEquals("mine\ntwo\nthree\nfour\nFIVE\n", File(folder, "note.md").readText())
        assertEquals("secret", File(folder, "data/my.key").readText())
    }

    @Test fun theUsersOwnRepositoryStaysTheirs() {
        val g = gitHub(); assertTrue(runBlocking { g.accepted("good") })
        Git.init().setDirectory(folder).setInitialBranch("work").call().use { r ->
            r.repository.config.apply { setString("remote", "origin", "url", "https://example.com/me/other.git"); setBoolean("commit", null, "gpgsign", true); save() }
            File(folder, ".git/info").mkdirs(); File(folder, ".git/info/exclude").writeText("*.tmp\n")
        }
        folder.write("a.tmp", "x")
        assertNull(runBlocking { g.repoOf(folder) })
        g.saves()
        assertEquals(setOf("note.md", "cells/1.py"), there(branch = "work").keys)
        Git.open(folder).use { assertEquals("https://example.com/me/other.git", it.repository.config.getString("remote", "origin", "url")) }
    }

    /** A git that has a sign-in, and writes down what it is asked. */
    @Test fun theSignInOfGitIsUsedAndOnlyABadOneIsForgotten() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        val asks = File(tmp.root, "asks")
        fun with(password: String?, api: String = "http://127.0.0.1:${server.address.port}"): GitHub {
            asks.delete()
            val bin = tmp.newFolder()
            File(bin, "gh").apply { writeText("#!/bin/sh\n[ \"$2\" = token ] && { cat \"\$GH_CONFIG_DIR/key\"; exit; }\necho '! First copy your one-time code: AB12-CD34' >&2\nsleep 1\necho good > \"\$GH_CONFIG_DIR/key\"\n"); setExecutable(true) }
            if (password != null) File(bin, "git").apply { writeText("#!/bin/sh\necho \"$2\" >> '$asks'\n/bin/cat > /dev/null\n[ \"$2\" = fill ] && printf 'protocol=https\\nhost=github.com\\nusername=ada\\npassword=$password\\n'\nexit 0\n"); setExecutable(true) }
            return GitHub(File(bin, "key"), object : Computer by computer { override val path get() = bin.path }, api, "x")
        }
        with("good").let { assertTrue(it.connects); runBlocking { it.connect {} }; assertEquals("ada", it.login.value); assertEquals(listOf("fill", "approve"), asks.readLines()) }
        // The one git had has ended: it is forgotten, and GitHub's own program asks for a new one, which git keeps.
        with("old").let { var code = ""; runBlocking { it.connect { c -> code = c } }; assertEquals("AB12-CD34", code); assertEquals("ada", it.login.value); assertEquals(listOf("fill", "reject", "approve"), asks.readLines()) }
        // Without git too.
        with(null).let { var code = ""; runBlocking { it.connect { c -> code = c } }; assertEquals("AB12-CD34", code); assertEquals("ada", it.login.value); assertFalse(asks.exists()) }
        // GitHub can't be asked: that says nothing about the sign-in, which stays.
        with("good", "http://127.0.0.1:1").let { assertTrue(runCatching { runBlocking { it.connect {} } }.isFailure); assertNull(it.login.value); assertEquals(listOf("fill"), asks.readLines()) }
    }

    /** gh is signed in with the app, and a sign-in of the user's that works is left alone. */
    @Test fun ghIsSignedInUnlessItIsAlready() {
        org.junit.Assume.assumeTrue(File("/bin/sh").canExecute())
        val bin = tmp.newFolder(); val settings = File(tmp.root, "ghs"); val hosts = File(settings, "hosts.yml")
        val said = HashMap<String, String>()
        val mine = object : Computer by computer {
            override val path get() = bin.path
            override val ghSettings get() = settings
            override fun remember(name: String, user: String, secret: String): Boolean { said[name] = secret; return true }
        }
        fun has(token: String) = File(bin, "gh").apply { writeText("#!/bin/sh\n[ \"\$2\" = token ] && echo '$token'\n"); setExecutable(true) }
        val g = GitHub(File(tmp.root, "gh-own/github"), mine, "http://127.0.0.1:${server.address.port}", "x")
        fun signs() { said.clear(); runBlocking { g.signInGh() } }
        has("none"); signs(); assertTrue(said.isEmpty() && !hosts.exists()) // not connected
        assertTrue(runBlocking { g.accepted("good") })
        signs()
        assertEquals(mapOf("gh:github.com:ada" to "good", "gh:github.com:" to "good"), said)
        val ours = "github.com:\n    git_protocol: https\n    users:\n        ada:\n    user: ada\n"
        assertEquals(ours, hosts.readText())
        has("good"); signs(); assertTrue(said.isEmpty())
        // Another host's stays; github.com's that no longer works is replaced.
        hosts.writeText("ghe.example.com:\n    user: a\n" + ours.replace("ada", "old") + "z.example.com:\n    user: b\n")
        has("old"); signs()
        assertEquals("ghe.example.com:\n    user: a\nz.example.com:\n    user: b\n$ours", hosts.readText())
        assertEquals("good", said["gh:github.com:"])
    }

    @Test fun whyNotIsSaid() {
        val g = gitHub(); assertTrue(runBlocking { g.accepted("good") })
        assertEquals("You can’t save to grace/hers. Choose a repository of yours.", failing { g.saves("grace/hers") })
        assertTrue(failing { g.saves("grace/none") }.startsWith("grace/none isn’t there, and this sign-in can’t make it."))
        assertEquals("GitHub said no: name already exists on this account.", failing { g.saves("ada/taken") })
        assertFalse(File(folder, ".git").exists())
        server.stop(0)
        assertTrue(runCatching { g.saves() }.isFailure)
        assertTrue(g.saving.value.isEmpty())
    }
}
