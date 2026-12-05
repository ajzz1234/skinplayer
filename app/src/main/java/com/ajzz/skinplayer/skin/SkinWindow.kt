package com.ajzz.skinplayer.skin

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.util.Log
import com.ajzz.skinplayer.player.PlayerController
import org.mozilla.javascript.Context
import org.mozilla.javascript.RhinoException
import org.mozilla.javascript.Script
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val MAGENTA = 0xFFFF00FF.toInt()

internal fun fn(f: (Array<Any?>) -> Any?): (Array<Any?>) -> Any? = f
internal fun jsStr(a: Array<Any?>, i: Int): String = a.getOrNull(i)?.let { Context.toString(it) } ?: ""
internal fun jsNum(a: Array<Any?>, i: Int): Double = a.getOrNull(i).asDouble() ?: 0.0

internal inline fun <T> rhino(block: (Context) -> T): T {
    val cx = Context.enter()
    try {
        cx.optimizationLevel = -1 // interpreted mode: required on Android
        return block(cx)
    } finally {
        Context.exit()
    }
}

/** One open window (<view>) of a skin: its element tree, script scope, animations, drawing and touch handling. */
class SkinWindow(
    private val host: SkinRuntime,
    private val pkg: SkinPackage,
    private val player: PlayerController,
    private val node: WmsNode,
) {
    val id: String = node.attr("id") ?: ""
    lateinit var root: SkinElement
        private set
    var closed = false
        private set

    private val all = ArrayList<SkinElement>()
    private lateinit var scope: ScriptableObject
    private val hscopes = HashMap<SkinElement, JsObj>()
    private val inlineScripts = ArrayList<String>()

    private class Binding(val el: SkinElement, val key: String, val kind: String, val expr: String) {
        var script: Script? = null
        var dead = false
    }

    private class Tween(val el: SkinElement, val key: String, val from: Double, val to: Double, val t0: Long, val dur: Long, val end: String?)
    private class Item(val el: SkinElement, val x: Float, val y: Float, val w: Float, val h: Float, val owner: SkinElement?)
    private class PH(val key: String, val code: String) {
        var last: Any? = null
    }

    private val bindings = ArrayList<Binding>()
    private val tweens = ArrayList<Tween>()
    private val items = ArrayList<Item>()
    private val evq = ArrayDeque<Pair<SkinElement, String>>()
    private val playerHandlers = ArrayList<PH>()
    private val lastTimer = HashMap<SkinElement, Long>()
    private var lastBind = 0L

    // ------------------------------------------------------------------ size helpers

    private fun str(el: SkinElement, k: String): String? = (el.props[k] as? String)?.takeIf { it.isNotBlank() }
    private fun numF(v: Any?): Float = (v.asDouble() ?: 0.0).toFloat()

    private fun size(path: String?): FloatArray? = pkg.imageSize(path)?.let { floatArrayOf(it[0].toFloat(), it[1].toFloat()) }

    private fun natural(el: SkinElement): FloatArray {
        val s = when (el.kind) {
            Kind.BUTTON -> size(str(el, "image")) ?: size(str(el, "hoverimage")) ?: size(str(el, "downimage"))
            Kind.BUTTONGROUP -> size(str(el, "image")) ?: size(str(el, "mappingimage"))
            Kind.CUSTOMSLIDER -> size(str(el, "positionimage")) ?: size(str(el, "image"))
            else -> size(str(el, "backgroundimage"))
        }
        return s ?: floatArrayOf(0f, 0f)
    }

    val winW: Float get() = root.props["width"].asDouble()?.toFloat() ?: natural(root)[0]
    val winH: Float get() = root.props["height"].asDouble()?.toFloat() ?: natural(root)[1]

    private fun dimOf(v: Any?, parent: Float): Float? {
        if (v is Number) return v.toFloat()
        if (v is String) {
            val t = v.trim()
            if (t.endsWith("%")) return t.dropLast(1).toFloatOrNull()?.let { it / 100f * parent }
            return t.toFloatOrNull()
        }
        return null
    }

    /** The skin's transparency colour for an element (declared on it or an ancestor), else the standard magenta. */
    private fun keyOf(el: SkinElement): Int? {
        var e: SkinElement? = el
        while (e != null) {
            Colors.parse(e.props["transparencycolor"] as? String)?.let { return it }
            e = e.parent
        }
        return MAGENTA
    }

    // ------------------------------------------------------------------ loading

    fun load() {
        root = build(node, null)
        for (el in all) {
            val nat = natural(el)
            el.designW = dimOf(el.props["width"], 0f) ?: nat[0]
            el.designH = dimOf(el.props["height"], 0f) ?: nat[1]
        }
        for (el in all) el.js = elementJs(el, true)
        initScope()
        val sf = node.attr("scriptfile")
        if (sf != null) pkg.text(sf)?.let { run(it, scope, sf) }
        for (code in inlineScripts) run(code, scope, "inline")
        evalLoadAttrs()
        for (el in all) {
            val nat = natural(el)
            el.designW = dimOf(el.props["width"], 0f) ?: nat[0]
            el.designH = dimOf(el.props["height"], 0f) ?: nat[1]
        }
        collectBindings()
        refreshBindings()
        for (h in playerHandlers) h.last = sig(h.key)
        fire(root, "onload")
        pump()
        refreshBindings()
        fire(root, "onresize")
        pump()
    }

    /** Re-evaluates bindings immediately (used before taking a widget snapshot). */
    fun syncNow() {
        refreshBindings()
        pump()
    }

    fun close() {
        if (closed) return
        fire(root, "onclose")
        pump()
        closed = true
    }

    private fun build(n: WmsNode, parent: SkinElement?): SkinElement {
        val el = SkinElement(n, parent)
        all.add(el)
        for (c in n.children) {
            when (c.tag) {
                "script" -> if (c.text.isNotBlank()) inlineScripts.add(c.text)
                "player" -> collectPlayer(c)
                "events", "param", "theme" -> {}
                else -> el.children.add(build(c, el))
            }
        }
        return el
    }

    private fun collectPlayer(n: WmsNode) {
        for ((k, v) in n.attrs) {
            when {
                k.endsWith("_onchange") -> playerHandlers.add(PH(k.removeSuffix("_onchange"), v))
                k == "modechange" -> playerHandlers.add(PH("mode", v))
                k == "playstatechange" -> playerHandlers.add(PH("playstate", v))
            }
        }
        for (c in n.children) collectPlayer(c)
    }

    private fun initScope() {
        rhino { cx ->
            val sc = cx.initStandardObjects()
            scope = sc
            ScriptableObject.putProperty(sc, "view", root.js)
            for ((k, v) in host.globals()) ScriptableObject.putProperty(sc, k, v)
            for (el in all) {
                if (el !== root && el.id.isNotEmpty()) ScriptableObject.putProperty(sc, el.id, el.js)
            }
        }
    }

    private fun evalLoadAttrs() {
        for (el in all) {
            for ((k, v) in el.node.attrs) {
                if (k.startsWith("on") || k.contains("_on")) continue
                val t = v.trim()
                if (!t.lowercase().startsWith("jscript:")) continue
                val r = run(t.substring(8), scope, "${el.id}.$k")
                val nv = jsIn(r)
                if (nv != null) el.props[k] = nv
            }
        }
    }

    // ------------------------------------------------------------------ scripting

    private fun run(code: String, sc: Scriptable, name: String): Any? {
        return try {
            rhino { cx -> cx.evaluateString(sc, code, name, 1, null) }
        } catch (e: Exception) {
            val msg = "$id/$name: ${e.message}"
            host.log(msg)
            Log.w("SkinWindow", msg)
            null
        }
    }

    private fun handlerCode(raw: String): String {
        val t = raw.trim()
        val l = t.lowercase()
        return when {
            l.startsWith("jscript:") -> t.substring(8)
            l.startsWith("wmpprop:") -> t.substring(8)
            else -> t
        }
    }

    private fun hs(el: SkinElement): JsObj = hscopes.getOrPut(el) {
        elementJs(el, false).also { it.parentScope = scope }
    }

    private fun fire(el: SkinElement, event: String) {
        val raw = el.props[event] as? String ?: return
        if (raw.isBlank()) return
        run(handlerCode(raw), hs(el), "${el.id}.$event")
    }

    fun pump() {
        var n = 0
        while (evq.isNotEmpty() && n++ < 300) {
            val (el, ev) = evq.removeFirst()
            fire(el, ev)
        }
    }

    private val bindPrefixes = listOf("wmpprop:", "wmpenabled:", "wmpdisabled:")
    private val availableRe = Regex("^player\\.controls\\.(\\w+)$", RegexOption.IGNORE_CASE)

    private fun collectBindings() {
        for (el in all) {
            for ((k, v) in el.node.attrs) {
                if (k.startsWith("on") || k.contains("_on")) continue
                val t = v.trim()
                val low = t.lowercase()
                val kind = bindPrefixes.firstOrNull { low.startsWith(it) } ?: continue
                bindings.add(Binding(el, k, kind, t.substring(kind.length).trim()))
            }
        }
    }

    private fun refreshBindings() {
        if (bindings.isEmpty()) return
        rhino { cx ->
            for (b in bindings) {
                if (b.el.dragging && b.key == "value") continue
                try {
                    if (b.script == null) {
                        val src = if (b.kind != "wmpprop:") {
                            availableRe.matchEntire(b.expr)?.let { "player.controls.isAvailable('${it.groupValues[1]}')" } ?: b.expr
                        } else b.expr
                        b.script = cx.compileString(src, "binding", 1, null)
                    }
                    val r = b.script!!.exec(cx, scope)
                    when (b.kind) {
                        "wmpdisabled:" -> b.el.props[b.key] = !Context.toBoolean(r)
                        "wmpenabled:" -> b.el.props[b.key] = Context.toBoolean(r)
                        else -> jsIn(r)?.let { b.el.props[b.key] = it }
                    }
                } catch (e: RhinoException) {
                    b.dead = true
                }
            }
        }
        bindings.removeAll { it.dead }
    }

    private val numericKeys = setOf("left", "top", "width", "height", "alphablend", "zindex", "min", "max", "timerinterval", "value", "bordersize")
    private val boolKeys = setOf("visible", "enabled", "down")

    private fun jsOut(k: String, v: Any?): Any? = when {
        v is String && k in numericKeys -> v.trim().toDoubleOrNull() ?: v
        v is String && k in boolKeys -> v.trim().equals("true", true)
        v is Int -> v.toDouble()
        v is Float -> v.toDouble()
        else -> v
    }

    private fun sameVal(a: Any?, b: Any?): Boolean {
        val x = a.asDouble()
        val y = b.asDouble()
        return if (x != null && y != null) x == y else a?.toString() == b?.toString()
    }

    private fun elementJs(el: SkinElement, lenient: Boolean): JsObj {
        val isRoot = el.parent == null
        val fns = HashMap<String, (Array<Any?>) -> Any?>()
        fns["moveto"] = fn { a ->
            tween(el, "left", jsNum(a, 0), jsNum(a, 2), null)
            tween(el, "top", jsNum(a, 1), jsNum(a, 2), "onendmove")
            null
        }
        fns["alphablendto"] = fn { a -> tween(el, "alphablend", jsNum(a, 0), jsNum(a, 1), "onendalphablend"); null }
        for (n in listOf(
            "setfocus", "setcolumnresizemode", "appenditem", "deleteitem", "size", "beginmove", "endmove",
            "bringtofront", "sendtoback", "returntomediacenter", "minimize", "maximize", "restore", "fullscreen",
            "clear", "settitle", "movetocolumn", "setcolumnwidth", "sortby", "showitem", "selectall"
        )) fns[n] = fn { _ -> null }
        fns["close"] = fn { _ -> if (isRoot) host.requestClose(this); null }

        return JsObj(
            getter = { k ->
                when (k) {
                    "id" -> el.id
                    "tagname" -> el.tag
                    "width" -> if (isRoot) winW.toDouble() else (if (el.lastW > 0f) el.lastW else natural(el)[0]).toDouble()
                    "height" -> if (isRoot) winH.toDouble() else (if (el.lastH > 0f) el.lastH else natural(el)[1]).toDouble()
                    "left" -> if (!isRoot && alignsH(el)) el.lastL.toDouble() else numF(el.props[k]).toDouble()
                    "top" -> if (!isRoot && alignsV(el)) el.lastT.toDouble() else numF(el.props[k]).toDouble()
                    "visible", "enabled" -> el.props[k].asBool(true)
                    "down", "sticky" -> el.props[k].asBool(false)
                    "alphablend" -> el.props[k].asDouble() ?: 255.0
                    "value" -> if (el.kind == Kind.TEXT) (el.props[k] ?: "") else (el.props[k].asDouble() ?: 0.0)
                    "textwidth" -> measure(el).toDouble()
                    "minwidth", "minheight" -> el.props[k].asDouble() ?: 0.0
                    else -> if (el.tag == "equalizersettings" && host.eqGet(k) != null) host.eqGet(k) else when {
                        el.props.containsKey(k) -> jsOut(k, el.props[k])
                        lenient && el.kind == Kind.OTHER -> 0.0
                        else -> Scriptable.NOT_FOUND
                    }
                }
            },
            setter = { k, v ->
                if (k == "value" && el.dragging) {
                    true
                } else {
                    val nv = jsIn(v)
                    val old = el.props[k]
                    el.props[k] = nv
                    if (el.tag == "equalizersettings") host.eqSet(k, nv)
                    if (k.contains("image")) el.anims.clear()
                    if (el.props.containsKey(k + "_onchange") && !sameVal(old, nv)) evq.add(el to (k + "_onchange"))
                    true
                }
            },
            fns = fns,
        )
    }

    private fun alignsH(el: SkinElement): Boolean = (el.props["horizontalalignment"] as? String)?.lowercase() in setOf("right", "center", "stretch")
    private fun alignsV(el: SkinElement): Boolean = (el.props["verticalalignment"] as? String)?.lowercase() in setOf("bottom", "center", "stretch")

    // ------------------------------------------------------------------ animation + timers

    private fun tween(el: SkinElement, key: String, to: Double, ms: Double, end: String?) {
        tweens.removeAll { it.el === el && it.key == key }
        if (ms <= 0.0) {
            el.props[key] = to
            if (end != null) evq.add(el to end)
            return
        }
        val from = el.props[key].asDouble() ?: if (key == "alphablend") 255.0 else 0.0
        tweens.add(Tween(el, key, from, to, SystemClock.uptimeMillis(), ms.toLong(), end))
    }

    private fun sig(key: String): Any? = when (key) {
        "playstate" -> player.playState
        "openstate" -> player.openState
        "status" -> player.statusText
        "currentplaylist", "playlist" -> player.queueVersion
        "currentmedia", "name" -> player.sourceUrl
        "currentposition" -> (player.positionSec * 4).toLong()
        "volume" -> player.volumePct
        "mute" -> player.muted
        "mode" -> "${player.getMode("shuffle")}/${player.getMode("loop")}"
        else -> null
    }

    fun tick(now: Long) {
        pump()

        val iter = tweens.iterator()
        val ended = ArrayList<Pair<SkinElement, String>>()
        while (iter.hasNext()) {
            val t = iter.next()
            val p = ((now - t.t0).toDouble() / max(1L, t.dur)).coerceIn(0.0, 1.0)
            t.el.props[t.key] = t.from + (t.to - t.from) * p
            if (p >= 1.0) {
                iter.remove()
                if (t.end != null) ended.add(t.el to t.end)
            }
        }
        evq.addAll(ended)

        for (el in all) {
            val iv = el.props["timerinterval"].asDouble() ?: 0.0
            if (iv <= 0.0 || el.props["ontimer"] == null) {
                lastTimer.remove(el)
                continue
            }
            val last = lastTimer.getOrPut(el) { now }
            if (now - last >= iv) {
                lastTimer[el] = now
                fire(el, "ontimer")
            }
        }

        for (h in playerHandlers) {
            val cur = sig(h.key)
            if (cur != h.last) {
                h.last = cur
                run(handlerCode(h.code), scope, "player.${h.key}")
            }
        }

        if (now - lastBind >= 100) {
            lastBind = now
            refreshBindings()
        }
        pump()
    }

    // ------------------------------------------------------------------ drawing

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fillPaint = Paint()
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dstIn = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val rectF = RectF()
    private val srcR = Rect()
    private val shaders = HashMap<Bitmap, BitmapShader>()
    private val masks = HashMap<SkinElement, Bitmap?>()
    private val offs = HashMap<SkinElement, Bitmap>()

    fun draw(c: Canvas) {
        items.clear()
        walk(c, root, 0f, 0f, winW, winH, 1f, true)
    }

    private fun zOf(el: SkinElement): Double = el.props["zindex"].asDouble() ?: 0.0

    private fun walk(c: Canvas, el: SkinElement, ox: Float, oy: Float, pw: Float, ph: Float, alpha: Float, vis: Boolean) {
        val isRoot = el.parent == null
        var x = 0f
        var y = 0f
        var w: Float
        var h: Float
        if (isRoot) {
            w = pw
            h = ph
        } else {
            val nat = natural(el)
            val l = numF(el.props["left"])
            val t = numF(el.props["top"])
            w = dimOf(el.props["width"], pw) ?: nat[0]
            h = dimOf(el.props["height"], ph) ?: nat[1]
            val p = el.parent!!
            val dw = pw - p.designW
            val dh = ph - p.designH
            when ((el.props["horizontalalignment"] as? String)?.lowercase()) {
                "right" -> x = l + dw
                "center" -> x = (pw - w) / 2f + l
                "stretch" -> { x = l; w += dw }
                else -> x = l
            }
            when ((el.props["verticalalignment"] as? String)?.lowercase()) {
                "bottom" -> y = t + dh
                "center" -> y = (ph - h) / 2f + t
                "stretch" -> { y = t; h += dh }
                else -> y = t
            }
            el.lastL = x
            el.lastT = y
        }
        el.lastW = w
        el.lastH = h

        val a = (alpha * ((el.props["alphablend"].asDouble() ?: 255.0).toFloat() / 255f)).coerceIn(0f, 1f)
        val shown = vis && el.props["visible"].asBool(true) && el.kind != Kind.VIDEO
        val ax = ox + x
        val ay = oy + y
        val key = keyOf(el)

        if (shown && a > 0f) {
            when (el.kind) {
                Kind.BUTTON -> drawButton(c, el, ax, ay, w, h, a, key)
                Kind.BUTTONGROUP -> drawGroup(c, el, ax, ay, w, h, a, key)
                Kind.SLIDER -> drawSlider(c, el, ax, ay, w, h, a, key)
                Kind.CUSTOMSLIDER -> drawCustomSlider(c, el, ax, ay, w, h, a, key)
                Kind.TEXT -> drawText(c, el, ax, ay, w, h, a)
                Kind.EFFECTS -> drawEffects(c, ax, ay, w, h, a)
                Kind.LIST -> drawList(c, el, ax, ay, w, h, a)
                else -> drawBackground(c, el, ax, ay, w, h, a, key)
            }
            if (!isInteractiveHidden(el)) registerHit(el, ax, ay, w, h)
        }

        if (el.kind == Kind.BUTTONGROUP) return
        val kids = if (el.children.size > 1) el.children.sortedBy { zOf(it) } else el.children
        for (k in kids) walk(c, k, ax, ay, w, h, a, shown)
    }

    private fun isInteractiveHidden(el: SkinElement): Boolean =
        el.props["passthrough"].asBool(false) || !el.props["enabled"].asBool(true)

    private val interactiveAttrs = listOf("onclick", "onmousedown", "onmouseup", "onmouseover", "onmouseout", "onmousemove")

    private fun registerHit(el: SkinElement, ax: Float, ay: Float, w: Float, h: Float) {
        when (el.kind) {
            Kind.BUTTON, Kind.SLIDER, Kind.CUSTOMSLIDER, Kind.LIST -> items.add(Item(el, ax, ay, w, h, null))
            Kind.BUTTONGROUP -> for (ch in el.children) {
                if (ch.kind == Kind.BUTTONELEMENT && ch.props["enabled"].asBool(true)) items.add(Item(ch, ax, ay, w, h, el))
            }
            Kind.SUBVIEW, Kind.TEXT, Kind.VIEW -> if (interactiveAttrs.any { el.props[it] != null }) items.add(Item(el, ax, ay, w, h, null))
            else -> {}
        }
    }

    private fun blit(c: Canvas, b: Bitmap, x: Float, y: Float, w: Float, h: Float, a: Float) {
        paint.alpha = (a * 255).roundToInt()
        rectF.set(x, y, x + w, y + h)
        c.drawBitmap(b, null, rectF, paint)
    }

    private fun animFrame(el: SkinElement, path: String, key: Int?): Bitmap? {
        var st = el.anims[path]
        if (st == null) {
            val d = pkg.newAnimation(path) ?: return null
            st = AnimState(path, d)
            el.anims[path] = st
            d.start()
        }
        val d = st.drawable
        val iw = d.intrinsicWidth
        val ih = d.intrinsicHeight
        if (iw <= 0 || ih <= 0) return null
        var bmp = st.bmp
        if (bmp == null) {
            bmp = Bitmap.createBitmap(iw, ih, Bitmap.Config.ARGB_8888)
            st.bmp = bmp
        }
        bmp!!.eraseColor(0)
        d.setBounds(0, 0, iw, ih)
        d.draw(Canvas(bmp))
        if (key != null) pkg.applyColorKey(bmp, key)
        return bmp
    }

    private fun imageBitmap(el: SkinElement, path: String?, key: Int?): Bitmap? {
        if (path.isNullOrBlank()) return null
        return if (pkg.isAnimated(path)) animFrame(el, path, key) else pkg.bitmap(path, key)
    }

    private fun drawImage(c: Canvas, el: SkinElement, path: String?, key: Int?, x: Float, y: Float, w: Float, h: Float, a: Float) {
        val b = imageBitmap(el, path, key) ?: return
        val dw = if (w > 0f) w else b.width.toFloat()
        val dh = if (h > 0f) h else b.height.toFloat()
        blit(c, b, x, y, dw, dh, a)
    }

    private fun drawBackground(c: Canvas, el: SkinElement, x: Float, y: Float, w: Float, h: Float, a: Float, key: Int?) {
        Colors.parse(el.props["backgroundcolor"] as? String)?.let {
            fillPaint.shader = null
            fillPaint.color = it
            fillPaint.alpha = (a * 255).roundToInt()
            c.drawRect(x, y, x + w, y + h, fillPaint)
        }
        val bg = str(el, "backgroundimage") ?: return
        if (el.props["backgroundtiled"].asBool(false) && !pkg.isAnimated(bg)) {
            val b = pkg.bitmap(bg, key) ?: return
            if (w <= 0f || h <= 0f) return
            val sh = shaders.getOrPut(b) { BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT) }
            fillPaint.shader = sh
            fillPaint.alpha = (a * 255).roundToInt()
            c.save()
            c.translate(x, y)
            c.drawRect(0f, 0f, w, h, fillPaint)
            c.restore()
            fillPaint.shader = null
        } else {
            drawImage(c, el, bg, key, x, y, w, h, a)
        }
    }

    private fun pick(src: SkinElement, st: SkinElement): String? {
        fun p(k: String): String? = str(src, k) ?: str(st, k)
        val down = st.props["down"].asBool(false)
        return when {
            !st.props["enabled"].asBool(true) -> p("disabledimage") ?: p("image")
            st.state == 2 -> p("downimage") ?: p("image")
            st.state == 1 -> if (down) (p("hoverdownimage") ?: p("downimage")) else (p("hoverimage") ?: p("image"))
            down -> p("downimage") ?: p("image")
            else -> p("image")
        }
    }

    private fun drawButton(c: Canvas, el: SkinElement, x: Float, y: Float, w: Float, h: Float, a: Float, key: Int?) {
        drawBackground(c, el, x, y, w, h, a, key)
        drawImage(c, el, pick(el, el), key, x, y, w, h, a)
    }

    private fun maskOf(group: SkinElement, child: SkinElement): Bitmap? = masks.getOrPut(child) {
        val map = pkg.bitmap(str(group, "mappingimage"), null) ?: return@getOrPut null
        val color = Colors.parse(child.props["mappingcolor"] as? String) ?: return@getOrPut null
        val wd = map.width
        val ht = map.height
        val px = IntArray(wd * ht)
        map.getPixels(px, 0, wd, 0, 0, wd, ht)
        val rgb = color and 0xFFFFFF
        for (i in px.indices) px[i] = if (Color.alpha(px[i]) > 0 && (px[i] and 0xFFFFFF) == rgb) -1 else 0
        Bitmap.createBitmap(px, wd, ht, Bitmap.Config.ARGB_8888)
    }

    private fun drawGroup(c: Canvas, el: SkinElement, x: Float, y: Float, w: Float, h: Float, a: Float, key: Int?) {
        drawImage(c, el, str(el, "image"), key, x, y, w, h, a)
        val base = str(el, "image")
        for (ch in el.children) {
            if (ch.kind != Kind.BUTTONELEMENT) continue
            val sticky = ch.props["sticky"].asBool(false) && ch.props["down"].asBool(false)
            if (ch.state == 0 && !sticky) continue
            val path = pick(el, ch) ?: continue
            if (path == base) continue
            val mask = maskOf(el, ch) ?: continue
            val src = imageBitmap(ch, path, key) ?: continue
            var off = offs[ch]
            if (off == null || off.width != mask.width || off.height != mask.height) {
                off = Bitmap.createBitmap(mask.width, mask.height, Bitmap.Config.ARGB_8888)
                offs[ch] = off
            }
            off!!.eraseColor(0)
            val oc = Canvas(off)
            srcR.set(0, 0, off.width, off.height)
            oc.drawBitmap(src, null, srcR, paint)
            oc.drawBitmap(mask, 0f, 0f, dstIn)
            blit(c, off, x, y, w, h, a)
        }
    }

    private fun sliderRange(el: SkinElement): Pair<Double, Double> =
        Pair(el.props["min"].asDouble() ?: 0.0, el.props["max"].asDouble() ?: 100.0)

    private fun fraction(el: SkinElement): Float {
        val (lo, hi) = sliderRange(el)
        if (hi <= lo) return 0f
        val v = el.props["value"].asDouble() ?: lo
        return ((v - lo) / (hi - lo)).coerceIn(0.0, 1.0).toFloat()
    }

    private fun drawSlider(c: Canvas, el: SkinElement, x: Float, y: Float, w: Float, h: Float, a: Float, key: Int?) {
        drawBackground(c, el, x, y, w, h, a, key)
        val thumbPath = when (el.state) {
            2 -> str(el, "thumbdownimage")
            1 -> str(el, "thumbhoverimage")
            else -> null
        } ?: str(el, "thumbimage") ?: return
        val tb = imageBitmap(el, thumbPath, key) ?: return
        val bs = numF(el.props["bordersize"])
        val f = fraction(el)
        val vertical = (el.props["direction"] as? String)?.lowercase() == "vertical"
        if (vertical) {
            val cy = y + bs + (1f - f) * (h - 2 * bs)
            blit(c, tb, x + (w - tb.width) / 2f, cy - tb.height / 2f, tb.width.toFloat(), tb.height.toFloat(), a)
        } else {
            val cx = x + bs + f * (w - 2 * bs)
            blit(c, tb, cx - tb.width / 2f, y + (h - tb.height) / 2f, tb.width.toFloat(), tb.height.toFloat(), a)
        }
    }

    private fun drawCustomSlider(c: Canvas, el: SkinElement, x: Float, y: Float, w: Float, h: Float, a: Float, key: Int?) {
        val strip = pkg.bitmap(str(el, "image"), key) ?: return
        val map = pkg.imageSize(str(el, "positionimage")) ?: return
        val fw = map[0]
        val fh = map[1]
        val horizontal = strip.width > fw
        val n = max(1, if (horizontal) strip.width / fw else strip.height / fh)
        val idx = (fraction(el) * (n - 1)).roundToInt().coerceIn(0, n - 1)
        if (horizontal) srcR.set(idx * fw, 0, idx * fw + fw, fh) else srcR.set(0, idx * fh, fw, idx * fh + fh)
        paint.alpha = (a * 255).roundToInt()
        rectF.set(x, y, x + w, y + h)
        c.drawBitmap(strip, srcR, rectF, paint)
    }

    private fun applyFont(el: SkinElement) {
        val px = (el.props["fontsize"].asDouble() ?: 10.0).toFloat() * 4f / 3f
        textPaint.textSize = px
        val st = ((el.props["fontstyle"] as? String) ?: "").lowercase()
        val fw = ((el.props["fontweight"] as? String) ?: "").lowercase()
        val bold = st.contains("bold") || fw.contains("bold")
        val italic = st.contains("italic")
        textPaint.typeface = Typeface.create(Typeface.SANS_SERIF, if (bold && italic) Typeface.BOLD_ITALIC else if (bold) Typeface.BOLD else if (italic) Typeface.ITALIC else Typeface.NORMAL)
    }

    private fun measure(el: SkinElement): Float {
        applyFont(el)
        return textPaint.measureText((el.props["value"] ?: "").toString())
    }

    private fun drawText(c: Canvas, el: SkinElement, x: Float, y: Float, w: Float, h: Float, a: Float) {
        drawBackground(c, el, x, y, w, h, a, null)
        val v = (el.props["value"] ?: "").toString()
        if (v.isEmpty() || w <= 0f || h <= 0f) return
        applyFont(el)
        textPaint.color = Colors.parse(el.props["foregroundcolor"] as? String) ?: Color.WHITE
        textPaint.alpha = (a * 255).roundToInt()
        val tw = textPaint.measureText(v)
        val fm = textPaint.fontMetrics
        val base = y + (h - (fm.descent - fm.ascent)) / 2f - fm.ascent
        c.save()
        c.clipRect(x, y, x + w, y + h)
        if (el.props["scrolling"].asBool(false) && tw > w) {
            val now = SystemClock.uptimeMillis()
            val delay = max(10.0, el.props["scrollingdelay"].asDouble() ?: 60.0)
            val amt = el.props["scrollingamount"].asDouble() ?: 2.0
            if (el.lastScrollMs == 0L) el.lastScrollMs = now
            el.scrollPos += (amt * ((now - el.lastScrollMs) / delay)).toFloat()
            el.lastScrollMs = now
            val span = tw + 30f
            if (el.scrollPos >= span) el.scrollPos %= span
            c.drawText(v, x - el.scrollPos, base, textPaint)
            c.drawText(v, x - el.scrollPos + span, base, textPaint)
        } else {
            val just = ((el.props["justification"] as? String) ?: "left").lowercase()
            val tx = when (just) {
                "center" -> x + (w - tw) / 2f
                "right" -> x + w - tw
                else -> x
            }
            c.drawText(v, tx, base, textPaint)
        }
        c.restore()
    }

    private fun drawEffects(c: Canvas, x: Float, y: Float, w: Float, h: Float, a: Float) {
        if (w <= 0f || h <= 0f) return
        fillPaint.shader = null
        fillPaint.color = Color.BLACK
        fillPaint.alpha = (a * 255).roundToInt()
        c.drawRect(x, y, x + w, y + h, fillPaint)
        val bars = 24
        val bw = w / bars
        val t = SystemClock.uptimeMillis() / 250.0
        val live = player.playState == 3
        for (i in 0 until bars) {
            val f = if (live) (0.25 + 0.75 * abs(sin(t + i * 0.7) * sin(t * 0.6 + i * 0.3))).toFloat() else 0.03f
            fillPaint.color = Color.HSVToColor(floatArrayOf(190f + i * 3f, 0.8f, 0.95f))
            fillPaint.alpha = (a * 255).roundToInt()
            c.drawRect(x + i * bw + 1f, y + h - h * f, x + (i + 1) * bw - 1f, y + h, fillPaint)
        }
    }

    private val rowH = 18f

    private fun drawList(c: Canvas, el: SkinElement, x: Float, y: Float, w: Float, h: Float, a: Float) {
        if (w <= 0f || h <= 0f) return
        fillPaint.shader = null
        fillPaint.color = Colors.parse(el.props["backgroundcolor"] as? String) ?: Color.BLACK
        fillPaint.alpha = (a * 255).roundToInt()
        c.drawRect(x, y, x + w, y + h, fillPaint)
        if (player.streaming) {
            textPaint.textSize = 12f * 4f / 3f
            textPaint.typeface = Typeface.SANS_SERIF
            textPaint.color = Colors.parse(el.props["foregroundcolor"] as? String) ?: Color.WHITE
            textPaint.alpha = (a * 255).roundToInt()
            c.save()
            c.clipRect(x, y, x + w, y + h)
            c.drawText("Streaming: " + player.nowTitle, x + 6f, y + 20f, textPaint)
            c.restore()
            return
        }
        val list = player.tracks
        val maxScroll = max(0f, list.size * rowH - h)
        el.listScroll = el.listScroll.coerceIn(0f, maxScroll)
        textPaint.textSize = 11f * 4f / 3f
        textPaint.typeface = Typeface.SANS_SERIF
        val fg = Colors.parse(el.props["foregroundcolor"] as? String) ?: Color.WHITE
        val playBg = Colors.parse(el.props["itemplayingbackgroundcolor"] as? String) ?: 0xFF1DA0FE.toInt()
        val playFg = Colors.parse(el.props["itemplayingcolor"] as? String) ?: Color.WHITE
        val cur = player.current
        c.save()
        c.clipRect(x, y, x + w, y + h)
        val first = (el.listScroll / rowH).toInt().coerceAtLeast(0)
        val fm = textPaint.fontMetrics
        var i = first
        while (i < list.size) {
            val ry = y + i * rowH - el.listScroll
            if (ry > y + h) break
            val t = list[i]
            val isCur = cur != null && t.uri == cur.uri
            if (isCur) {
                fillPaint.color = playBg
                fillPaint.alpha = (a * 255).roundToInt()
                c.drawRect(x, ry, x + w, ry + rowH, fillPaint)
            }
            textPaint.color = if (isCur) playFg else fg
            textPaint.alpha = (a * 255).roundToInt()
            val txt = (i + 1).toString() + "  " + t.title + if (t.artist.isNotEmpty()) " - " + t.artist else ""
            c.drawText(txt, x + 6f, ry + (rowH - (fm.descent - fm.ascent)) / 2f - fm.ascent, textPaint)
            i++
        }
        c.restore()
    }

    // ------------------------------------------------------------------ input

    private var pressed: Item? = null
    private var pressInside = false
    private var moved = false
    private var downX = 0f
    private var lastY = 0f

    private fun contains(i: Item, x: Float, y: Float): Boolean {
        if (x < i.x || x >= i.x + i.w || y < i.y || y >= i.y + i.h) return false
        if (i.owner != null) {
            val m = maskOf(i.owner, i.el) ?: return false
            val mx = ((x - i.x) / i.w * m.width).toInt().coerceIn(0, m.width - 1)
            val my = ((y - i.y) / i.h * m.height).toInt().coerceIn(0, m.height - 1)
            return Color.alpha(m.getPixel(mx, my)) > 0
        }
        if (i.el.kind == Kind.CUSTOMSLIDER) {
            val m = pkg.bitmap(str(i.el, "positionimage"), null) ?: return true
            val mx = ((x - i.x) / i.w * m.width).toInt().coerceIn(0, m.width - 1)
            val my = ((y - i.y) / i.h * m.height).toInt().coerceIn(0, m.height - 1)
            return Color.alpha(m.getPixel(mx, my)) > 0
        }
        return true
    }

    private fun setState(el: SkinElement, s: Int) {
        if (el.state != s) {
            el.state = s
            el.anims.clear()
        }
    }

    fun pointerDown(x: Float, y: Float): Boolean {
        val hit = items.lastOrNull { contains(it, x, y) } ?: return false
        pressed = hit
        pressInside = true
        moved = false
        downX = x
        lastY = y
        val el = hit.el
        setState(el, 2)
        fire(el, "onmouseover")
        fire(el, "onmousedown")
        if (el.kind == Kind.SLIDER || el.kind == Kind.CUSTOMSLIDER) {
            el.dragging = true
            slideTo(hit, x, y)
        }
        pump()
        return true
    }

    fun pointerMove(x: Float, y: Float) {
        val p = pressed ?: return
        val el = p.el
        if (abs(x - downX) > 8f || abs(y - lastY) > 8f) moved = true
        when (el.kind) {
            Kind.SLIDER, Kind.CUSTOMSLIDER -> slideTo(p, x, y)
            Kind.LIST -> {
                el.listScroll -= (y - lastY)
                lastY = y
            }
            else -> {
                val inside = contains(p, x, y)
                if (inside != pressInside) {
                    pressInside = inside
                    setState(el, if (inside) 2 else 0)
                    fire(el, if (inside) "onmouseover" else "onmouseout")
                }
            }
        }
        pump()
    }

    fun pointerUp(x: Float, y: Float) {
        val p = pressed ?: return
        pressed = null
        val el = p.el
        when (el.kind) {
            Kind.SLIDER, Kind.CUSTOMSLIDER -> {
                slideTo(p, x, y)
                el.dragging = false
                fire(el, "onmouseup")
            }
            Kind.LIST -> {
                if (!moved) {
                    val idx = ((y - p.y + el.listScroll) / rowH).toInt()
                    val list = player.tracks
                    if (idx in list.indices) player.setQueue(list, idx, autoplay = true)
                }
            }
            else -> {
                val inside = contains(p, x, y)
                if (inside) {
                    fire(el, "onmouseup")
                    click(el)
                }
            }
        }
        setState(el, 0)
        fire(el, "onmouseout")
        pump()
    }

    fun pointerCancel() {
        val p = pressed ?: return
        pressed = null
        p.el.dragging = false
        setState(p.el, 0)
    }

    private fun click(el: SkinElement) {
        if (el.props["sticky"].asBool(false)) el.props["down"] = !el.props["down"].asBool(false)
        val oc = el.props["onclick"] as? String
        if (!oc.isNullOrBlank()) fire(el, "onclick") else el.action?.let { playerAction(it) }
    }

    private fun playerAction(a: String) {
        when (a) {
            "play" -> player.play()
            "pause" -> player.pause()
            "stop" -> player.stop()
            "next" -> player.next()
            "previous" -> player.previous()
            "fastforward" -> player.seekBy(10.0)
            "fastreverse" -> player.seekBy(-10.0)
        }
    }

    private fun slideTo(i: Item, x: Float, y: Float) {
        val el = i.el
        val (lo, hi) = sliderRange(el)
        val frac: Float
        if (el.kind == Kind.CUSTOMSLIDER) {
            val m = pkg.bitmap(str(el, "positionimage"), null) ?: return
            val mx = ((x - i.x) / i.w * m.width).toInt().coerceIn(0, m.width - 1)
            val my = ((y - i.y) / i.h * m.height).toInt().coerceIn(0, m.height - 1)
            val px = m.getPixel(mx, my)
            if (Color.alpha(px) == 0) return
            frac = Color.red(px) / 255f
        } else {
            val bs = numF(el.props["bordersize"])
            val vertical = (el.props["direction"] as? String)?.lowercase() == "vertical"
            frac = if (vertical) 1f - ((y - i.y - bs) / max(1f, i.h - 2 * bs)).coerceIn(0f, 1f)
            else ((x - i.x - bs) / max(1f, i.w - 2 * bs)).coerceIn(0f, 1f)
        }
        val nv = lo + frac * (hi - lo)
        val old = el.props["value"]
        el.props["value"] = nv
        if (sameVal(old, nv)) return
        val raw = el.node.attr("value")?.trim()
        if (raw != null && raw.lowercase().startsWith("wmpprop:")) run(raw.substring(8).trim() + " = " + nv, scope, "assign")
        if (el.props.containsKey("value_onchange")) evq.add(el to "value_onchange")
        if (el.kind == Kind.CUSTOMSLIDER) fire(el, "onpositionchange")
    }
}
