package dev.myclient.app

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

/**
 * Every look-and-feel option for the app AND the floating menu. Stored in SharedPreferences.
 * [version] changes whenever something is edited, so both the Compose app and the overlay service
 * know when to redraw.
 */
object UiTheme {
    internal var prefs: SharedPreferences? = null
    private var appCtx: Context? = null

    var version by mutableIntStateOf(0)
        private set

    fun init(ctx: Context) {
        if (prefs == null) {
            appCtx = ctx.applicationContext
            prefs = ctx.applicationContext.getSharedPreferences("jcamptyz_ui", Context.MODE_PRIVATE)
            // v2.6: new flat layout. Everyone gets the new default look once (their later changes are kept).
            if ((prefs?.getInt("uiVer", 0) ?: 0) < 6) {
                // v2.7: the "W Client" look is gone; everyone moves to the purple Donut Client theme and an auto-fitting menu.
                applyPreset("Anubis")
                columns = false; autoFit = true; corner = 14; panelOpacity = 97; railW = 112
                prefs?.edit()?.putInt("uiVer", 6)?.apply()
            }
            if ((prefs?.getInt("uiVer", 0) ?: 0) < 7) {   // v5.0 look, applied once
                applyPreset("Nova")
                columns = false; autoFit = true; corner = 20; panelOpacity = 97; railW = 104
                prefs?.edit()?.putInt("uiVer", 7)?.apply()
            }
            applySlateOnce()
            applyMeteorOnce()
            applyDonutOnce()
            applyGlazeOnce()
            applyWareOnce()
            applyFestiveOnce()
            applyJavaClientOnce()
            applyBladeOnce()
            applyProOnce()
            applyOnyxBladeOnce()
        }
    }

