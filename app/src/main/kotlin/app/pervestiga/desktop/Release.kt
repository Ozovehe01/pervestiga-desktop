package app.pervestiga.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Where a system's newest installer is, always under the same address, with its version and its checksum beside it. */
class Release(address: String, private val name: String) {
    private val at = System.getProperty("pervestiga.release") ?: address // the tests have releases of their own
    val installer = "$at/$name"

    /** The version that is out, where it is newer than [than], this one. Null too when there is no telling: no connection, or an app that wasn't installed. */
    suspend fun newer(than: String? = VERSION): String? = withContext(Dispatchers.IO) {
        val mine = than ?: return@withContext null
        runCatching { words("version.txt") }.getOrNull()?.takeIf { isNewer(it, mine) }
    }

    /** Brings the installer to [to]. It is there only once all of it has come, as it was released. [part]: how much has, of 1. */
    suspend fun bring(to: File, part: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
        val sum = words("$name.sha256").substringBefore(' ').lowercase()
        if (sum.length != 64) throw IOException("The installer has no checksum.")
        to.parentFile.mkdirs()
        val coming = File(to.path + ".part")
        try {
            val made = MessageDigest.getInstance("SHA-256")
            open(name) { c ->
                val whole = c.contentLengthLong
                var got = 0L
                c.inputStream.use { from ->
                    coming.outputStream().use { out ->
                        val some = ByteArray(1 shl 16)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val n = from.read(some)
                            if (n < 0) break
                            out.write(some, 0, n); made.update(some, 0, n); got += n
                            if (whole > 0) part(got.toFloat() / whole)
                        }
                    }
                }
            }
            if (made.digest().joinToString("") { "%02x".format(it) } != sum) throw IOException("The installer isn't the one that was released.")
            Files.move(coming.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } finally { coming.delete() }
        Unit
    }

    private suspend fun words(file: String): String = open(file) { c -> c.inputStream.use { it.readNBytes(200) }.decodeToString().trim() }
    private suspend fun <T> open(file: String, read: suspend (HttpURLConnection) -> T): T {
        val c = URI("$at/$file").toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 20_000
        try { return read(c) } finally { c.disconnect() }
    }

    companion object {
        /** This app's version, as its installer was made with. */
        val VERSION: String? = System.getProperty("jpackage.app-version")

        fun isNewer(a: String, than: String): Boolean {
            fun parts(v: String) = v.split('.').map { it.toIntOrNull() }.let { p -> p.filterNotNull().takeIf { it.size == p.size } }
            val (x, y) = (parts(a) ?: return false) to (parts(than) ?: return false)
            return (0 until maxOf(x.size, y.size)).map { x.getOrElse(it) { 0 }.compareTo(y.getOrElse(it) { 0 }) }.firstOrNull { it != 0 }?.let { it > 0 } ?: false
        }
    }
}
