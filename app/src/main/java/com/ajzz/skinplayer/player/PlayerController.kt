package com.ajzz.skinplayer.player

import android.content.ContentUris
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import android.content.Context
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.log2
import kotlin.math.roundToInt

data class Track(
    val uri: Uri,
    val title: String,
    val artist: String,
    val album: String,
    val durationMs: Long,
)

/** Wraps ExoPlayer with the vocabulary Windows Media Player skins expect (seconds, 0-100 volume, playState codes). */
class PlayerController(context: Context) {

    private val exo: ExoPlayer = ExoPlayer.Builder(context).build()

    var tracks: List<Track> = emptyList()
        private set
    var playing by mutableStateOf(false)
        private set
    var nowTitle by mutableStateOf("Nothing playing")
        private set

    private var stopped = true

    private val audio = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    /** Streaming apps (Spotify, YouTube Music, JioSaavn ...) driven through their media session. */
    val external = ExternalMedia(context.applicationContext) { onExternalChanged() }

    /** true: the skin controls the streaming app instead of local files. */
    private var _streaming = mutableStateOf(false)
    val streaming: Boolean get() = _streaming.value
    private val ext: MediaController? get() = if (streaming) external.controller else null

    fun setStreaming(on: Boolean) {
        if (on == streaming) return
        _streaming.value = on
        if (on) {
            exo.pause()
            external.start()
        }
        queueVersion++
        refreshTitle()
        onStateChanged?.invoke()
    }

    private fun onExternalChanged() {
        if (!streaming) return
        queueVersion++
        playing = playState == 3
        refreshTitle()
        onStateChanged?.invoke()
    }

    private fun meta(key: String): String = ext?.metadata?.getString(key) ?: ""

    val hasMedia: Boolean get() = if (streaming) ext?.metadata != null || ext?.playbackState != null else tracks.isNotEmpty()
    val trackCount: Int get() = if (streaming) (if (hasMedia) 1 else 0) else tracks.size

    /** Called whenever playback state or the current track changes (used to refresh the home-screen widget). */
    var onStateChanged: (() -> Unit)? = null

    // ---- equalizer: the skin's 10 bands (31 Hz .. 16 kHz, -14..+14 dB) mapped onto the device's EQ bands
    val eqGains = DoubleArray(10)
    var enhanced = false
        private set
    private var equalizer: Equalizer? = null
    private var bass: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private val skinFreqs = doubleArrayOf(31.25, 62.5, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)

    private fun attachEffects(session: Int) {
        try { equalizer?.release() } catch (e: Exception) { }
        try { bass?.release() } catch (e: Exception) { }
        try { virtualizer?.release() } catch (e: Exception) { }
        equalizer = null; bass = null; virtualizer = null
        if (session == C.AUDIO_SESSION_ID_UNSET || session == 0) return
        try { equalizer = Equalizer(0, session).also { it.enabled = true } } catch (e: Exception) { }
        try { bass = BassBoost(0, session) } catch (e: Exception) { }
        try { virtualizer = Virtualizer(0, session) } catch (e: Exception) { }
        applyEq()
        applyEnhanced()
    }

    private fun applyEq() {
        val eq = equalizer ?: return
        try {
            val range = eq.bandLevelRange
            for (b in 0 until eq.numberOfBands) {
                val hz = eq.getCenterFreq(b.toShort()) / 1000.0
                val pos = log2(hz.coerceIn(skinFreqs.first(), skinFreqs.last()) / skinFreqs.first())
                val i = pos.toInt().coerceIn(0, skinFreqs.size - 2)
                val t = (pos - i).coerceIn(0.0, 1.0)
                val db = eqGains[i] * (1 - t) + eqGains[i + 1] * t
                val mb = (db * 100).toInt().coerceIn(range[0].toInt(), range[1].toInt())
                eq.setBandLevel(b.toShort(), mb.toShort())
            }
        } catch (e: Exception) {
            // effect not available on this device
        }
    }

    /** index 0..9, gain in dB as the skin reports it. */
    fun setEqGain(index: Int, db: Double) {
        if (index !in 0..9) return
        eqGains[index] = db.coerceIn(-14.0, 14.0)
        applyEq()
    }

    fun setEnhanced(on: Boolean) {
        enhanced = on
        applyEnhanced()
    }

    private fun applyEnhanced() {
        try {
            bass?.let { if (it.strengthSupported) it.setStrength((if (enhanced) 600 else 0).toShort()); it.enabled = enhanced }
        } catch (e: Exception) { }
        try {
            virtualizer?.let { if (it.strengthSupported) it.setStrength((if (enhanced) 700 else 0).toShort()); it.enabled = enhanced }
        } catch (e: Exception) { }
    }
    private var preMuteVolume = 1f

