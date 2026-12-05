package com.ajzz.skinplayer.ui

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

private val imageCache = LruCache<String, ImageBitmap>(60)

private fun fetch(url: String): ImageBitmap? {
    imageCache.get(url)?.let { return it }
    return try {
        val conn = URL(url.replace(" ", "%20")).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 20000
        conn.setRequestProperty("User-Agent", "SkinPlayer/1.0 (Android)")
        val bytes = try {
            conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        var sample = 1
        while (bounds.outWidth / sample > 480) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.asImageBitmap()
        if (bmp != null) imageCache.put(url, bmp)
        bmp
    } catch (e: Exception) {
        null
    }
}

@Composable
fun RemoteImage(url: String?, modifier: Modifier = Modifier) {
    val bmp by produceState<ImageBitmap?>(null, url) {
        value = if (url == null) null else withContext(Dispatchers.IO) { fetch(url) }
    }
    bmp?.let {
        Image(bitmap = it, contentDescription = null, modifier = modifier, contentScale = ContentScale.Fit)
    }
}
