package com.ajzz.skinplayer.skin

import org.mozilla.javascript.BaseFunction
import org.mozilla.javascript.Context
import org.mozilla.javascript.Scriptable
import org.mozilla.javascript.ScriptableObject
import org.mozilla.javascript.Undefined

/**
 * A scriptable object whose properties are served by Kotlin lambdas. Property names are matched
 * case-insensitively (skins are written against COM objects, which are not case-sensitive).
 * Return Scriptable.NOT_FOUND from [getter] for unknown names.
 */
class JsObj(
    private val getter: (String) -> Any? = { Scriptable.NOT_FOUND },
    private val setter: (String, Any?) -> Boolean = { _, _ -> false },
    private val fns: Map<String, (Array<Any?>) -> Any?> = emptyMap(),
) : ScriptableObject() {

    override fun getClassName(): String = "Object"

    override fun get(name: String?, start: Scriptable?): Any? {
        val key = (name ?: "").lowercase()
        fns[key]?.let { return Fn(it) }
        val v = getter(key)
        return if (v === Scriptable.NOT_FOUND) super.get(name, start) else v
    }

    override fun has(name: String?, start: Scriptable?): Boolean {
        val key = (name ?: "").lowercase()
        return fns.containsKey(key) || getter(key) !== Scriptable.NOT_FOUND || super.has(name, start)
    }

    override fun put(name: String?, start: Scriptable?, value: Any?) {
        if (!setter((name ?: "").lowercase(), value)) super.put(name, start, value)
    }

    private class Fn(private val f: (Array<Any?>) -> Any?) : BaseFunction() {
        override fun call(cx: Context?, scope: Scriptable?, thisObj: Scriptable?, args: Array<Any?>): Any? =
            f(args) ?: Undefined.instance
    }
}

/** Converts a value coming out of Rhino into a plain Kotlin value (Double, Boolean, String or null). */
internal fun jsIn(v: Any?): Any? = when {
    v == null || v === Undefined.instance || v === Scriptable.NOT_FOUND -> null
    v is Number -> v.toDouble()
    v is Boolean -> v
    v is CharSequence -> v.toString()
    else -> Context.toString(v)
}
