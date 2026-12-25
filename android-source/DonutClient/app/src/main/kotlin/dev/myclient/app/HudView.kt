package dev.myclient.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import dev.myclient.core.Module
import kotlin.math.min

/** The short on-screen "ESP enabled / KillAura disabled" messages. */
object Hud {
    class Toast(val name: String, val on: Boolean, val at: Long)

    private val toasts = ArrayList<Toast>()
    @Volatile var rev = 0
        private set

    const val LIFE_MS = 2200L

    /** Called from Module.toggleHook (any thread). */
    fun toggled(name: String, on: Boolean) {
        if (!UiTheme.toggleToasts) return
        synchronized(toasts) {
            toasts.removeAll { it.name == name }          // flipping the same module twice replaces its message
            toasts.add(Toast(name, on, SystemClock.uptimeMillis()))
            while (toasts.size > 4) toasts.removeAt(0)
        }
        rev++
    }

    /** Live messages (oldest first); expired ones are dropped. */
    fun live(now: Long): List<Toast> = synchronized(toasts) {
        toasts.removeAll { now - it.at > LIFE_MS }
        ArrayList(toasts)
    }
}

/**
 * Cheat-client style HUD drawn over the game inside the ESP window (so it adds no extra overlay window):
 *  - watermark (top-left),
 *  - ArrayList: the modules that are on, in a corner, sorted by length or A-Z, accent / rainbow / white,
 *  - toggle notifications (bottom centre) that fade in and out.
 * It only redraws when the list or a notification changes (or ~10x/s while the rainbow animates).
 */
class HudView(context: Context, private val modules: () -> List<Module>) : View(context) {

    private val d = resources.displayMetrics.density
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val bar = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()

    private var names: Array<String> = emptyArray()
    private var widths = FloatArray(0)
    private var listSig = 0
    private var seenRev = -1
    private var insetL = 0; private var insetT = 0; private var insetR = 0; private var insetB = 0

    private fun refreshInsets() {
        val c = rootWindowInsets?.displayCutout
        insetL = c?.safeInsetLeft ?: 0; insetT = c?.safeInsetTop ?: 0
        insetR = c?.safeInsetRight ?: 0; insetB = c?.safeInsetBottom ?: 0
    }

    private fun wanted(): Boolean = UiTheme.hudList || UiTheme.watermark || Hud.live(SystemClock.uptimeMillis()).isNotEmpty()

