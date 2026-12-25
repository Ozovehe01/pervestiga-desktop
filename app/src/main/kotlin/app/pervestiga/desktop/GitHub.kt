package app.pervestiga.desktop

import app.pervestiga.core.putInPlace
import app.pervestiga.core.FriendlyException
import app.pervestiga.core.NOT_SAVED
import app.pervestiga.core.repoName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.MergeResult
import org.eclipse.jgit.api.ResetCommand
import org.eclipse.jgit.api.errors.GitAPIException
import org.eclipse.jgit.api.errors.JGitInternalException
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.EmptyProgressMonitor
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.PersonIdent
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.lib.RepositoryState
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.transport.RefSpec
import org.eclipse.jgit.transport.RemoteRefUpdate
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Notes saved to the user's own GitHub, straight from this computer: nothing of it goes by way of Pervestiga, and no
 * account there is needed. The key is kept sealed on this computer. A note's folder becomes a git repository like any
 * other, so git in the terminal goes on from it, and git doesn't have to be installed for it.
 */
class GitHub(private val file: File, private val computer: Computer, private val api: String = "https://api.github.com", private val home: String = "https://github.com") {
    @Serializable internal data class Kept(val token: String, val login: String, val id: Long? = null)
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var kept: Kept? = runCatching { json.decodeFromString(Kept.serializer(), computer.unsealed(file.readBytes()).decodeToString()) }.getOrNull()
    private val name = MutableStateFlow(kept?.login)
    /** The GitHub account notes are saved to; null: none yet. */
    val login: StateFlow<String?> = name

    private val going = MutableStateFlow<Set<String>>(emptySet())
    /** The notes that are being saved: their folders stay where they are meanwhile. */
    val saving: StateFlow<Set<String>> = going

    // ---------------------------------------------------------------- whose GitHub

    /** False when GitHub doesn't know the key; anything else that is wrong is thrown, and says nothing about the key. */
    suspend fun accepted(token: String): Boolean {
        val a = ask("GET", "/user", token.trim())
        if (a.status == 401) return false
        val user = read(a)
        keep(Kept(token.trim(), user.text("login")!!, (user["id"] as? JsonPrimitive)?.longOrNull))
        return true
    }

    /** git, when it is installed on this computer. */
    private val git get() = computer.path.split(File.pathSeparator).filter { it.isNotBlank() }.flatMap { listOf(File(it, "git.exe"), File(it, "git")) }.firstOrNull { it.isFile && it.canExecute() }
    private val asks = GitHubAsk(computer)
    /** Whether the user can connect here: with git's sign-in, or on GitHub's page with a code. */
    val connects: Boolean get() = git != null || asks.can

    /**
     * Connects, for reading and writing the user's repositories. git's sign-in on this computer is used where there is
     * one; it opens the browser for a new one, as it does on Windows. Otherwise GitHub's own program asks, and [onCode]
     * is given the code to type on GitHub's page. git keeps it too, so the terminal is connected with the app.
     */
    suspend fun connect(onCode: (String) -> Unit) {
        val asked = "protocol=https\nhost=github.com\n"
        if (git != null) {
            val given = credential("fill", asked + "\n")
            val token = given.lineSequence().firstOrNull { it.startsWith("password=") }?.substringAfter('=')?.ifBlank { null }
            if (token != null) {
                if (accepted(token)) { credential("approve", given + "\n"); return signInGh() }
                // As git does itself with a sign-in that no longer works.
                credential("reject", given + "\n")
            }
        }
        if (!asks.can) throw FriendlyException("Install git, then try again.")
        val token = asks.ask(onCode)
        if (!accepted(token)) throw FriendlyException("GitHub didn’t accept the connection. Try again.")
        if (git != null) credential("approve", asked + "username=${login.value}\npassword=$token\n\n")
        signInGh()
    }

