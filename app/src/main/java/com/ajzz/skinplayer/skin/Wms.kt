package com.ajzz.skinplayer.skin

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader

/** One XML element of a .wms skin definition. Tag and attribute names are lower-cased. */
class WmsNode(val tag: String, val attrs: MutableMap<String, String>) {
    val children = ArrayList<WmsNode>()
    var text = ""
    fun attr(name: String): String? = attrs[name.lowercase()]
}

object WmsParser {

    fun decode(b: ByteArray): String {
        if (b.size >= 2 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte())
            return String(b, 2, b.size - 2, Charsets.UTF_16LE)
        if (b.size >= 2 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte())
            return String(b, 2, b.size - 2, Charsets.UTF_16BE)
        if (b.size >= 3 && b[0] == 0xEF.toByte() && b[1] == 0xBB.toByte() && b[2] == 0xBF.toByte())
            return String(b, 3, b.size - 3, Charsets.UTF_8)
        val utf8 = String(b, Charsets.UTF_8)
        return if (utf8.contains('\uFFFD')) String(b, Charsets.ISO_8859_1) else utf8
    }

    /**
     * WMS files are "XML-ish": bare ampersands and '<' inside attribute values are common
     * (e.g. onclick="jscript:if (a<b) ..."), so the text is repaired before parsing.
     * If the file is still malformed, whatever tree was built so far is returned.
     */
    fun parse(bytes: ByteArray): WmsNode? {
        var s = decode(bytes)
        s = s.replace(Regex("<\\?xml[^>]*\\?>"), "")
        s = s.replace(Regex("&(?!(amp|lt|gt|quot|apos|#[0-9]+|#x[0-9a-fA-F]+);)"), "&amp;")
        s = Regex("=\\s*\"([^\"]*)\"").replace(s) { m ->
            "=\"" + m.groupValues[1].replace("<", "&lt;") + "\""
        }

        val p = Xml.newPullParser()
        p.setInput(StringReader(s))
        val stack = ArrayList<WmsNode>()
        var root: WmsNode? = null
        try {
            var ev = p.eventType
            while (ev != XmlPullParser.END_DOCUMENT) {
                when (ev) {
                    XmlPullParser.START_TAG -> {
                        val attrs = LinkedHashMap<String, String>()
                        for (i in 0 until p.attributeCount) {
                            attrs[p.getAttributeName(i).lowercase()] = p.getAttributeValue(i)
                        }
                        val n = WmsNode((p.name ?: "").lowercase(), attrs)
                        if (stack.isEmpty()) {
                            if (root == null) root = n
                        } else {
                            stack.last().children.add(n)
                        }
                        stack.add(n)
                    }
                    XmlPullParser.END_TAG -> if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                    XmlPullParser.TEXT -> if (stack.isNotEmpty()) stack.last().text += (p.text ?: "")
                }
                ev = p.next()
            }
        } catch (e: Exception) {
            // keep the partial tree
        }
        return root
    }
}

object Colors {
    /** Parses "#RRGGBB", "0xRRGGBB" and a few names into an opaque ARGB int. */
    fun parse(s: String?): Int? {
        val t = s?.trim()?.lowercase() ?: return null
        if (t.isEmpty()) return null
        val hex = when {
            t.startsWith("#") -> t.substring(1)
            t.startsWith("0x") -> t.substring(2)
            else -> null
        }
        if (hex != null) {
            val v = hex.toLongOrNull(16) ?: return null
            return (0xFF000000L or (v and 0xFFFFFFL)).toInt()
        }
        return when (t) {
            "black" -> 0xFF000000.toInt()
            "white" -> 0xFFFFFFFF.toInt()
            "red" -> 0xFFFF0000.toInt()
            "green" -> 0xFF00FF00.toInt()
            "blue" -> 0xFF0000FF.toInt()
            "yellow" -> 0xFFFFFF00.toInt()
            "gray", "grey" -> 0xFF808080.toInt()
            else -> null
        }
    }
}

internal fun Any?.asDouble(): Double? = when (this) {
    is Number -> toDouble().takeIf { !it.isNaN() }
    is CharSequence -> toString().trim().removeSuffix("%").toDoubleOrNull()
    is Boolean -> if (this) 1.0 else 0.0
    else -> null
}

internal fun Any?.asBool(def: Boolean): Boolean = when (this) {
    is Boolean -> this
    is Number -> toDouble() != 0.0
    is CharSequence -> when (toString().trim().lowercase()) {
        "true", "1", "-1" -> true
        "false", "0" -> false
        else -> def
    }
    else -> def
}
