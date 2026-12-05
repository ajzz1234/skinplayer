package com.ajzz.skinplayer.skin

import android.graphics.drawable.AnimatedImageDrawable

enum class Kind { VIEW, SUBVIEW, BUTTON, BUTTONGROUP, BUTTONELEMENT, SLIDER, CUSTOMSLIDER, TEXT, EFFECTS, VIDEO, LIST, OTHER }

/** Built-in transport buttons/elements and the player action they trigger by default. */
private val actionTags = mapOf(
    "prevbutton" to "previous", "prevelement" to "previous",
    "playbutton" to "play", "playelement" to "play",
    "pausebutton" to "pause", "pauseelement" to "pause",
    "stopbutton" to "stop", "stopelement" to "stop",
    "nextbutton" to "next", "nextelement" to "next",
    "rewbutton" to "fastreverse", "rewelement" to "fastreverse",
    "ffbutton" to "fastforward", "ffelement" to "fastforward",
)

class AnimState(val path: String, val drawable: AnimatedImageDrawable) {
    var bmp: android.graphics.Bitmap? = null
}

/** Live state of one element of a skin view. Properties start as the raw XML attributes; scripts, bindings and tweens overwrite them. */
class SkinElement(val node: WmsNode, val parent: SkinElement?) {
    val tag: String = node.tag
    val id: String = node.attr("id") ?: ""

    val kind: Kind = when (tag) {
        "view" -> Kind.VIEW
        "subview" -> Kind.SUBVIEW
        "button", "prevbutton", "playbutton", "pausebutton", "stopbutton", "nextbutton", "rewbutton", "ffbutton" -> Kind.BUTTON
        "buttongroup" -> Kind.BUTTONGROUP
        "buttonelement", "prevelement", "playelement", "pauseelement", "stopelement", "nextelement", "rewelement", "ffelement" -> Kind.BUTTONELEMENT
        "slider" -> Kind.SLIDER
        "customslider" -> Kind.CUSTOMSLIDER
        "text" -> Kind.TEXT
        "effects" -> Kind.EFFECTS
        "video" -> Kind.VIDEO
        "playlist", "listbox", "currentplaylist" -> Kind.LIST
        else -> Kind.OTHER
    }

    val action: String? = actionTags[tag]

    val props = HashMap<String, Any?>()
    val children = ArrayList<SkinElement>()
    val anims = HashMap<String, AnimState>()

    /** 0 normal, 1 hover, 2 pressed */
    var state = 0
    var dragging = false

    // geometry from the last draw (skin pixels, relative to the parent)
    var lastL = 0f
    var lastT = 0f
    var lastW = 0f
    var lastH = 0f

    // size at skin load; alignment (right/center/stretch) follows how far the parent has moved from this
    var designW = 0f
    var designH = 0f

    var scrollPos = 0f
    var lastScrollMs = 0L
    var listScroll = 0f

    lateinit var js: JsObj

    init {
        for ((k, v) in node.attrs) props[k] = v
    }
}