    /**
     * Signs GitHub's own program in with the connection, as its own sign-in does: the key among the system's secrets,
     * and only whose it is in gh's settings. So gh works wherever git does, and it is brought when the user hasn't got
     * it. A sign-in of theirs that works stays as it is. Nothing depends on it, so nothing is said when it can't be done.
     */
    suspend fun signInGh() {
        val k = kept ?: return
        if (!asks.can) return
        try {
            val gh = asks.program()
            val hosts = File(computer.ghSettings, "hosts.yml")
            val there = withContext(Dispatchers.IO) { if (hosts.isFile) hosts.readText() else "" }
            if (HOST.containsMatchIn(there)) {
                val theirs = withContext(Dispatchers.IO) {
                    val p = ProcessBuilder(gh.path, "auth", "token", "--hostname", "github.com").redirectError(ProcessBuilder.Redirect.DISCARD)
                        .apply { environment() -= setOf("GH_TOKEN", "GITHUB_TOKEN"); environment()["GH_CONFIG_DIR"] = computer.ghSettings.path }.start()
                    p.outputStream.close()
                    try { runInterruptible { p.waitFor(20, TimeUnit.SECONDS) }; if (p.isAlive) return@withContext null else p.inputStream.readBytes().decodeToString().trim() } finally { p.destroy() }
                } ?: return
                if (theirs == k.token || theirs.isNotEmpty() && ask("GET", "/user", theirs).status != 401) return
            }
            withContext(Dispatchers.IO) {
                if (!computer.remember("gh:github.com:${k.login}", k.login, k.token) || !computer.remember("gh:github.com:", "", k.token)) return@withContext
                val part = File.createTempFile("gh-hosts", ".yml")
                part.writeText(there.replace(HOST, "").trimEnd().let { if (it.isEmpty()) "" else it + "\n" } + "github.com:\n    git_protocol: https\n    users:\n        ${k.login}:\n    user: ${k.login}\n")
                try { computer.hand(part, hosts) } finally { part.delete() }
            }
        } catch (e: CancellationException) { throw e } catch (_: Exception) { }
    }
    /** github.com and what gh keeps of it, in its settings. */
    private val HOST = Regex("(?m)^github\\.com:.*(?:\\R[ \\t]+.*)*(?:\\R|$)")

    private suspend fun credential(what: String, asked: String): String = withContext(Dispatchers.IO) {
        val p = ProcessBuilder(git?.path ?: throw FriendlyException("git isn’t installed on this computer."), "credential", what)
            .redirectError(ProcessBuilder.Redirect.DISCARD).apply { environment() += mapOf("GIT_TERMINAL_PROMPT" to "0", "GCM_GITHUB_AUTHMODES" to "browser", "GIT_ASKPASS" to "", "SSH_ASKPASS" to "", "PATH" to computer.path) }.start()
        try {
            try { p.outputStream.use { it.write(asked.toByteArray()) } } catch (_: IOException) { /* it ended without reading: what it says counts */ }
            runInterruptible { if (!p.waitFor(5, TimeUnit.MINUTES)) throw FriendlyException("Signing in took too long. Try again.") }
            p.inputStream.readBytes().decodeToString()
        } finally { p.descendants().forEach { it.destroy() }; p.destroy() }
    }

    suspend fun disconnect() = keep(null)
    private suspend fun keep(k: Kept?) = withContext(Dispatchers.IO) {
        kept = k
        // Kept or not on the disk, it holds for as long as the app is open.
        runCatching {
            if (k == null) file.delete()
            else {
                val part = File(file.path + ".part").apply { parentFile.mkdirs(); delete(); createNewFile(); setReadable(false, false); setReadable(true, true) }
                part.writeBytes(computer.sealed(json.encodeToString(Kept.serializer(), k).encodeToByteArray()))
                putInPlace(part, file)
            }
        }
        name.value = k?.login
    }

    // ---------------------------------------------------------------- the repository

