package com.ajzz.skinplayer.skin

import android.media.AudioAttributes
import android.media.MediaPlayer
import java.io.File

/** Plays a skin's WAV effects (button clicks, window sounds, intro/outro) without interrupting the music. */
class SkinSound(private val cacheDir: File) {
    private val active = ArrayList<MediaPlayer>()

    fun play(name: String, bytes: ByteArray) {
        try {
            val f = File(cacheDir, "skinfx_" + name.hashCode() + "_" + bytes.size + ".wav")
            if (!f.exists()) f.writeBytes(bytes)
            val mp = MediaPlayer()
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            mp.setDataSource(f.absolutePath)
            mp.setOnPreparedListener { it.start() }
            mp.setOnCompletionListener { p ->
                p.release()
                active.remove(p)
            }
            mp.setOnErrorListener { p, _, _ ->
                p.release()
                active.remove(p)
                true
            }
            active.add(mp)
            mp.prepareAsync()
        } catch (e: Exception) {
            // a missing or broken sound effect must never break the skin
        }
    }

    fun stopAll() {
        for (p in ArrayList(active)) {
            try {
                p.release()
            } catch (e: Exception) {
            }
        }
        active.clear()
    }
}
