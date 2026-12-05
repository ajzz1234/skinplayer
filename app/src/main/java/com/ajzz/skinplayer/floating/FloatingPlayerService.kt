package com.ajzz.skinplayer.floating

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ajzz.skinplayer.MainActivity
import com.ajzz.skinplayer.SkinApp
import kotlin.math.max
import kotlin.math.roundToInt

/** Shows the applied skin's main window as a draggable, resizable overlay above other apps. */
class FloatingPlayerService : Service() {

    private var wm: WindowManager? = null
    private var view: FloatingSkinView? = null
    private var params: WindowManager.LayoutParams? = null
    private var aspect = 1f

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        if (view == null) show()
        return START_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Floating player", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(
            this, 1, Intent(this, FloatingPlayerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE
        )
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("Skin Player")
            .setContentText("Floating player is on")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Close", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(1, n)
    }

    private fun show() {
        val model = (application as SkinApp).model
        val rt = model.ensureRuntime()
        if (rt == null) {
            stopSelf()
            return
        }
        aspect = rt.primaryAspect().coerceIn(0.2f, 5f)
        val d = resources.displayMetrics
        val width = (300f * d.density).roundToInt()
        val lp = WindowManager.LayoutParams(
            width, (width / aspect).roundToInt(),
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.START
        lp.x = (d.widthPixels - width) / 2
        lp.y = (d.heightPixels * 0.2f).toInt()
        params = lp
        val manager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = manager
        val v = FloatingSkinView(
            this, rt,
            onClose = { stopSelf() },
            onDrag = { dx, dy ->
                lp.x += dx
                lp.y += dy
                update()
            },
            onResize = { dx ->
                val nw = (lp.width + dx).coerceIn((140f * d.density).roundToInt(), max((d.widthPixels * 1.2f).roundToInt(), 400))
                lp.width = nw
                lp.height = (nw / aspect).roundToInt()
                update()
            },
        )
        view = v
        try {
            manager.addView(v, lp)
            running = true
        } catch (e: Exception) {
            // overlay permission missing
            stopSelf()
        }
    }

    private fun update() {
        val v = view ?: return
        val lp = params ?: return
        try {
            wm?.updateViewLayout(v, lp)
        } catch (e: Exception) {
        }
    }

    override fun onDestroy() {
        running = false
        view?.let {
            try {
                wm?.removeView(it)
            } catch (e: Exception) {
            }
        }
        view = null
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "floating"
        private const val ACTION_STOP = "stop"

        /** Read by the UI to show the toggle state. */
        var running by mutableStateOf(false)
            private set

        fun start(context: Context) {
            val i = Intent(context, FloatingPlayerService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(i) else context.startService(i)
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, FloatingPlayerService::class.java))
        }
    }
}
