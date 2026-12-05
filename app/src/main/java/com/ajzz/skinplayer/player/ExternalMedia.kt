package com.ajzz.skinplayer.player

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationManagerCompat

class StreamingApp(val name: String, val pkg: String)

/**
 * Finds and follows the media session of a streaming app so a skin can control it.
 * The streaming app keeps playing the audio; the skin shows its track and drives play/pause/next/seek.
 */
class ExternalMedia(private val ctx: Context, private val onChange: () -> Unit) {

    var controller: MediaController? by mutableStateOf(null)
        private set

    /** Package to follow, or null to follow whichever app is playing. */
    var preferred: String? by mutableStateOf(null)

    val known = listOf(
        StreamingApp("Spotify", "com.spotify.music"),
        StreamingApp("YouTube Music", "com.google.android.apps.youtube.music"),
        StreamingApp("JioSaavn", "com.jio.media.jiobeats"),
        StreamingApp("Apple Music", "com.apple.android.music"),
        StreamingApp("Amazon Music", "com.amazon.mp3"),
        StreamingApp("Gaana", "com.gaana"),
        StreamingApp("Wynk Music", "com.bsbportal.music"),
    )

    private var manager: MediaSessionManager? = null
    private var listener: MediaSessionManager.OnActiveSessionsChangedListener? = null
    private val component = ComponentName(ctx, MediaListenerService::class.java)

    private val callback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = onChange()
        override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = onChange()
        override fun onSessionDestroyed() {
            refresh()
        }
    }

    fun hasAccess(): Boolean = NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName)

    fun installed(): List<StreamingApp> = known.filter { ctx.packageManager.getLaunchIntentForPackage(it.pkg) != null }

    fun launchIntent(pkg: String): Intent? =
        ctx.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    fun start() {
        if (!hasAccess()) return
        try {
            val m = manager ?: (ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager).also { manager = it }
            if (listener == null) {
                val l = MediaSessionManager.OnActiveSessionsChangedListener { pick(it ?: emptyList()) }
                listener = l
                m.addOnActiveSessionsChangedListener(l, component)
            }
            pick(m.getActiveSessions(component))
        } catch (e: SecurityException) {
            // access revoked
        }
    }

    fun refresh() = start()

    fun stop() {
        try {
            listener?.let { manager?.removeOnActiveSessionsChangedListener(it) }
        } catch (e: Exception) {
        }
        listener = null
        applyController(null)
    }

    private fun pick(list: List<MediaController>) {
        val others = list.filter { it.packageName != ctx.packageName }
        val chosen = preferred?.let { p -> others.firstOrNull { it.packageName == p } }
            ?: if (preferred == null) {
                others.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: others.firstOrNull()
            } else null
        applyController(chosen)
    }

    private fun applyController(c: MediaController?) {
        if (controller?.sessionToken == c?.sessionToken && controller != null) return
        controller?.let { try { it.unregisterCallback(callback) } catch (e: Exception) { } }
        controller = c
        c?.registerCallback(callback)
        onChange()
    }
}