    /** Bumped whenever the queue changes; skins listen for currentPlaylist changes. */
    var queueVersion = 0
        private set
    var balance = 0

    var muted = false
        set(v) {
            if (v == field) return
            field = v
            if (streaming) {
                audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, if (v) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
                return
            }
            if (v) {
                preMuteVolume = exo.volume
                exo.volume = 0f
            } else {
                exo.volume = preMuteVolume
            }
        }

    val current: Track? get() = tracks.getOrNull(exo.currentMediaItemIndex)

    init {
        exo.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .build(),
            true
        )
        exo.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                playing = isPlaying
                onStateChanged?.invoke()
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                refreshTitle()
                onStateChanged?.invoke()
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                attachEffects(audioSessionId)
            }
        })
        attachEffects(exo.audioSessionId)
    }

    private fun refreshTitle() {
        if (streaming) {
            val t = meta(MediaMetadata.METADATA_KEY_TITLE)
            val a = meta(MediaMetadata.METADATA_KEY_ARTIST)
            nowTitle = if (t.isEmpty()) "Streaming: waiting for a track" else if (a.isEmpty()) t else "$t — $a"
            return
        }
        nowTitle = current?.let { "${it.title} — ${it.artist}" } ?: "Nothing playing"
    }

    fun setQueue(list: List<Track>, startIndex: Int = 0, autoplay: Boolean = false) {
        tracks = list
        queueVersion++
        if (list.isEmpty()) {
            exo.clearMediaItems()
            refreshTitle()
            return
        }
        exo.setMediaItems(list.map { MediaItem.fromUri(it.uri) }, startIndex.coerceIn(0, list.size - 1), 0L)
        exo.prepare()
        stopped = true
        refreshTitle()
        if (autoplay) play()
    }

    /** player.URL = ... from a skin, or a file picked by the user. */
    fun openUri(uri: Uri, title: String = "") {
        val name = title.ifBlank { uri.lastPathSegment ?: "Media" }
        setQueue(listOf(Track(uri, name, "", "", 0L)), 0, autoplay = true)
    }

    /** WMPOpenState: 13 media open, 0 nothing loaded. */
    val openState: Int get() = if (hasMedia) 13 else 0

    fun play() {
        ext?.let { it.transportControls.play(); return }
        if (streaming) return
        if (tracks.isEmpty()) return
        if (exo.playbackState == Player.STATE_IDLE) exo.prepare()
        if (exo.playbackState == Player.STATE_ENDED) exo.seekTo(0)
        stopped = false
        exo.play()
    }

    fun pause() {
        ext?.let { it.transportControls.pause(); return }
        exo.pause()
    }

    fun stop() {
        ext?.let { it.transportControls.stop(); return }
        exo.pause()
        exo.seekTo(0)
        stopped = true
    }

    fun next() {
        ext?.let { it.transportControls.skipToNext(); return }
        if (exo.hasNextMediaItem()) exo.seekToNextMediaItem()
        refreshTitle()
    }

    fun previous() {
        ext?.let { it.transportControls.skipToPrevious(); return }
        if (exo.currentPosition > 3000) exo.seekTo(0) else exo.seekToPreviousMediaItem()
        refreshTitle()
    }

    fun seekSec(sec: Double) {
        ext?.let { it.transportControls.seekTo((sec * 1000).toLong().coerceAtLeast(0L)); return }
        if (streaming || tracks.isEmpty()) return
        exo.seekTo((sec * 1000).toLong().coerceAtLeast(0L))
    }

    fun seekBy(deltaSec: Double) = seekSec(positionSec + deltaSec)

    val positionSec: Double
        get() {
            val c = ext
            if (streaming) {
                val st = c?.playbackState ?: return 0.0
                var p = st.position.toDouble()
                if (st.state == PlaybackState.STATE_PLAYING) p += (SystemClock.elapsedRealtime() - st.lastPositionUpdateTime) * st.playbackSpeed
                return (p / 1000.0).coerceAtLeast(0.0)
            }
            return exo.currentPosition / 1000.0
        }

    val durationSec: Double
        get() {
            if (streaming) return (ext?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L).coerceAtLeast(0L) / 1000.0
            val d = exo.duration
            return if (d != C.TIME_UNSET && d > 0) d / 1000.0 else (current?.durationMs ?: 0L) / 1000.0
        }

    val title: String get() = if (streaming) meta(MediaMetadata.METADATA_KEY_TITLE) else current?.title ?: ""
    val sourceUrl: String
        get() = if (streaming) meta(MediaMetadata.METADATA_KEY_TITLE) + "|" + meta(MediaMetadata.METADATA_KEY_ARTIST)
        else current?.uri?.toString() ?: ""

    var volumePct: Int
        get() = if (streaming) {
            (audio.getStreamVolume(AudioManager.STREAM_MUSIC) * 100f / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt()
        } else (exo.volume * 100f).roundToInt()
        set(v) {
            if (streaming) {
                audio.setStreamVolume(AudioManager.STREAM_MUSIC, (v.coerceIn(0, 100) * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 100f).roundToInt(), 0)
                return
            }
            exo.volume = v.coerceIn(0, 100) / 100f
        }

    /** WMPPlayState: 1 stopped, 2 paused, 3 playing, 6 buffering. */
    val playState: Int
        get() = when {
            streaming -> when (ext?.playbackState?.state) {
                PlaybackState.STATE_PLAYING -> 3
                PlaybackState.STATE_PAUSED -> 2
                PlaybackState.STATE_BUFFERING, PlaybackState.STATE_CONNECTING -> 6
                else -> 1
            }
            stopped || tracks.isEmpty() -> 1
            exo.isPlaying -> 3
            exo.playbackState == Player.STATE_BUFFERING -> 6
            else -> 2
        }

    val statusText: String
        get() = when (playState) {
            3 -> "Playing"
            2 -> "Paused"
            6 -> "Buffering"
            else -> "Stopped"
        }

    fun available(action: String): Boolean = if (streaming) availableStreaming(action) else when (action.lowercase()) {
        "play" -> tracks.isNotEmpty() && playState != 3
        "pause" -> playState == 3
        "stop" -> playState == 2 || playState == 3 || playState == 6
        "currentposition", "fastforward", "fastreverse" -> tracks.isNotEmpty() && playState != 1
        "next" -> exo.hasNextMediaItem()
        "previous" -> tracks.isNotEmpty()
        else -> false
    }

    private fun availableStreaming(action: String): Boolean {
        val acts = ext?.playbackState?.actions ?: 0L
        return when (action.lowercase()) {
            "play" -> hasMedia && playState != 3
            "pause" -> playState == 3
            "stop" -> playState == 2 || playState == 3 || playState == 6
            "currentposition", "fastforward", "fastreverse" -> hasMedia && playState != 1
            "next" -> acts and PlaybackState.ACTION_SKIP_TO_NEXT != 0L
            "previous" -> acts and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L
            else -> false
        }
    }

    fun info(attr: String): String = if (streaming) when (attr.lowercase()) {
        "title" -> meta(MediaMetadata.METADATA_KEY_TITLE)
        "author", "artist", "wm/albumartist" -> meta(MediaMetadata.METADATA_KEY_ARTIST)
        "album", "wm/albumtitle" -> meta(MediaMetadata.METADATA_KEY_ALBUM)
        else -> ""
    } else when (attr.lowercase()) {
        "title" -> current?.title ?: ""
        "author", "artist", "wm/albumartist" -> current?.artist ?: ""
        "album", "wm/albumtitle" -> current?.album ?: ""
        else -> ""
    }

    fun getMode(mode: String): Boolean = when (mode.lowercase()) {
        "shuffle" -> exo.shuffleModeEnabled
        "loop" -> exo.repeatMode == Player.REPEAT_MODE_ALL
        else -> false
    }

    fun setMode(mode: String, on: Boolean) {
        when (mode.lowercase()) {
            "shuffle" -> exo.shuffleModeEnabled = on
            "loop" -> exo.repeatMode = if (on) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        }
    }

    fun release() {
        external.stop()
        attachEffects(C.AUDIO_SESSION_ID_UNSET)
        exo.release()
    }
}

object Library {
    fun load(context: Context): List<Track> {
        val out = ArrayList<Track>()
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.DURATION,
        )
        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 AND ${MediaStore.Audio.Media.DURATION} > 30000"
        context.contentResolver.query(
            collection, projection, selection, null, "${MediaStore.Audio.Media.TITLE} COLLATE NOCASE"
        )?.use { c ->
            val iId = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val iTitle = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val iArtist = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val iAlbum = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val iDur = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            while (c.moveToNext()) {
                out.add(
                    Track(
                        uri = ContentUris.withAppendedId(collection, c.getLong(iId)),
                        title = c.getString(iTitle) ?: "Unknown",
                        artist = c.getString(iArtist) ?: "Unknown artist",
                        album = c.getString(iAlbum) ?: "",
                        durationMs = c.getLong(iDur),
                    )
                )
            }
        }
        return out
    }
}
