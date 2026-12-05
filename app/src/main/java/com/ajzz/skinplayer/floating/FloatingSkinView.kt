package com.ajzz.skinplayer.floating

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.MotionEvent
import android.view.View
import com.ajzz.skinplayer.skin.SkinRuntime
import kotlin.math.abs

/** The skin's main window, drawn live (animations and scripts running) inside a floating overlay. */
class FloatingSkinView(
    context: Context,
    private val rt: SkinRuntime,
    private val onClose: () -> Unit,
    private val onDrag: (dx: Int, dy: Int) -> Unit,
    private val onResize: (dx: Int) -> Unit,
) : View(context) {

    private val dp = resources.displayMetrics.density
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 255, 255, 255) }
    private val closePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 220, 50, 50) }
    private val xPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; strokeWidth = 2f * dp }

    private enum class Mode { NONE, SKIN, DRAG, RESIZE, CLOSE }

    private var mode = Mode.NONE
    private var lastX = 0f
    private var lastY = 0f

    override fun onDraw(canvas: Canvas) {
        rt.tick()
        rt.drawPrimary(canvas, width.toFloat(), height.toFloat())
        val r = 11f * dp
        canvas.drawCircle(width - r - 2 * dp, r + 2 * dp, r, closePaint)
        val cx = width - r - 2 * dp
        val cy = r + 2 * dp
        val k = r * 0.4f
        canvas.drawLine(cx - k, cy - k, cx + k, cy + k, xPaint)
        canvas.drawLine(cx - k, cy + k, cx + k, cy - k, xPaint)
        canvas.drawCircle(width - 10f * dp, height - 10f * dp, 7f * dp, handlePaint)
        postInvalidateOnAnimation()
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val w = width.toFloat()
        val h = height.toFloat()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastX = e.rawX
                lastY = e.rawY
                mode = when {
                    e.x > w - 26f * dp && e.y < 26f * dp -> Mode.CLOSE
                    e.x > w - 24f * dp && e.y > h - 24f * dp -> Mode.RESIZE
                    rt.primaryDown(e.x, e.y, w, h) -> Mode.SKIN
                    else -> Mode.DRAG
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = (e.rawX - lastX).toInt()
                val dy = (e.rawY - lastY).toInt()
                when (mode) {
                    Mode.SKIN -> rt.primaryMove(e.x, e.y, w, h)
                    Mode.DRAG -> if (dx != 0 || dy != 0) { onDrag(dx, dy); lastX = e.rawX; lastY = e.rawY }
                    Mode.RESIZE -> if (abs(dx) > 0) { onResize(dx); lastX = e.rawX; lastY = e.rawY }
                    else -> {}
                }
            }
            MotionEvent.ACTION_UP -> {
                when (mode) {
                    Mode.SKIN -> rt.primaryUp(e.x, e.y, w, h)
                    Mode.CLOSE -> if (e.x > w - 26f * dp && e.y < 26f * dp) onClose()
                    else -> {}
                }
                mode = Mode.NONE
            }
            MotionEvent.ACTION_CANCEL -> mode = Mode.NONE
        }
        return true
    }
}
