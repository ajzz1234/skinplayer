package com.ajzz.skinplayer.skin

import android.graphics.Canvas
import android.net.Uri
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.ajzz.skinplayer.player.PlayerController
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import kotlin.math.min
import kotlin.math.roundToInt

/** What the skin engine needs from the Android app. */
interface SkinServices {
    fun playSound(name: String, bytes: ByteArray)
    fun openFileDialog()
    fun loadPref(skin: String, key: String): String?
    fun savePref(skin: String, key: String, value: String)
}

class ViewDef(val id: String, val label: String)

/**
 * Hosts a whole skin: every <view> is a window that scripts open and close (theme.openView/closeView).
 * Windows are laid out together on the phone screen; the app's chips can also open or close them.
 */
class SkinRuntime(
    private val pkg: SkinPackage,
    private val player: PlayerController,
    private val services: SkinServices,
) {
    /** Read in the canvas so it redraws every tick. */
    var frame by mutableStateOf(0)

    /** Bumped when a window opens or closes, so the UI can refresh its chips. */
    var openVersion by mutableStateOf(0)
        private set

    val title: String = pkg.theme?.attr("title") ?: pkg.name

    private val viewNodes: List<WmsNode> = pkg.theme?.children?.filter { it.tag == "view" } ?: emptyList()

    val viewDefs: List<ViewDef> = viewNodes
        .filter {
            val id = (it.attr("id") ?: "").lowercase()
            id != "previewview" && id != "controlview" && (it.attr("width") != null || it.attr("backgroundimage") != null)
        }
        .map { ViewDef(it.attr("id") ?: "", labelFor(it.attr("id") ?: "")) }

    /** True only while handling a touch: scripts may open the file picker only because the user tapped something. */
    private var gesture = false

    private val windows = ArrayList<SkinWindow>()
    private val closeQueue = ArrayList<SkinWindow>()
    private val prefs = HashMap<String, String>()
    private val mediaStore = HashMap<String, Any?>()
    private val errors = ArrayList<String>()

    val lastError: String? get() = errors.lastOrNull()

    private fun labelFor(id: String): String = when (id.lowercase()) {
        "mainview" -> "Main"
        "plview" -> "Playlist"
        "eqview" -> "EQ"
        "visview" -> "Visuals"
        "videoview" -> "Video"
        "infoview" -> "Info"
        "vidremoteview" -> "Remote"
        "metaview" -> "Meta"
        else -> id.removeSuffix("View").replaceFirstChar { it.uppercase() }
    }

    fun log(msg: String) {
        errors.add(msg)
        if (errors.size > 50) errors.removeAt(0)
    }

    // ------------------------------------------------------------------ windows

    private fun order(w: SkinWindow): Int = viewNodes.indexOfFirst { (it.attr("id") ?: "").equals(w.id, true) }

    fun isOpen(id: String): Boolean = windows.any { !it.closed && it.id.equals(id, true) }

    val isEmpty: Boolean get() = windows.none { !it.closed }

    fun start() {
        if (viewNodes.isEmpty()) {
            log("This skin defines no views")
            return
        }
        val control = viewNodes.firstOrNull { (it.attr("id") ?: "").equals("controlview", true) }
        if (control != null) {
            openView("controlView")
        } else {
            viewNodes.firstOrNull { !(it.attr("id") ?: "").equals("previewview", true) }?.let { openView(it.attr("id") ?: "") }
        }
        flush()
    }

    fun restart() {
        for (w in ArrayList(windows)) closeNow(w)
        windows.clear()
        start()
    }

    fun openView(id: String) {
        if (isOpen(id)) return
        val n = viewNodes.firstOrNull { (it.attr("id") ?: "").equals(id, true) } ?: return
        val w = SkinWindow(this, pkg, player, n)
        windows.add(w)
        windows.sortBy { order(it) }
        openVersion++
        w.load()
    }

    fun toggle(id: String) {
        if (isOpen(id)) {
            windows.firstOrNull { !it.closed && it.id.equals(id, true) }?.let { requestClose(it) }
            flush()
        } else {
            openView(id)
        }
    }

    fun requestClose(w: SkinWindow) {
        if (!closeQueue.contains(w)) closeQueue.add(w)
    }

    private fun flush() {
        var guard = 0
        while (closeQueue.isNotEmpty() && guard++ < 50) closeNow(closeQueue.removeAt(0))
    }

    private fun closeNow(w: SkinWindow) {
        if (w.closed) return
        w.close()
        windows.remove(w)
        openVersion++
        if (w.id.equals("controlview", true)) {
            for (o in ArrayList(windows)) closeNow(o)
        }
    }

    // ------------------------------------------------------------------ preferences + sound

    private fun pref(key: String): String? {
        val k = key.lowercase()
        prefs[k]?.let { return it }
        return services.loadPref(pkg.name, k)?.also { prefs[k] = it }
    }

    private fun savePref(key: String, value: String) {
        val k = key.lowercase()
        prefs[k] = value
        services.savePref(pkg.name, k, value)
    }

    private fun playSound(name: String) {
        pkg.bytes(name)?.let { services.playSound(name, it) }
    }

    // ------------------------------------------------------------------ JavaScript globals

    private fun fmt(sec: Double): String {
        val s = sec.toLong().coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    private val themeJs = JsObj(
        getter = { k ->
            when (k) {
                "title" -> title
                "currentviewid" -> windows.lastOrNull()?.id ?: ""
                else -> Scriptable.NOT_FOUND
            }
        },
        setter = { k, v ->
            if (k == "currentviewid") {
                openView(Context.toString(v))
                true
            } else false
        },
        fns = mapOf<String, (Array<Any?>) -> Any?>(
            "openview" to fn { a -> openView(jsStr(a, 0)); null },
            "closeview" to fn { a ->
                windows.firstOrNull { !it.closed && it.id.equals(jsStr(a, 0), true) }?.let { requestClose(it) }
                null
            },
            "loadpreference" to fn { a -> pref(jsStr(a, 0)) ?: "--" },
            "savepreference" to fn { a -> savePref(jsStr(a, 0), jsStr(a, 1)); null },
            "playsound" to fn { a -> playSound(jsStr(a, 0)); null },
            "opendialog" to fn { _ -> if (gesture) services.openFileDialog(); "" },
        ),
    )

    private val emptyCollection: JsObj by lazy {
        JsObj(
            getter = { k -> if (k == "count") 0.0 else Scriptable.NOT_FOUND },
            fns = mapOf<String, (Array<Any?>) -> Any?>(
                "item" to fn { _ -> null },
                "getall" to fn { _ -> emptyCollection },
                "getbyname" to fn { _ -> emptyCollection },
                "getbygenre" to fn { _ -> emptyCollection },
                "getbyalbum" to fn { _ -> emptyCollection },
                "getbyauthor" to fn { _ -> emptyCollection },
                "add" to fn { _ -> null },
                "remove" to fn { _ -> null },
            ),
        )
    }

    private val mediacenterJs = JsObj(
        getter = { k ->
            mediaStore[k] ?: when (k) {
                "videozoom" -> 100.0
                "effecttype" -> "Bars"
                else -> 0.0
            }
        },
        setter = { k, v -> mediaStore[k] = jsIn(v); true },
    )

    private val eventJs = JsObj(getter = { 0.0 })

    private val playerJs: JsObj by lazy {
        val controls = JsObj(
            getter = { k ->
                when (k) {
                    "currentposition" -> player.positionSec
                    "currentpositionstring" -> fmt(player.positionSec)
                    else -> Scriptable.NOT_FOUND
                }
            },
            setter = { k, v -> if (k == "currentposition") { player.seekSec(v.asDouble() ?: 0.0); true } else false },
            fns = mapOf<String, (Array<Any?>) -> Any?>(
                "play" to fn { _ -> player.play(); null },
                "pause" to fn { _ -> player.pause(); null },
                "stop" to fn { _ -> player.stop(); null },
                "next" to fn { _ -> player.next(); null },
                "previous" to fn { _ -> player.previous(); null },
                "fastforward" to fn { _ -> player.seekBy(5.0); null },
                "fastreverse" to fn { _ -> player.seekBy(-5.0); null },
                "isavailable" to fn { a -> player.available(jsStr(a, 0)) },
            ),
        )
        val media = JsObj(
            getter = { k ->
                when (k) {
                    "name", "title" -> player.title
                    "duration" -> player.durationSec
                    "durationstring" -> fmt(player.durationSec)
                    "sourceurl" -> player.sourceUrl
                    "author", "artist" -> player.info("author")
                    "album" -> player.info("album")
                    "imagesourcewidth", "imagesourceheight" -> 0.0
                    else -> Scriptable.NOT_FOUND
                }
            },
            fns = mapOf<String, (Array<Any?>) -> Any?>("getiteminfo" to fn { a -> player.info(jsStr(a, 0)) }),
        )
        val settings = JsObj(
            getter = { k ->
                when (k) {
                    "volume" -> player.volumePct.toDouble()
                    "mute" -> player.muted
                    "balance" -> player.balance.toDouble()
                    "playcount" -> 1.0
                    else -> Scriptable.NOT_FOUND
                }
            },
            setter = { k, v ->
                when (k) {
                    "volume" -> { player.volumePct = (v.asDouble() ?: 0.0).roundToInt(); true }
                    "mute" -> { player.muted = v.asBool(false); true }
                    "balance" -> { player.balance = (v.asDouble() ?: 0.0).roundToInt(); true }
                    else -> false
                }
            },
            fns = mapOf<String, (Array<Any?>) -> Any?>(
                "getmode" to fn { a -> player.getMode(jsStr(a, 0)) },
                "setmode" to fn { a -> player.setMode(jsStr(a, 0), a.getOrNull(1).asBool(false)); null },
            ),
        )
        val playlist = JsObj(
            getter = { k ->
                when (k) {
                    "count" -> player.trackCount.toDouble()
                    "name" -> "Library"
                    else -> Scriptable.NOT_FOUND
                }
            },
            fns = mapOf<String, (Array<Any?>) -> Any?>("item" to fn { _ -> media }),
        )
        JsObj(
            getter = { k ->
                when (k) {
                    "controls" -> controls
                    "currentmedia" -> media
                    "settings" -> settings
                    "currentplaylist" -> playlist
                    "playstate" -> player.playState.toDouble()
                    "status" -> player.statusText
                    "openstate" -> player.openState.toDouble()
                    "url" -> player.sourceUrl
                    "fullscreen" -> false
                    "mediacollection", "cdromcollection", "playlistcollection" -> emptyCollection
                    else -> Scriptable.NOT_FOUND
                }
            },
            setter = { k, v ->
                when (k) {
                    "url" -> {
                        val s = Context.toString(v ?: "")
                        if (s.isNotBlank()) player.openUri(Uri.parse(s))
                        true
                    }
                    "fullscreen" -> true
                    else -> false
                }
            },
            fns = mapOf<String, (Array<Any?>) -> Any?>("newplaylist" to fn { _ -> emptyCollection }),
        )
    }

    fun globals(): List<Pair<String, Scriptable>> = listOf(
        "theme" to themeJs,
        "player" to playerJs,
        "mediacenter" to mediacenterJs,
        "event" to eventJs,
    )

    // ------------------------------------------------------------------ equalizer bridge

    fun eqGet(key: String): Any? = when {
        key.startsWith("gainlevel") -> key.removePrefix("gainlevel").toIntOrNull()?.let { player.eqGains.getOrNull(it - 1) }
        key == "enhancedaudio" -> player.enhanced
        else -> null
    }

    fun eqSet(key: String, v: Any?) {
        when {
            key.startsWith("gainlevel") -> key.removePrefix("gainlevel").toIntOrNull()?.let { player.setEqGain(it - 1, v.asDouble() ?: 0.0) }
            key == "enhancedaudio" -> player.setEnhanced(v.asBool(false))
        }
    }

    // ------------------------------------------------------------------ frame loop

    fun tick() {
        gesture = false
        val now = SystemClock.uptimeMillis()
        for (w in ArrayList(windows)) if (!w.closed) w.tick(now)
        flush()
        frame++
    }

    // ------------------------------------------------------------------ layout, drawing, touch

    private class Place(val w: SkinWindow, val x: Float, val y: Float, val ww: Float, val hh: Float)

    private var places: List<Place> = emptyList()
    private var scale = 1f
    private var offX = 0f
    private var offY = 0f
    private var capture: Place? = null

    fun draw(c: Canvas, availW: Float, availH: Float) {
        val vis = windows.filter { !it.closed && it.winW > 1f && it.winH > 1f }
        if (vis.isEmpty() || availW <= 0f || availH <= 0f) {
            places = emptyList()
            return
        }
        val gap = 14f
        val portrait = availH >= availW
        val totalW: Float
        val totalH: Float
        if (portrait) {
            totalW = vis.maxOf { it.winW }
            totalH = vis.sumOf { it.winH.toDouble() }.toFloat() + gap * (vis.size - 1)
        } else {
            totalW = vis.sumOf { it.winW.toDouble() }.toFloat() + gap * (vis.size - 1)
            totalH = vis.maxOf { it.winH }
        }
        scale = min(availW / totalW, availH / totalH).coerceAtMost(2.5f)
        offX = (availW - totalW * scale) / 2f
        offY = (availH - totalH * scale) / 2f

        val list = ArrayList<Place>()
        var cursor = 0f
        for (w in vis) {
            val ww = w.winW
            val hh = w.winH
            if (portrait) {
                list.add(Place(w, (totalW - ww) / 2f, cursor, ww, hh))
                cursor += hh + gap
            } else {
                list.add(Place(w, cursor, (totalH - hh) / 2f, ww, hh))
                cursor += ww + gap
            }
        }
        places = list

        c.save()
        c.translate(offX, offY)
        c.scale(scale, scale)
        for (p in list) {
            c.save()
            c.translate(p.x, p.y)
            c.clipRect(0f, 0f, p.ww, p.hh)
            p.w.draw(c)
            c.restore()
        }
        c.restore()
    }

    fun pointerDown(px: Float, py: Float) {
        gesture = true
        val sx = (px - offX) / scale
        val sy = (py - offY) / scale
        val p = places.lastOrNull { sx >= it.x && sx < it.x + it.ww && sy >= it.y && sy < it.y + it.hh } ?: return
        if (p.w.pointerDown(sx - p.x, sy - p.y)) capture = p
        flush()
    }

    fun pointerMove(px: Float, py: Float) {
        val p = capture ?: return
        p.w.pointerMove((px - offX) / scale - p.x, (py - offY) / scale - p.y)
        flush()
    }

    fun pointerUp(px: Float, py: Float) {
        gesture = true
        val p = capture ?: return
        capture = null
        p.w.pointerUp((px - offX) / scale - p.x, (py - offY) / scale - p.y)
        flush()
    }

    // ---- single-window mode (home-screen widget and floating player): the main window fills the area

    private fun primary(): SkinWindow? =
        windows.firstOrNull { !it.closed && it.id.equals("mainview", true) && it.winW > 1f }
            ?: windows.firstOrNull { !it.closed && it.winW > 1f && it.winH > 1f }

    /** Width / height of the main window, for sizing floating windows and widgets. */
    fun primaryAspect(): Float = primary()?.let { it.winW / it.winH } ?: 1f

    private fun fit(p: SkinWindow, w: Float, h: Float): FloatArray {
        val s = min(w / p.winW, h / p.winH)
        return floatArrayOf(s, (w - p.winW * s) / 2f, (h - p.winH * s) / 2f)
    }

    fun drawPrimary(c: Canvas, w: Float, h: Float) {
        val p = primary() ?: return
        val f = fit(p, w, h)
        c.save()
        c.translate(f[1], f[2])
        c.scale(f[0], f[0])
        p.draw(c)
        c.restore()
    }

    private var primCapture: SkinWindow? = null

    /** Returns true when the touch landed on a skin control (false: the caller may treat it as a window drag). */
    fun primaryDown(x: Float, y: Float, w: Float, h: Float): Boolean {
        gesture = true
        val p = primary() ?: return false
        val f = fit(p, w, h)
        val hit = p.pointerDown((x - f[1]) / f[0], (y - f[2]) / f[0])
        if (hit) primCapture = p
        flush()
        return hit
    }

    fun primaryMove(x: Float, y: Float, w: Float, h: Float) {
        val p = primCapture ?: return
        val f = fit(p, w, h)
        p.pointerMove((x - f[1]) / f[0], (y - f[2]) / f[0])
        flush()
    }

    fun primaryUp(x: Float, y: Float, w: Float, h: Float) {
        gesture = true
        val p = primCapture ?: return
        primCapture = null
        val f = fit(p, w, h)
        p.pointerUp((x - f[1]) / f[0], (y - f[2]) / f[0])
        flush()
    }

    /** Widget tap: fx, fy are fractions (0..1) of the widget area. */
    fun tapPrimary(fx: Float, fy: Float, w: Float, h: Float) {
        val p = primary() ?: return
        p.draw(Canvas(android.graphics.Bitmap.createBitmap(1, 1, android.graphics.Bitmap.Config.ARGB_8888))) // builds the hit list
        primaryDown(fx * w, fy * h, w, h)
        primaryUp(fx * w, fy * h, w, h)
        tick()
    }

    /** Brings bindings up to date before a widget snapshot. */
    fun syncNow() {
        for (w in ArrayList(windows)) if (!w.closed) w.syncNow()
        flush()
    }

    fun pointerCancel() {
        val p = capture ?: return
        capture = null
        p.w.pointerCancel()
    }
}