    /** v73: clean graphite + one blue accent, no effects. Applied once; any preset can still be picked in STYLE. */
    private fun applyProOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 18) return
        applyPreset("Nebula")
        meteorGui = false; wareGui = true; columns = false; autoFit = true
        corner = 18; panelOpacity = 98; outlineW = 1; accentLine = true
        colors(0xFF9B72FFL, 0xFF090B16L, 0xFF17172AL, 0xFFF5F3FFL, 0xFFA9A4C4L)
        snowPanel = false; snowScreen = false; snowApp = false; lights = false; lightsScreen = false
        sprinkles = false; shimmer = false; goldMode = false
        prefs?.edit()?.putInt("uiVer", 19)?.apply()
    }

    /** v76: re-apply the approved Onyx Blade sidebar/search/settings layout on existing installs. */
    private fun applyOnyxBladeOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 23) return
        meteorGui = false
        wareGui = true
        columns = false
        autoFit = true
        corner = 18
        panelOpacity = 98
        outlineW = 1
        accentLine = true
        colors(0xFF9B72FFL, 0xFF090B16L, 0xFF17172AL, 0xFFF5F3FFL, 0xFFA9A4C4L)
        snowPanel = false; snowScreen = false; snowApp = false
        lights = false; lightsScreen = false; sprinkles = false; shimmer = false; goldMode = false
        prefs?.edit()?.putInt("uiVer", 23)?.apply()
    }
    /** v70: use the Blade preset as the default CSGO-cheat-style GUI without overwriting later user choices. */
    private fun applyBladeOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 17) return
        applyPreset("Blade")
        // Keep the category sidebar + module list, with squared, high-contrast Blade styling.
        meteorGui = false
        wareGui = true
        columns = false
        autoFit = true
        corner = 4
        panelOpacity = 100
        outlineW = 1
        accentLine = true
        panelW = 560
        snowPanel = false; snowApp = false; lights = false; sprinkles = false
        prefs?.edit()?.putInt("uiVer", 17)?.apply()
    }

    /** v68: flat Java-client-style GUI default; preserves user-selected styles after this migration. */
    /** v68: ONYX Java-style sidebar GUI; preserves any later user-selected theme. */
    private fun applyJavaClientOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 16) return
        applyPreset("Ware")
        meteorGui = false; wareGui = true; columns = false; autoFit = true
        corner = 8; panelOpacity = 98; outlineW = 1; accentLine = true
        // Charcoal panels with a restrained violet accent, matching the supplied reference.
        colors(0xFF9670FFL, 0xFF111117L, 0xFF1C1C25L, 0xFFF4F2FAL, 0xFFA6A2B2L)
        snowPanel = false; snowApp = false; lights = false; sprinkles = false
        prefs?.edit()?.putInt("uiVer", 16)?.apply()
    }

    /** v63: the Christmas look (green + red + gold, snow, garland, holly header). Applied once; pick another preset in STYLE any time. */
    private fun applyFestiveOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 14) return
        applyPreset("Christmas")
        corner = 18; panelOpacity = 96; outlineW = 1; accentLine = true; sprinkles = true
        prefs?.edit()?.putInt("uiVer", 14)?.apply()
    }

    /** v40: the Ware layout (sidebar + list) in a dark neutral theme. Applied once; change either in STYLE. */
    private fun applyWareOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 13) return
        applyPreset("Ware")
        meteorGui = false; columns = false; autoFit = true; corner = 14; panelOpacity = 96; outlineW = 1
        accentLine = false; sprinkles = false; wareGui = true
        prefs?.edit()?.putInt("uiVer", 13)?.apply()
    }

    /** v6.8: the Donut Glaze look (icing + sprinkles header). Applied once; change the preset in STYLE if you like another. */
    private fun applyGlazeOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 11) return
        applyPreset("Donut Glaze")
        corner = 18; panelOpacity = 98; outlineW = 1; accentLine = false; sprinkles = true
        prefs?.edit()?.putInt("uiVer", 11)?.apply()
    }

    /** v26: the floating button becomes a donut on a dark purple disc (once; change it in STYLE if you like another). */
    private fun applyDonutOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 10) return
        bubbleIcon = 0
        bubbleColor = 0xFF1A1230.toInt()
        prefs?.edit()?.putInt("uiVer", 10)?.apply()
    }

    /** v6.2: the Meteor Client look (floating category windows). Applied once; your later changes are kept. */
    private fun applyMeteorOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 9) return
        applyPreset("Meteor")
        columns = false; autoFit = true; corner = 6; panelOpacity = 100; outlineW = 0; accentLine = false
        meteorGui = true
        prefs?.edit()?.putInt("uiVer", 9)?.apply()
    }

    private fun applySlateOnce() {
        if ((prefs?.getInt("uiVer", 0) ?: 0) >= 8) return
        applyPreset("Slate")
        columns = false; autoFit = true; corner = 24; panelOpacity = 98; outlineW = 1; accentLine = false
        prefs?.edit()?.putInt("uiVer", 8)?.apply()
    }

    internal fun bump() {
        version++
        appCtx?.let { ConfigStore.schedule(it) }      // keep the copy in /sdcard/jcamptyz up to date
    }

    private class IntPref(private val key: String, private val def: Int) : ReadWriteProperty<Any?, Int> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Int = UiTheme.prefs?.getInt(key, def) ?: def
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {
            UiTheme.prefs?.edit()?.putInt(key, value)?.apply()
            UiTheme.bump()
        }
    }

    private class BoolPref(private val key: String, private val def: Boolean) : ReadWriteProperty<Any?, Boolean> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): Boolean = UiTheme.prefs?.getBoolean(key, def) ?: def
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: Boolean) {
            UiTheme.prefs?.edit()?.putBoolean(key, value)?.apply()
            UiTheme.bump()
        }
    }

    private class StrPref(private val key: String, private val def: String) : ReadWriteProperty<Any?, String> {
        override fun getValue(thisRef: Any?, property: KProperty<*>): String = UiTheme.prefs?.getString(key, def) ?: def
        override fun setValue(thisRef: Any?, property: KProperty<*>, value: String) {
            UiTheme.prefs?.edit()?.putString(key, value)?.apply()
            UiTheme.bump()
        }
    }

    // ---- colors (opaque ARGB; transparency is controlled by panelOpacity) ----
    var accent by IntPref("accent", 0xFF7CC8FF.toInt())
    var panelBg by IntPref("panelBg", 0xFF150B2B.toInt())
    var cardBg by IntPref("cardBg", 0xFF2A1851.toInt())
    var textColor by IntPref("text", 0xFFFFFFFF.toInt())
    var dimColor by IntPref("dim", 0xFFBFAEE8.toInt())
    var bubbleColor by IntPref("bubble", 0xFF7CC8FF.toInt())
    var snowColor by IntPref("snowColor", 0xFFFFFFFF.toInt())
    var preset by StrPref("preset", "Purple")
    var hideScreenSharing by BoolPref("hideScreenSharing", false)

    // ---- floating menu ----
    // ---- GUI RGB (animated rainbow accent on the round button, menu title and menu outline) ----
    var rgbMode by BoolPref("rgbMode", false)
    var rgbSpeed by IntPref("rgbSpeed", 4)              // 1..10
    var railW by IntPref("railW", 96)                   // dp, width of the category list

    // ---- ESP look ----
    var espStorage by IntPref("espStorage", 0xFFFFB020.toInt())
    var espPlayer by IntPref("espPlayer", 0xFFFF4848.toInt())
    var espWaypoint by IntPref("espWaypoint", 0xFF40D0FF.toInt())
    var espSpawner by IntPref("espSpawner", 0xFFBE60FF.toInt())
    var espDrop by IntPref("espDrop", 0xFF60E678.toInt())
    var espBase by IntPref("espBase", 0xFFFF7828.toInt())
    var espShulker by IntPref("espShulker", 0xFFFF6EC8.toInt())
    var espMob by IntPref("espMob", 0xFFE6E060.toInt())
    var espChunk by IntPref("espChunk", 0xFFFF2D6F.toInt())
    var espAnchor by IntPref("espAnchor", 0xFF2DE0C0.toInt())
    var espMarker by IntPref("espMarker", 0xFFFFB347.toInt())
    var espLine by IntPref("espLine", 2)                // line thickness 1..6
    var espText by IntPref("espText", 11)               // label size 8..20

    /** Slow metallic gold: dark gold <-> bright highlight. */
    fun goldNow(): Int {
        val t = 0.5f + 0.5f * Math.sin(android.os.SystemClock.uptimeMillis() * (0.0008 + rgbSpeed * 0.0004)).toFloat()
        val r = (184 + (255 - 184) * t).toInt()
        val g = (134 + (236 - 134) * t).toInt()
        val b = (11 + (150 - 11) * t).toInt()
        return android.graphics.Color.rgb(r, g, b)
    }

    fun rgbNow(): Int {
        if (goldMode) return goldNow()
        val hue = ((android.os.SystemClock.uptimeMillis() * rgbSpeed / 40L) % 360L).toFloat()
        return android.graphics.Color.HSVToColor(floatArrayOf(hue, 0.75f, 1f))
    }

    var wareGui by BoolPref("wareGui", true)        // Ware layout: sidebar with categories, one list on the right
    var activeConfig by StrPref("activeConfig", "") // name shown in the header pill
    var meteorGui by BoolPref("meteorGui", true)    // Meteor Client style: one window per category, side by side (turn off for the old list layout)
    var columns by BoolPref("columns", false)       // Krypton-style layout: every category as its own column
    var autoFit by BoolPref("autoFit", true)       // size the menu from the screen size each time it opens
    var panelW by IntPref("panelW", 520)          // dp; larger Blade-style default
    var panelH by IntPref("panelH", 400)          // dp (height of the module list)
    var textPct by IntPref("textPct", 110)        // 80..160
    var panelOpacity by IntPref("panelOpacity", 94)
    var corner by IntPref("corner", 14)           // dp
    var bubbleSize by IntPref("bubbleSize", 56)   // dp
    var bubbleOpacity by IntPref("bubbleOpacity", 100)
    var idleSeconds by IntPref("idleSeconds", 0)  // 0 = never auto click-through

    // ---- Christmas / effects ----
    var snowPanel by BoolPref("snowPanel", false)
    // ---- Spotify in the game ----
    var skyLyrics by BoolPref("skyLyrics", false)          // synced lyrics shown in the sky, only while you look up
    var skyLookAngle by IntPref("skyLookAngle", 30)        // how far up you must look (degrees above the horizon)
    var skyElevation by IntPref("skyElevation", 55)        // how high the lyrics hang (degrees above the horizon)
    var skyTextSize by IntPref("skyTextSize", 22)          // size of the current line
    var skyPinned by BoolPref("skyPinned", true)           // true = stays where it appeared in the sky, false = follows the view
    var skyNextLine by BoolPref("skyNextLine", true)       // also show the previous and next line, dimmed
    var skyShadow by BoolPref("skyShadow", true)           // dark outline so the text reads on a bright sky / skybox
    var skyOffsetMs by IntPref("skyOffsetMs", 0)           // shift the lyrics earlier (-) or later (+)
    var skyUseAccent by BoolPref("skyUseAccent", true)     // current line in the menu accent colour (off = white)
    var skyMode by IntPref("skyMode", 0)                   // 0 Sky board (looks up), 1 words around you, 2 screen subtitles
    var skyPalette by IntPref("skyPalette", 0)             // 0 accent, 1 white, 2 sunset, 3 ocean, 4 neon, 5 gold
    var skyFont by IntPref("skyFont", 0)                   // 0 clean, 1 script, 2 blocky
    var skyWordByWord by BoolPref("skyWordByWord", true)   // the line builds up word by word as it is sung
    var skyBox by IntPref("skyBox", 0)                     // 0 off, 1 night, 2 sunset, 3 aurora, 4 nebula, 5 void
    var skyBoxAlpha by IntPref("skyBoxAlpha", 60)          // how strong the skybox is (percent)
    var nowPlayingHud by BoolPref("nowPlayingHud", false)  // "title - artist" in a corner of the game screen
    var snowScreen by BoolPref("snowScreen", false)
    var snowApp by BoolPref("snowApp", false)
    var lights by BoolPref("lights", false)             // garland in menu + app
    var lightsScreen by BoolPref("lightsScreen", false) // garland across the game screen
    var snowCount by IntPref("snowCount", 60)           // 10..200
    var snowSpeed by IntPref("snowSpeed", 4)            // 1..10
    var snowSize by IntPref("snowSize", 4)              // 1..10

    // ---- v3.4 extra effects ----
    var particleStyle by IntPref("particleStyle", 0)    // 0 snow, 1 gold glitter, 2 stars, 3 confetti
    var shimmer by BoolPref("shimmer", false)           // shiny light sweep across menu + app
    var candyCane by BoolPref("candy", false)           // red/white candy-cane stripe along the bottom
    var snowPile by BoolPref("pile", false)             // snow drift along the bottom
    var ornaments by BoolPref("ornaments", false)       // baubles hanging from the garland
    var goldMode by BoolPref("goldMode", false)         // animated gold shimmer on button, title, outline
    var bubbleIcon by IntPref("bubbleIcon", 0)          // which symbol is on the round button
    val bubbleIcons = listOf("\uD83C\uDF69", "\u2744", "\u2605", "\uD83C\uDF84", "\uD83C\uDF85", "\u2728", "")
    val bubbleIconNames = listOf("J", "Snowflake", "Star", "Tree", "Santa", "Sparkle", "Christmas donut")
    const val BUBBLE_LOGO = 6                           // the app icon (Christmas donut) instead of a symbol
    val particleNames = listOf("Snow", "Gold glitter", "Stars", "Confetti")

    // ---- v4.1 cheat-client HUD (drawn over the game) ----
    var hudList by BoolPref("hudList", false)           // "ArrayList": the modules that are on
    var hudCorner by IntPref("hudCorner", 1)            // 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right
    var hudSort by IntPref("hudSort", 0)                // 0 longest first, 1 A-Z
    var hudColor by IntPref("hudColor", 0)              // 0 accent, 1 rainbow, 2 white
    var hudScale by IntPref("hudScale", 100)            // 60..160 %
    var hudBg by BoolPref("hudBg", true)                // dark strip behind each entry
    var watermark by BoolPref("watermark", false)       // "Donut Client" tag top-left
    var toggleToasts by BoolPref("toggleToasts", true)  // "ESP ON / OFF" messages when a module is switched
    val hudCornerNames = listOf("Top left", "Top right", "Bottom left", "Bottom right")
    val hudSortNames = listOf("Longest", "A-Z")
    val hudColorNames = listOf("Accent", "Rainbow", "White")
    var hudBar by BoolPref("hudBar", true)              // accent bar on the edge of every entry
    var hudOffset by IntPref("hudOffset", 6)            // dp gap to the screen edge
    var hudUpper by BoolPref("hudUpper", false)         // UPPERCASE entries
    var hudRound by BoolPref("hudRound", false)         // rounded dark strips

    // ---- v4.2 GUI models + more menu options (like other client GUIs) ----
    var guiModel by IntPref("guiModel", 0)              // how the module columns look (see guiModelNames)
    var toggleStyle by IntPref("toggleStyle", 0)        // the on/off marker of every module row (see toggleStyleNames)
    var rowPad by IntPref("rowPad", 5)                  // dp above/below every module row
    var colCorner by IntPref("colCorner", 8)            // dp, roundness of the module columns
    var colMin by IntPref("colMin", 92)                 // dp, smallest column width (smaller = more columns per row)
    var outlineW by IntPref("outlineW", 1)              // dp, menu outline (0 = none)
    var boldNames by BoolPref("boldNames", false)
    var upperNames by BoolPref("upperNames", false)
    var showCounts by BoolPref("showCounts", true)      // "RENDER 3/12" on the column title
    var collapsible by BoolPref("collapsible", true)    // tap a column title to fold it
    var dividers by BoolPref("dividers", false)         // thin lines between module rows
    var showVersion by BoolPref("showVersion", true)    // the "v4.2" tag in the menu header
    var sprinkles by BoolPref("sprinkles", true)        // icing + sprinkles strip on top of the menu (Donut Client look)
    var accentLine by BoolPref("accentLine", true)      // gradient line under the header
    var fontStyle by IntPref("fontStyle", 0)            // 0 default, 1 mono, 2 serif
    var bubbleShape by IntPref("bubbleShape", 0)        // 0 circle, 1 rounded, 2 square
    var animMs by IntPref("animMs", 180)                // menu pop-in length
    var menuAnim by BoolPref("menuAnim", true)          // pop-in animation when the menu opens
    val guiModelNames = listOf("Flat", "Outline", "Glass", "Neon", "Solid", "Minimal")
    val toggleStyleNames = listOf("Square", "Dot", "Pill", "Bar")

    // ---- favourite modules (long-press a module name), shown first in the menu ----
    fun favs(): Set<String> = (prefs?.getString("favs", "") ?: "").split(',').filter { it.isNotBlank() }.toSet()
    fun isFav(name: String) = favs().contains(name)
    fun toggleFav(name: String) {
        val f = LinkedHashSet(favs())
        if (!f.remove(name)) f.add(name)
        prefs?.edit()?.putString("favs", f.joinToString(","))?.apply()
        bump()
    }

    // ---- last server address (no redraw needed) ----
    fun serverHost(): String = prefs?.getString("srvHost", "") ?: ""
    fun serverPort(): String = prefs?.getString("srvPort", "19132") ?: "19132"

    /** Last servers you started the relay with, newest first, as "host:port". */
    fun recentServers(): List<String> =
        (prefs?.getString("srvRecent", "") ?: "").split('\n').filter { it.isNotBlank() }

    fun rememberServer(host: String, port: String) {
        val entry = "${host.trim()}:${port.trim()}"
        val list = (listOf(entry) + recentServers().filter { it != entry }).take(6)
        prefs?.edit()?.putString("srvRecent", list.joinToString("\n"))?.apply()
    }
    fun saveServer(host: String, port: String) {
        prefs?.edit()?.putString("srvHost", host.trim())?.putString("srvPort", port.trim())?.apply()
        appCtx?.let { ConfigStore.schedule(it) }
    }

    /** True while the button / title / outline should animate (rainbow or gold). */
    val animated: Boolean get() = rgbMode || goldMode
    val appFx: Boolean get() = snowApp || lights || shimmer || candyCane || snowPile
    val menuFx: Boolean get() = snowPanel || lights || shimmer || candyCane || snowPile

    /** The festive presets get the holly + snow header instead of the icing strip. */
    val festive: Boolean get() = preset in setOf("Christmas", "Winter Wonderland", "Santa", "Grinch")

    fun withAlpha(color: Int, percent: Int): Int =
        (color and 0x00FFFFFF) or ((percent.coerceIn(0, 100) * 255 / 100) shl 24)

    // ---- presets ----
    val presetNames = listOf(
        "Nebula", "Slate", "Nova", "Anubis", "Krypton", "Purple", "Christmas", "Winter Wonderland", "Santa", "Grinch", "Ice", "Aurora", "Midnight", "Candy", "Gold", "Royal Gold",
        "Meteor", "Blade", "Matrix", "Blood", "Ocean", "Sunset", "Sakura", "Cyber", "Mint", "Lava", "Mono", "Halloween", "Neon Night", "Donut Glaze"
    )

    private fun colors(a: Long, bg: Long, card: Long, text: Long, dimC: Long) {
        accent = a.toInt(); bubbleColor = a.toInt()
        panelBg = bg.toInt(); cardBg = card.toInt()
        textColor = text.toInt(); dimColor = dimC.toInt()
    }

    fun applyPreset(name: String) {
        // every preset starts from "no extra effects"; the festive ones switch theirs on below
        goldMode = false; shimmer = false; candyCane = false; snowPile = false; ornaments = false
        particleStyle = 0; bubbleIcon = 0
        guiModel = 0; toggleStyle = 0        // v4.2: a preset also picks its own GUI model
        when (name) {
            "Nebula" -> {
                colors(0xFF9B72FF, 0xFF090B16, 0xFF17172A, 0xFFF5F3FF, 0xFFA9A4C4)
                guiModel = 2; toggleStyle = 2; shimmer = true
            }
            "Ware" -> colors(0xFF7CC8FF, 0xFF0D1218, 0xFF16202B, 0xFFFFFFFF, 0xFF8FA6BA)      // light blue on a dark base
            "Christmas" -> {
                // pine green, holly red, a little gold: glass cards, pill switches, snow + garland + baubles
                colors(0xFFFF4D57, 0xFF0A2417, 0xFF14402A, 0xFFFFFFFF, 0xFFBFE3C9)
                snowColor = 0xFFFFFFFF.toInt()
                guiModel = 2; toggleStyle = 2; shimmer = true
                snowPanel = true; snowApp = true; lights = true
                ornaments = true; candyCane = true; snowPile = true; bubbleIcon = BUBBLE_LOGO
            }
            "Winter Wonderland" -> {
                // frosty midnight blue, icy white, cranberry accent and gold sparkle
                colors(0xFFFF5C7A, 0xFF08141F, 0xFF10283B, 0xFFF4FAFF, 0xFFA9CCE3)
                snowColor = 0xFFEAF6FF.toInt()
                guiModel = 2; toggleStyle = 2; shimmer = true; particleStyle = 2
                snowPanel = true; snowApp = true; lights = true
                ornaments = true; snowPile = true; bubbleIcon = BUBBLE_LOGO
            }
            "Santa" -> {
                colors(0xFFD32F2F, 0xFF2B0A0A, 0xFF4A1414, 0xFFFFFFFF, 0xFFF3C6C6)
                snowColor = 0xFFFFFFFF.toInt()
                guiModel = 2; toggleStyle = 2
                snowPanel = true; snowApp = true
                candyCane = true; snowPile = true; bubbleIcon = BUBBLE_LOGO
            }
            "Grinch" -> {
                colors(0xFF7CB342, 0xFF0F1A08, 0xFF22380F, 0xFFFFFFFF, 0xFFC5E1A5)
                lights = true; ornaments = true; shimmer = true
                particleStyle = 3; snowPanel = true; snowApp = true; bubbleIcon = 3
            }
            "Aurora" -> {
                colors(0xFF69F0AE, 0xFF06121F, 0xFF0E2A3F, 0xFFFFFFFF, 0xFFA7D7E8)
                snowColor = 0xFFCFFFE6.toInt()
                particleStyle = 2; snowPanel = true; snowApp = true; shimmer = true; bubbleIcon = 5
            }
            "Royal Gold" -> {
                colors(0xFFFFD54F, 0xFF0D0A02, 0xFF241B07, 0xFFFFF4D6, 0xFFD9C48A)
                snowColor = 0xFFFFD54F.toInt()
                goldMode = true; shimmer = true; particleStyle = 1
                snowPanel = true; snowApp = true; bubbleIcon = 2
            }
            "Blade" -> {
                // Blade-inspired: broad, squared dark panels with an electric-blue accent.
                colors(0xFF36A8FF, 0xFF080D16, 0xFF111D2B, 0xFFF3F8FF, 0xFF8298B2)
                guiModel = 3; toggleStyle = 3
            }
            "Meteor" -> {
                colors(0xFF913DE2, 0xFF0B0B0D, 0xFF141418, 0xFFFFFFFF, 0xFFA8A8B3)   // Meteor's own purple on near-black
                guiModel = 0; toggleStyle = 3
            }
            "Matrix" -> {
                colors(0xFF00FF66, 0xFF020A04, 0xFF08180C, 0xFFD6FFE3, 0xFF58A872)
                guiModel = 3; toggleStyle = 1; particleStyle = 2; snowColor = 0xFF00FF66.toInt()
                snowPanel = true; snowApp = true
            }
            "Blood" -> {
                colors(0xFFE01B24, 0xFF0C0506, 0xFF1F0B0D, 0xFFFFE9EA, 0xFFB98587)
                guiModel = 4; toggleStyle = 0
            }
            "Ocean" -> {
                colors(0xFF2BB6FF, 0xFF04121F, 0xFF0A2840, 0xFFEAF8FF, 0xFF8FC4E0)
                guiModel = 2; toggleStyle = 2
            }
            "Sunset" -> {
                colors(0xFFFF7A45, 0xFF1D0B14, 0xFF3A1626, 0xFFFFF1E8, 0xFFE8B5A0)
                guiModel = 2; toggleStyle = 1; shimmer = true
            }
            "Sakura" -> {
                colors(0xFFFF8FB8, 0xFF1F0E17, 0xFF3A1A2B, 0xFFFFF0F6, 0xFFE8B4CA)
                guiModel = 0; toggleStyle = 1; particleStyle = 3; snowColor = 0xFFFFB7D0.toInt()
                snowPanel = true; snowApp = true
            }
            "Cyber" -> {
                colors(0xFFFFE600, 0xFF08080D, 0xFF14141F, 0xFFF5F5FF, 0xFF8E8EA8)
                guiModel = 3; toggleStyle = 3
            }
            "Mint" -> {
                colors(0xFF3DDC97, 0xFF0A1512, 0xFF13291F, 0xFFEFFFF7, 0xFF9BCDB5)
                guiModel = 1; toggleStyle = 2
            }
            "Lava" -> {
                colors(0xFFFF4500, 0xFF120603, 0xFF2A0E06, 0xFFFFEEE6, 0xFFD39C85)
                guiModel = 3; toggleStyle = 0; particleStyle = 1; snowColor = 0xFFFF7A33.toInt()
                snowPanel = true; snowApp = true
            }
            "Mono" -> {
                colors(0xFFFFFFFF, 0xFF0A0A0A, 0xFF161616, 0xFFF2F2F2, 0xFF8C8C8C)
                guiModel = 5; toggleStyle = 3
            }
            "Halloween" -> {
                colors(0xFFFF8A00, 0xFF0D0715, 0xFF1F1030, 0xFFFFF3E0, 0xFFC9A6E8)
                guiModel = 3; toggleStyle = 1; particleStyle = 2; snowColor = 0xFFFF8A00.toInt()
                snowPanel = true; snowApp = true; bubbleIcon = 5
            }
            "Neon Night" -> {
                colors(0xFFFF2FD6, 0xFF07040F, 0xFF150B26, 0xFFFFFFFF, 0xFFB69BD8)
                guiModel = 3; toggleStyle = 2; shimmer = true
            }
            "Slate" -> {
                colors(0xFF34D3A6, 0xFF0F1115, 0xFF1A1D24, 0xFFF2F4F8, 0xFF9098A8)
                guiModel = 0; toggleStyle = 2
                snowPanel = false; snowApp = false; lights = false
            }
            "Nova" -> {
                colors(0xFF7C6CFF, 0xFF0C0E14, 0xFF171A24, 0xFFF4F5FA, 0xFF8D93A8)
                guiModel = 2; toggleStyle = 2
                snowPanel = false; snowApp = false; lights = false
            }
            "Donut Glaze" -> {
                // strawberry icing on chocolate dough
                colors(0xFFFF8FC7, 0xFF1C0F0A, 0xFF33190F, 0xFFFFF3E6, 0xFFD9B8A0)
                guiModel = 0; toggleStyle = 1; bubbleIcon = 0; particleStyle = 3; snowColor = 0xFFFFE066.toInt()
            }
            "Anubis" -> colors(0xFF2F8CFF, 0xFF0B1220, 0xFF141E30, 0xFFF1F5FF, 0xFF7E8CA6)
            "Krypton" -> colors(0xFF7B61FF, 0xFF0D0D12, 0xFF181820, 0xFFF2F2F7, 0xFF8B8B9A)
            "Ice" -> colors(0xFF4FC3F7, 0xFF0A1A2B, 0xFF12304D, 0xFFFFFFFF, 0xFFB3E5FC)
            "Midnight" -> colors(0xFF00E5C3, 0xFF05070A, 0xFF11161C, 0xFFEAEAEA, 0xFF8A98A6)
            "Candy" -> colors(0xFFFF4FA3, 0xFF2B0B1E, 0xFF51183A, 0xFFFFFFFF, 0xFFF3B3D6)
            "Gold" -> colors(0xFFFFC107, 0xFF1C1505, 0xFF3A2B0A, 0xFFFFFFFF, 0xFFE8D39B)
            "Purple" -> colors(0xFF9D5CFF, 0xFF150B2B, 0xFF2A1851, 0xFFFFFFFF, 0xFFBFAEE8)
            else -> colors(0xFF9D5CFF, 0xFF150B2B, 0xFF2A1851, 0xFFFFFFFF, 0xFFBFAEE8)
        }
        preset = name
    }

    /** Back to defaults (floating button bindings are kept). */
    fun reset() {
        val b = rawBinds()
        val favs = prefs?.getString("favs", "") ?: ""
        val host = serverHost(); val port = serverPort()
        prefs?.edit()?.clear()?.putString("binds", b)?.putString("favs", favs)
            ?.putString("srvHost", host)?.putString("srvPort", port)
            ?.putString("srvRecent", prefs?.getString("srvRecent", "") ?: "")?.apply()
        bump()
    }

    // ---- floating bind buttons: "Name,x,y;Name,x,y" (x/y in px, -1 = pick a default spot) ----
    private fun rawBinds(): String = prefs?.getString("binds", "") ?: ""

    fun bindMap(): LinkedHashMap<String, Pair<Int, Int>> {
        val out = LinkedHashMap<String, Pair<Int, Int>>()
        for (part in rawBinds().split(';')) {
            val f = part.split(',')
            if (f.size == 3 && f[0].isNotBlank()) out[f[0]] = Pair(f[1].toIntOrNull() ?: -1, f[2].toIntOrNull() ?: -1)
        }
        return out
    }

    private fun writeBinds(m: Map<String, Pair<Int, Int>>, notify: Boolean) {
        val s = m.entries.joinToString(";") { "${it.key},${it.value.first},${it.value.second}" }
        prefs?.edit()?.putString("binds", s)?.apply()
        if (notify) bump() else appCtx?.let { ConfigStore.schedule(it) }
    }

    fun isBound(name: String): Boolean = bindMap().containsKey(name)

    fun setBind(name: String, x: Int, y: Int, notify: Boolean) {
        val m = bindMap(); m[name] = Pair(x, y); writeBinds(m, notify)
    }

    fun removeBind(name: String, notify: Boolean) {
        val m = bindMap(); m.remove(name); writeBinds(m, notify)
    }

    // ---- remembered bubble position (does not trigger a redraw) ----
    fun bubblePos(): Pair<Int, Int> = Pair(prefs?.getInt("bx", -1) ?: -1, prefs?.getInt("by", -1) ?: -1)
    fun saveBubblePos(x: Int, y: Int) { prefs?.edit()?.putInt("bx", x)?.putInt("by", y)?.apply() }
}
