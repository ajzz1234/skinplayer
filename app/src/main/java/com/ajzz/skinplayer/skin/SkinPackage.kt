package com.ajzz.skinplayer.skin

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.util.LruCache
import java.io.File
import java.nio.ByteBuffer
import java.util.zip.ZipInputStream
import kotlin.math.abs

/** A loaded .wmz skin: the zip's files in memory, the parsed .wms theme, and image caches. */
class SkinPackage(val name: String, private val files: Map<String, ByteArray>) {

    val theme: WmsNode?

    // frame-sequence skins (e.g. 150 intro PNGs) would otherwise fill memory, so bitmaps live in an LRU cache
    private val cache = object : LruCache<String, Bitmap>(96 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val missing = HashSet<String>()
    private val sizes = HashMap<String, IntArray?>()
    private val animatedFlag = HashMap<String, Boolean>()

    init {
        val wms = files.keys.filter { it.endsWith(".wms") }.maxByOrNull { files[it]!!.size }
        theme = wms?.let { WmsParser.parse(files[it]!!) }
    }

    fun bytes(path: String?): ByteArray? {
        if (path.isNullOrBlank()) return null
        val n = norm(path)
        files[n]?.let { return it }
        val base = n.substringAfterLast('/')
        val hit = files.keys.firstOrNull { it == base || it.endsWith("/$base") } ?: return null
        return files[hit]
    }

    fun text(path: String?): String? = bytes(path)?.let { WmsParser.decode(it) }

    /** Pixel size of an image without decoding it: [width, height]. */
    fun imageSize(path: String?): IntArray? {
        if (path.isNullOrBlank()) return null
        val k = norm(path)
        if (sizes.containsKey(k)) return sizes[k]
        val b = bytes(path)
        var r: IntArray? = null
        if (b != null) {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, o)
            if (o.outWidth > 0) r = intArrayOf(o.outWidth, o.outHeight)
        }
        sizes[k] = r
        return r
    }

    /** Still bitmap (first frame for GIFs). [key] is a colour that becomes transparent (the view's transparencyColor). */
    fun bitmap(path: String?, key: Int?): Bitmap? {
        if (path.isNullOrBlank()) return null
        val ck = norm(path) + "|" + (key?.toString() ?: "-")
        cache.get(ck)?.let { return it }
        if (missing.contains(ck)) return null
        val bm = try {
            decode(path, key)
        } catch (e: Throwable) {
            null
        }
        if (bm == null) missing.add(ck) else cache.put(ck, bm)
        return bm
    }

    private fun decode(path: String, key: Int?): Bitmap? {
        val b = bytes(path) ?: return null
        val o = BitmapFactory.Options().apply {
            inScaled = false
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bm = BitmapFactory.decodeByteArray(b, 0, b.size, o) ?: return null
        if (key == null) return bm
        applyColorKey(bm, key)
        return bm
    }

    /**
     * Makes every pixel close to [key] fully transparent. For the classic magenta key (#FF00FF) the
     * pinkish pixels left by GIF dithering and JPEG noise around it are removed too, so no purple boxes or halos remain.
     */
    fun applyColorKey(bm: Bitmap, key: Int) {
        val w = bm.width
        val h = bm.height
        val px = IntArray(w * h)
        bm.getPixels(px, 0, w, 0, 0, w, h)
        val kr = (key shr 16) and 255
        val kg = (key shr 8) and 255
        val kb = key and 255
        val magenta = (key and 0xFFFFFF) == 0xFF00FF
        for (i in px.indices) {
            val c = px[i]
            if ((c ushr 24) == 0) continue
            val r = (c shr 16) and 255
            val g = (c shr 8) and 255
            val b = c and 255
            if (abs(r - kr) <= 4 && abs(g - kg) <= 4 && abs(b - kb) <= 4) {
                px[i] = 0
            } else if (magenta && r >= 190 && b >= 190 && g <= 100 && abs(r - b) <= 50) {
                px[i] = 0
            }
        }
        bm.setPixels(px, 0, w, 0, 0, w, h)
    }

    /** True for GIFs with more than one frame. */
    fun isAnimated(path: String?): Boolean {
        if (path.isNullOrBlank()) return false
        val k = norm(path)
        if (!k.endsWith(".gif")) return false
        animatedFlag[k]?.let { return it }
        val r = newAnimation(path) != null
        animatedFlag[k] = r
        return r
    }

    /** A fresh animation instance (so a script can restart a GIF by re-assigning its image). */
    fun newAnimation(path: String?): AnimatedImageDrawable? {
        val b = bytes(path) ?: return null
        return try {
            val d = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(b)))
            d as? AnimatedImageDrawable
        } catch (e: Throwable) {
            null
        }
    }

    companion object {
        fun norm(p: String): String = p.replace('\\', '/').trim().trimStart('/', '.').trimStart('/').lowercase()

        fun load(file: File): SkinPackage {
            val files = HashMap<String, ByteArray>()
            ZipInputStream(file.inputStream().buffered()).use { zin ->
                var e = zin.nextEntry
                while (e != null) {
                    if (!e.isDirectory) files[norm(e.name)] = zin.readBytes()
                    e = zin.nextEntry
                }
            }
            return SkinPackage(file.nameWithoutExtension, files)
        }
    }
}
