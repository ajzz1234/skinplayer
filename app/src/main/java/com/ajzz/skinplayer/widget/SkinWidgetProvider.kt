package com.ajzz.skinplayer.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.widget.RemoteViews
import com.ajzz.skinplayer.R
import com.ajzz.skinplayer.SkinApp
import kotlin.math.max
import kotlin.math.min

/**
 * Home-screen widget showing the applied skin's main window. A widget can't run scripts or animate,
 * so it shows a snapshot that is re-rendered after every tap and whenever playback changes.
 * Taps are reported by a 10x10 invisible grid and replayed on the skin at that spot.
 */
class SkinWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        for (id in ids) render(context, manager, id)
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, newOptions: android.os.Bundle) {
        render(context, manager, id)
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TAP) {
            val id = intent.getIntExtra(EXTRA_ID, -1)
            val r = intent.getIntExtra(EXTRA_ROW, 0)
            val c = intent.getIntExtra(EXTRA_COL, 0)
            val model = (context.applicationContext as SkinApp).model
            val rt = model.ensureRuntime()
            if (rt != null && id != -1) {
                val (w, h) = sizeOf(context, AppWidgetManager.getInstance(context), id)
                rt.tapPrimary((c + 0.5f) / N, (r + 0.5f) / N, w.toFloat(), h.toFloat())
            }
            refreshAll(context)
            return
        }
        super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_TAP = "com.ajzz.skinplayer.WIDGET_TAP"
        private const val EXTRA_ID = "id"
        private const val EXTRA_ROW = "row"
        private const val EXTRA_COL = "col"
        private const val N = 10

        fun refreshAll(context: Context) {
            val mgr = AppWidgetManager.getInstance(context)
            val ids = mgr.getAppWidgetIds(ComponentName(context, SkinWidgetProvider::class.java))
            for (id in ids) render(context, mgr, id)
        }

        private fun sizeOf(context: Context, mgr: AppWidgetManager, id: Int): Pair<Int, Int> {
            val o = mgr.getAppWidgetOptions(id)
            val d = context.resources.displayMetrics.density
            val wdp = max(o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 160), 80)
            val hdp = max(o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160), 80)
            var w = (wdp * d).toInt()
            var h = (hdp * d).toInt()
            val longSide = max(w, h)
            if (longSide > 900) {
                val k = 900f / longSide
                w = (w * k).toInt()
                h = (h * k).toInt()
            }
            return Pair(max(w, 1), max(h, 1))
        }

        private fun render(context: Context, mgr: AppWidgetManager, id: Int) {
            val views = RemoteViews(context.packageName, R.layout.skin_widget)
            val model = (context.applicationContext as SkinApp).model
            val rt = model.ensureRuntime()
            if (rt != null) {
                val (w, h) = sizeOf(context, mgr, id)
                try {
                    rt.syncNow()
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    rt.drawPrimary(Canvas(bmp), w.toFloat(), h.toFloat())
                    views.setImageViewBitmap(R.id.skin_img, bmp)
                } catch (e: Exception) {
                    // keep the previous image
                }
            }
            for (r in 0 until N) for (c in 0 until N) {
                val cell = context.resources.getIdentifier("cell_${r}_$c", "id", context.packageName)
                val i = Intent(context, SkinWidgetProvider::class.java).apply {
                    action = ACTION_TAP
                    putExtra(EXTRA_ID, id)
                    putExtra(EXTRA_ROW, r)
                    putExtra(EXTRA_COL, c)
                }
                val pi = PendingIntent.getBroadcast(
                    context, id * 1000 + r * N + c, i,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                )
                views.setOnClickPendingIntent(cell, pi)
            }
            mgr.updateAppWidget(id, views)
        }
    }
}
