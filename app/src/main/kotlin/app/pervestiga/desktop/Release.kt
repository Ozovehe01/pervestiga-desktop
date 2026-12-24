package app.pervestiga.desktop

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URI

/** Where a system's newest installer is, always under the same address, with the version it is beside it. */
class Release(private val at: String, installer: String) {
    val installer = "$at/$installer"

    /** The version that is out, where it is newer than this one. Null too when there is no telling: no connection, or an app that wasn't installed. */
    suspend fun newer(): String? = withContext(Dispatchers.IO) {
        val mine = VERSION ?: return@withContext null
        runCatching {
            val c = URI("$at/version.txt").toURL().openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            try { c.inputStream.use { it.readNBytes(64) }.decodeToString().trim() } finally { c.disconnect() }
        }.getOrNull()?.takeIf { isNewer(it, mine) }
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