    private suspend fun ask(method: String, path: String, token: String, body: JsonObject? = null): Answer =
        Net.ask(method, api + path, mapOf("authorization" to "Bearer $token", "accept" to "application/vnd.github+json", "x-github-api-version" to "2022-11-28", "user-agent" to "Pervestiga"), body?.toString())
    private fun JsonObject.text(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.yes(k: String) = (this[k] as? JsonPrimitive)?.booleanOrNull == true

    private suspend fun read(a: Answer): JsonObject {
        val o = runCatching { json.parseToJsonElement(a.text).jsonObject }.getOrNull()
        if (a.ok && o != null) return o
        if (a.status == 401) { disconnect(); throw FriendlyException("GitHub no longer accepts this sign-in. Connect again.") }
        val why = (runCatching { o?.get("errors")?.jsonArray?.firstNotNullOfOrNull { (it as? JsonObject)?.text("message") } }.getOrNull() ?: o?.text("message"))?.trimEnd('.')
        throw FriendlyException(if (a.status >= 500 || why == null) "GitHub isn’t answering right now. Try again in a moment." else "GitHub said no: $why.")
    }

    /** Has the repository ready to be saved to; it is made when it isn't there. */
    private suspend fun ready(repo: String, private: Boolean, k: Kept): String {
        val a = ask("GET", "/repos/$repo", k.token)
        if (a.status != 404) {
            val o = read(a)
            if (o.yes("archived")) throw FriendlyException("$repo is archived: nothing can be saved to it.")
            if ((o["permissions"] as? JsonObject)?.yes("push") == false) throw FriendlyException("You can’t save to $repo. Choose a repository of yours.")
            return o.text("full_name") ?: repo
        }
        val (owner, called) = repo.split('/')
        val made = ask("POST", if (owner.equals(k.login, ignoreCase = true)) "/user/repos" else "/orgs/$owner/repos", k.token, buildJsonObject { put("name", called); put("private", private) })
        if (made.status == 404 || made.status == 403) throw FriendlyException("$repo isn’t there, and this sign-in can’t make it. Make it on GitHub first, or connect with a token that has “repo” ticked.")
        return read(made).text("full_name") ?: repo
    }

    /** The repository this folder goes to already: its "origin", when that is on GitHub. */
    suspend fun repoOf(folder: File): String? = withContext(Dispatchers.IO) {
        if (!File(folder, ".git").exists()) null
        else runCatching { Git.open(folder).use { g -> g.repository.config.getString("remote", "origin", "url")?.removePrefix("$home/")?.let(::repoName) } }.getOrNull()
    }

    /** [link]: where it is now. [left]: files that GitHub doesn't take, by their path in the folder. */
    class Saved(val repo: String, val link: String, val left: List<String>)

    /**
     * Saves [folder] to [repo] as it is now. New work goes on top of what is there: nothing on GitHub is written over,
     * and what is only there is brought in. When the same lines changed on both, nothing is sent.
     */
    suspend fun save(noteId: String, folder: File, repo: String, private: Boolean, message: String): Saved {
        val k = kept ?: throw FriendlyException("Connect GitHub first.")
        if (noteId in going.value) throw FriendlyException("This note is being saved already.")
        going.update { it + noteId }
        try {
            val name = ready(repo, private, k)
            val here = currentCoroutineContext()
            return withContext(Dispatchers.IO) {
                try { Saved(name, "$home/$name", put(folder, name, message, k) { !here.isActive }) }
                catch (e: CancellationException) { throw e }
                catch (e: FriendlyException) { throw e }
                catch (e: Exception) { if (!here.isActive) throw CancellationException("stopped"); throw FriendlyException(why(e, folder)) }
            }
        } finally { going.update { it - noteId } }
    }

    private fun why(e: Exception, folder: File): String {
        System.err.println("github: $e")
        val all = generateSequence<Throwable>(e) { it.cause }.toList()
        val said = all.joinToString(" ") { it.message.orEmpty() }
        return when {
            "not authorized" in said || "not permitted" in said || "authentication" in said.lowercase() -> "GitHub didn’t let this sign-in save there. Connect again, with a token that has “repo” ticked."
            all.any { it is org.eclipse.jgit.errors.LockFailedException } || "index.lock" in said || "Cannot lock" in said -> "Another program is using git in this folder. Try again when it is done."
            e is org.eclipse.jgit.api.errors.TransportException -> "GitHub couldn’t be reached. Check your connection and try again."
            e is GitAPIException || e is JGitInternalException || e is IOException -> "The note couldn’t be saved: ${(all.last().message ?: "git failed").replace(folder.path + File.separator, "").trimEnd('.')}."
            else -> throw e
        }
    }

    internal fun put(folder: File, repo: String, message: String, k: Kept, stopped: () -> Boolean): List<String> {
        val url = "$home/$repo.git"
        val key = UsernamePasswordCredentialsProvider("x-access-token", k.token)
        val me = PersonIdent(k.login, "${k.id?.let { "$it+" }.orEmpty()}${k.login}@users.noreply.github.com")
        val watch = object : EmptyProgressMonitor() { override fun isCancelled() = stopped() }
        // The folder's own repository, not one it happens to be inside.
        (if (File(folder, ".git").exists()) Git.open(folder) else Git.init().setDirectory(folder).setInitialBranch("main").call()).use { git ->
            val r = git.repository
            if (r.repositoryState !in setOf(RepositoryState.SAFE, RepositoryState.BARE)) throw FriendlyException("git is in the middle of something in this folder. Finish it in the terminal, then save again.")
            var here = r.fullBranch?.takeIf { it.startsWith(Constants.R_HEADS) }?.removePrefix(Constants.R_HEADS) ?: throw FriendlyException("This folder isn’t on a branch. Switch to one in the terminal, then save again.")
            val left = leaveOut(folder, r)
            val origin = r.config.getString("remote", "origin", "url")
            if (origin == null) r.config.apply { setString("remote", "origin", "url", url); setString("remote", "origin", "fetch", "+refs/heads/*:refs/remotes/origin/*"); save() }
            // git on Windows is often set to give files Windows' line endings as it writes them. What comes in here is as it is
            // on GitHub, to the byte; what goes there is as that setting has it. Only for this save: the setting stays.
            if (r.config.getString("core", null, "autocrlf").equals("true", ignoreCase = true)) r.config.setString("core", null, "autocrlf", "input")
            // Another origin is the user's own, and stays.
            val ours = origin == null || repoName(origin.removePrefix("$home/")).equals(repo, ignoreCase = true)

            val there = git.lsRemote().setRemote(url).setCredentialsProvider(key).setTimeout(60).callAsMap()
            val branch = there["HEAD"]?.let { h -> if (h.isSymbolic) h.target.name else there.values.firstOrNull { it.name.startsWith(Constants.R_HEADS) && it.objectId == h.objectId }?.name }?.removePrefix(Constants.R_HEADS)
            var theirs: ObjectId? = null
            if (branch != null) {
                theirs = git.fetch().setRemote(url).setCredentialsProvider(key).setTimeout(60).setProgressMonitor(watch)
                    .setRefSpecs(RefSpec("+refs/heads/$branch:" + if (ours) "refs/remotes/origin/$branch" else "refs/pervestiga/$branch")).call().getAdvertisedRef("refs/heads/$branch")?.objectId
                if (r.resolve(Constants.HEAD) == null && theirs != null) {
                    // What is there comes first, and the folder's own files on top of it.
                    r.updateRef(Constants.HEAD).link(Constants.R_HEADS + branch)
                    r.updateRef(Constants.R_HEADS + branch).apply { setNewObjectId(theirs) }.forceUpdate()
                    git.reset().setMode(ResetCommand.ResetType.MIXED).call()
                    val missing = git.status().call().missing
                    if (missing.isNotEmpty()) git.checkout().apply { missing.forEach { addPath(it) } }.call()
                    here = branch
                }
            }

            git.add().addFilepattern(".").call()
            git.add().addFilepattern(".").setUpdate(true).call()
            if (stopped()) throw CancellationException("stopped")
            val now = git.status().call()
            if (r.resolve(Constants.HEAD) == null || now.added.isNotEmpty() || now.changed.isNotEmpty() || now.removed.isNotEmpty())
                git.commit().setMessage(message).setAuthor(me).setCommitter(me).setSign(false).call()

            if (theirs != null && here == branch && !holds(r, theirs)) {
                val m = git.merge().include(theirs).setCommit(false).call()
                when (m.mergeStatus) {
                    MergeResult.MergeStatus.MERGED_NOT_COMMITTED -> git.commit().setMessage("Merge what changed on GitHub").setAuthor(me).setCommitter(me).setSign(false).call()
                    MergeResult.MergeStatus.FAST_FORWARD, MergeResult.MergeStatus.ALREADY_UP_TO_DATE, MergeResult.MergeStatus.MERGED -> Unit
                    else -> {
                        // Everything of the user's is in the commit: the folder is as it was before.
                        if (m.mergeStatus != MergeResult.MergeStatus.FAILED) git.reset().setMode(ResetCommand.ResetType.HARD).call()
                        throw FriendlyException("The same lines were changed on GitHub and here, so nothing was sent. Bring them together with git in the terminal, then save again.")
                    }
                }
            }

            val sent = git.push().setRemote(url).setCredentialsProvider(key).setTimeout(60).setProgressMonitor(watch).setRefSpecs(RefSpec("refs/heads/$here:refs/heads/$here")).call().flatMap { p -> p.remoteUpdates.map { it to p.messages.orEmpty() } }
            for ((u, words) in sent) when (u.status) {
                RemoteRefUpdate.Status.OK, RemoteRefUpdate.Status.UP_TO_DATE -> Unit
                RemoteRefUpdate.Status.REJECTED_NONFASTFORWARD, RemoteRefUpdate.Status.REJECTED_REMOTE_CHANGED -> throw FriendlyException("There is newer work on “$here” on GitHub. Bring it in with git in the terminal, then save again.")
                else -> throw FriendlyException("GitHub didn’t take it: ${(u.message ?: words.lines().firstOrNull { it.isNotBlank() } ?: u.status.name).trim().trimEnd('.')}.")
            }
            if (ours) {
                // As git itself leaves it: the branch knows where it goes.
                r.updateRef("refs/remotes/origin/$here").apply { setNewObjectId(r.resolve(Constants.HEAD)) }.forceUpdate()
                Git.open(folder).use { g -> g.repository.config.apply { if (getString("branch", here, "remote") == null) { setString("branch", here, "remote", "origin"); setString("branch", here, "merge", Constants.R_HEADS + here); save() } } }
            }
            return left
        }
    }

    /** Whether what is here has all of [theirs] in it. */
    private fun holds(r: Repository, theirs: ObjectId): Boolean = RevWalk(r).use { w -> w.isMergedInto(w.parseCommit(theirs), w.parseCommit(r.resolve(Constants.HEAD))) }

    /**
     * What isn't saved: what tools make again, files with passwords and keys, and files over GitHub's 100 MB, which it
     * refuses with everything else in the save. It is said in the repository's own list, beside what the user put there.
     */
    private fun leaveOut(folder: File, r: Repository): List<String> {
        val large = ArrayList<String>()
        val own = ArrayList<String>()
        val made = NOT_SAVED.filter { it.endsWith("/") }.mapTo(HashSet()) { it.trimEnd('/') } + ".git"
        fun walk(dir: File, at: String) {
            for (f in dir.listFiles().orEmpty().sorted()) {
                val path = if (at.isEmpty()) f.name else "$at/${f.name}"
                if (java.nio.file.Files.isSymbolicLink(f.toPath())) continue
                if (f.isDirectory) {
                    // A sub-note that is a repository of its own is saved there; git would only leave a mark for it here.
                    if (File(f, ".git").exists() && File(f, app.pervestiga.core.NOTE_FILE).isFile) own += "$path/"
                    else if (f.name !in made) walk(f, path)
                } else if (f.length() > 99_999L * 1024) large += path
            }
        }
        walk(folder, "")
        val list = File(r.commonDirectory, "info/exclude")
        val theirs = if (list.isFile) list.readLines().let { l -> if (FROM in l && TO in l) l.take(l.indexOf(FROM)) + l.drop(l.indexOf(TO) + 1) else l } else emptyList()
        list.parentFile.mkdirs()
        list.writeText((theirs + FROM + NOT_SAVED + (large + own).map { "/" + it.replace(Regex("[\\\\*?\\[\\]#! ]")) { m -> "\\" + m.value } } + TO).joinToString("\n", postfix = "\n"))
        return large
    }
    private companion object { const val FROM = "# Left out by Pervestiga"; const val TO = "# Pervestiga's end here" }
}