    /** Rebuilds the cached name list when the set of enabled modules or the sort / scale changed. Returns true if it did. */
    private fun rebuildList(): Boolean {
        if (!UiTheme.hudList) { val had = names.isNotEmpty(); names = emptyArray(); listSig = 0; return had }
        val on = modules().filter { it.enabled }
        var sig = UiTheme.hudSort * 31 + UiTheme.hudScale + (if (UiTheme.hudUpper) 7919 else 0)
        for (m in on) sig = sig * 31 + m.name.hashCode()
        if (sig == listSig) return false
        listSig = sig
        text.textSize = 12f * d * UiTheme.hudScale / 100f
        val shown = on.map { if (UiTheme.hudUpper) it.name.uppercase() else it.name }
        val sorted = if (UiTheme.hudSort == 1) shown.sorted()
                     else shown.sortedByDescending { text.measureText(it) }
        names = sorted.toTypedArray()
        widths = FloatArray(names.size) { text.measureText(names[it]) }
        return true
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            var redraw = false
            if (!wanted()) {
                if (names.isNotEmpty() || listSig != 0) { names = emptyArray(); listSig = 0; redraw = true }
                if (redraw) invalidate()
                postDelayed(this, 400L); return
            }
            refreshInsets()
            if (rebuildList()) redraw = true
            val toasts = Hud.live(SystemClock.uptimeMillis())
            if (toasts.isNotEmpty() || Hud.rev != seenRev) { seenRev = Hud.rev; redraw = true }
            val rainbow = (UiTheme.hudColor == 1 || UiTheme.animated) && (names.isNotEmpty() || UiTheme.watermark)
            if (rainbow) redraw = true
            if (redraw) invalidate()
            postDelayed(this, if (toasts.isNotEmpty()) 33L else if (rainbow) 100L else 300L)
        }
    }

    override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
    override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }

    private fun colorFor(i: Int): Int = when (UiTheme.hudColor) {
        1 -> Color.HSVToColor(floatArrayOf(((SystemClock.uptimeMillis() / 25L + i * 14L) % 360L).toFloat(), 0.7f, 1f))
        2 -> Color.WHITE
        else -> if (UiTheme.animated) UiTheme.rgbNow() else UiTheme.accent or 0xFF000000.toInt()
    }

    override fun onDraw(c: Canvas) {
        val now = SystemClock.uptimeMillis()
        val scale = UiTheme.hudScale / 100f
        text.textSize = 12f * d * scale
        val pad = 4f * d * scale
        val rowH = text.textSize + pad * 2
        val margin = UiTheme.hudOffset * d
        val w = width.toFloat(); val h = height.toFloat()

        // watermark
        if (UiTheme.watermark) {
            val s = "Donut Client"
            text.textSize = 15f * d * scale
            val tw = text.measureText(s)
            val l = margin + insetL; val t = margin + insetT
            if (UiTheme.hudBg) {
                bg.color = 0x99000000.toInt()
                rect.set(l, t, l + tw + pad * 3, t + text.textSize + pad * 2)
                c.drawRoundRect(rect, 5f * d, 5f * d, bg)
            }
            text.color = colorFor(0)
            c.drawText(s, l + pad * 1.5f, t + pad + text.textSize * 0.82f, text)
            text.textSize = 12f * d * scale
        }

        // module list
        if (UiTheme.hudList && names.isNotEmpty()) {
            val corner = UiTheme.hudCorner            // 0 top-left, 1 top-right, 2 bottom-left, 3 bottom-right
            val right = corner == 1 || corner == 3
            val bottom = corner == 2 || corner == 3
            val startY = if (bottom) h - margin - insetB else margin + insetT + (if (!right && UiTheme.watermark) rowH + 4f * d else 0f)
            for (i in names.indices) {
                val tw = widths[i]
                val boxW = tw + pad * 3 + 2f * d
                val y0 = if (bottom) startY - rowH * (i + 1) else startY + rowH * i
                val x0 = if (right) w - margin - insetR - boxW else margin + insetL
                val col = colorFor(i)
                if (UiTheme.hudBg) {
                    bg.color = 0x8C000000.toInt()
                    rect.set(x0, y0, x0 + boxW, y0 + rowH)
                    if (UiTheme.hudRound) c.drawRoundRect(rect, 4f * d, 4f * d, bg) else c.drawRect(rect, bg)
                }
                if (UiTheme.hudBar) {
                    bar.color = col
                    if (right) rect.set(x0 + boxW - 2f * d, y0, x0 + boxW, y0 + rowH) else rect.set(x0, y0, x0 + 2f * d, y0 + rowH)
                    c.drawRect(rect, bar)
                }
                text.color = col
                val tx = if (right) x0 + pad * 1.2f else x0 + 2f * d + pad * 1.2f
                c.drawText(names[i], tx, y0 + pad + text.textSize * 0.82f, text)
            }
        }

        // toggle notifications
        val toasts = Hud.live(now)
        if (toasts.isNotEmpty()) {
            text.textSize = 13f * d * scale
            val th = text.textSize + pad * 2.4f
            var y = h * 0.70f - insetB
            for (t in toasts.asReversed()) {
                val age = now - t.at
                val a = min(1f, min(age / 160f, (Hud.LIFE_MS - age) / 300f)).coerceIn(0f, 1f)
                val label = t.name + (if (t.on) "  ON" else "  OFF")
                val tw = text.measureText(label)
                val bw = tw + pad * 4
                val x0 = (w - bw) / 2f
                val slide = (1f - a) * 10f * d
                bg.color = ((a * 170).toInt() shl 24) or 0x000000
                rect.set(x0, y + slide, x0 + bw, y + slide + th)
                c.drawRoundRect(rect, 7f * d, 7f * d, bg)
                bar.color = (((a * 255).toInt()) shl 24) or ((if (t.on) 0x55E08A else 0xFF6B6B) and 0xFFFFFF)
                rect.set(x0, y + slide + th - 2f * d, x0 + bw, y + slide + th)
                c.drawRect(rect, bar)
                text.color = (((a * 255).toInt()) shl 24) or 0xFFFFFF
                c.drawText(label, x0 + pad * 2, y + slide + pad * 1.2f + text.textSize * 0.82f, text)
                y -= th + 4f * d
            }
        }
    }
}
