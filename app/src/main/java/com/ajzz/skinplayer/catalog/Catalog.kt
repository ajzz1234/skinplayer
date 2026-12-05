package com.ajzz.skinplayer.catalog

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder

data class SkinEntry(val name: String, val previewUrl: String?, val wmzUrl: String) {
    /** e.g. "Plus%21%20Mecha.wmz" -> "Plus! Mecha.wmz" */
    val fileName: String
        get() = URLDecoder.decode(wmzUrl.substringAfterLast('/').replace("+", "%2B"), "UTF-8")
}

/** Reads the skin list straight from https://wmpskinsarchive.neocities.org/ so new skins show up automatically. */
object Catalog {
    const val SITE = "https://wmpskinsarchive.neocities.org/"
    private const val UA = "SkinPlayer/1.0 (Android)"

    suspend fun fetch(cache: File): List<SkinEntry> = withContext(Dispatchers.IO) {
        val html = try {
            httpText(SITE).also { cache.writeText(it) }
        } catch (e: Exception) {
            if (cache.exists()) cache.readText() else throw e
        }
        val list = parse(html)
        if (list.isEmpty()) throw IOException("No skins found on the page")
        list
    }

    private fun httpText(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("User-Agent", UA)
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().readText()
        } finally {
            conn.disconnect()
        }
    }

    private val rowRe = Regex("<tr[^>]*>(.*?)</tr>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val cellRe = Regex("<td[^>]*>(.*?)</td>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val imgRe = Regex("<img[^>]+src\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
    private val wmzRe = Regex("href\\s*=\\s*[\"']([^\"']+\\.wmz)[\"']", RegexOption.IGNORE_CASE)
    private val tagRe = Regex("<[^>]+>")

    fun parse(html: String): List<SkinEntry> {
        val out = ArrayList<SkinEntry>()
        for (row in rowRe.findAll(html)) {
            val cells = cellRe.findAll(row.groupValues[1]).map { it.groupValues[1] }.toList()
            if (cells.size < 3) continue
            val wmz = wmzRe.find(cells[2])?.groupValues?.get(1) ?: continue
            val preview = imgRe.find(cells[0])?.groupValues?.get(1)
            var name = unescape(cells[1].replace(tagRe, "")).trim()
            val wmzUrl = absolute(wmz)
            if (name.isEmpty()) name = wmzUrl.substringAfterLast('/').substringBeforeLast('.')
            out.add(SkinEntry(name, preview?.let { absolute(it) }, wmzUrl))
        }
        if (out.isEmpty()) {
            // fallback: any .wmz link on the page
            for (m in wmzRe.findAll(html)) {
                val u = absolute(m.groupValues[1])
                out.add(SkinEntry(URLDecoder.decode(u.substringAfterLast('/'), "UTF-8").substringBeforeLast('.'), null, u))
            }
        }
        return out.distinctBy { it.wmzUrl }
    }

    private fun absolute(u: String): String =
        URI(SITE).resolve(u.trim().replace(" ", "%20")).toString()

    private fun unescape(s: String): String = s
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")

    suspend fun download(url: String, dest: File, onProgress: (Float) -> Unit) {
        withContext(Dispatchers.IO) {
            val part = File(dest.parentFile, dest.name + ".part")
            val conn = URL(url.replace(" ", "%20")).openConnection() as HttpURLConnection
            conn.connectTimeout = 20000
            conn.readTimeout = 30000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", UA)
            try {
                if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
                val total = conn.contentLengthLong
                conn.inputStream.use { input ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(32 * 1024)
                        var done = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
                if (dest.exists()) dest.delete()
                if (!part.renameTo(dest)) throw IOException("Could not save ${dest.name}")
            } finally {
                conn.disconnect()
                if (part.exists()) part.delete()
            }
        }
    }
}
