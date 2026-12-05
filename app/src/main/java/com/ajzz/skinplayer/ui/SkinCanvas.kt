package com.ajzz.skinplayer.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import com.ajzz.skinplayer.skin.SkinRuntime

/** Draws a running skin and forwards touches to it. The tick loop drives script timers and animations. */
@Composable
fun SkinCanvas(rt: SkinRuntime, modifier: Modifier = Modifier) {
    LaunchedEffect(rt) {
        while (true) {
            withFrameMillis { rt.tick() }
        }
    }
    Canvas(
        modifier = modifier.pointerInput(rt) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                rt.pointerDown(down.position.x, down.position.y)
                while (true) {
                    val event = awaitPointerEvent()
                    val ch = event.changes.firstOrNull { it.id == down.id } ?: break
                    if (!ch.pressed) {
                        rt.pointerUp(ch.position.x, ch.position.y)
                        break
                    }
                    rt.pointerMove(ch.position.x, ch.position.y)
                    ch.consume()
                }
                rt.pointerCancel()
            }
        }
    ) {
        @Suppress("UNUSED_VARIABLE")
        val redrawOnTick = rt.frame // reading this state redraws the canvas every tick
        drawIntoCanvas { rt.draw(it.nativeCanvas, size.width, size.height) }
    }
}
