package dev.myclient.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import dev.myclient.core.modules.Esp
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * Spotify in the game, modelled on the "Lyrics in the Sky" mod:
 *  - Sky: the current line builds up word by word on a board high in the sky; it shows while you look up.
 *  - Around you: every word appears as it is sung, at its own spot around you, and stays there in the world while you turn.
 *  - Screen: the same word-by-word build-up as subtitles at the bottom of the screen.
 * Plus colour palettes, three fonts, and a skybox (a night / sunset / aurora / nebula / void sky with stars that stay fixed in the
 * world) that fades in above the horizon when you look up.
 *
 * It is drawn on top of the game, so "the sky" is decided from your view angle (how far up you look), not from the sky pixels.
 * Word timing is estimated: each line's time is shared out over its words by length (the lyrics source only times whole lines).
 */
class SkyLyricsView(context: Context, private val esp: () -> Esp?) : View(context) {

    companion object {
        val MODE_NAMES = listOf("Sky", "Around you", "Screen")
        val PALETTE_NAMES = listOf("Accent", "White", "Sunset", "Ocean", "Neon", "Gold")
        val FONT_NAMES = listOf("Clean", "Script", "Blocky")
        val SKYBOX_NAMES = listOf("Off", "Night", "Sunset", "Aurora", "Nebula", "Void")

        private val PALETTES: Array<IntArray> = arrayOf(
            intArrayOf(),                                    // 0 = the menu accent colour
            intArrayOf(0xFFFFFFFF.toInt()),
            intArrayOf(0xFFFFB347.toInt(), 0xFFFF7E67.toInt(), 0xFFFF5E9C.toInt(), 0xFFC86BFA.toInt()),
            intArrayOf(0xFF7FE7FF.toInt(), 0xFF4AA8FF.toInt(), 0xFF6C8CFF.toInt(), 0xFFA5F3E5.toInt()),
            intArrayOf(0xFFFF4FD8.toInt(), 0xFF4DF0FF.toInt(), 0xFFB6FF4D.toInt(), 0xFFFFE44D.toInt()),
            intArrayOf(0xFFFFE27A.toInt(), 0xFFFFC83D.toInt(), 0xFFFFF3B0.toInt())
        )
        private const val GHOST = 0.16f          // how visible a word is before it is sung
        private const val FLOAT_LIFE = 4800L      // how long a floating word stays
    }

    private val d = resources.displayMetrics.density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textAlign = Paint.Align.CENTER }
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL); textAlign = Paint.Align.CENTER
        style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND; color = Color.BLACK
    }
    private val hudText = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val hudBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = 0x99000000.toInt() }
    private val hudBar = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = RectF()
    private val pt = FloatArray(3)               // scratch: screen x, screen y, perspective scale

    // what Spotify is doing (read a few times a second, the position keeps counting in between)
    private var snap: SpotifyControls.Snapshot? = null
    private var lastPoll = 0L
    private var lyrics = LyricsProvider.Result(LyricsProvider.State.IDLE)

    // sky anchor and fades
    private var skyVisible = false
    private var anchorYaw = 0.0
    private var alpha = 0f                        // lyrics fade (look-up fade in Sky mode, 1 in the other modes)
    private var boxAlpha = 0f                     // skybox fade
    private var drewSomething = false
    private var fontApplied = -1

    // "Around you" mode: words placed in the world
    private class Floating(val text: String, val yaw: Double, val elev: Double, val born: Long, val colorIdx: Int)
    private val floats = ArrayList<Floating>()
    private var aroundLine = -2
    private var aroundPlaced = 0
    private var arcStart = 0.0
    private var arcCenters = DoubleArray(0)
    private var aroundSong = ""

    // skybox
    private class Star(val yaw: Double, val elev: Double, val size: Float, val phase: Float)
    private val stars: Array<Star> = run {
        val r = java.util.Random(7L)
        Array(170) { Star(r.nextDouble() * 360.0, Math.toDegrees(Math.asin(r.nextDouble())), 0.5f + r.nextFloat() * 1.3f, r.nextFloat() * 6.28f) }
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val starPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    private val blobPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val ribbon = Path()
    private var shaderKey = -1L
    private var shader: LinearGradient? = null

    /** Camera maths shared with the ESP: Minecraft yaw 0 faces +Z, pitch > 0 looks down. */
    private class Cam(val yaw: Double, val pitch: Double, fov: Double, h: Float) {
        private val yr = Math.toRadians(yaw); private val pr = Math.toRadians(pitch)
        private val sy = sin(yr); private val cy = cos(yr); private val sp = sin(pr); private val cp = cos(pr)
        private val fx = -sy * cp; private val fy = -sp; private val fz = cy * cp
        private val rx = -cy; private val rz = -sy
        private val ux = -sy * sp; private val uy = cp; private val uz = cy * sp
        val focal = (h / 2.0) / tan(Math.toRadians(fov) / 2.0)

        /** Screen position of a direction in the sky (yaw and elevation in degrees). False if it is behind you. */
        fun project(yawDeg: Double, elevDeg: Double, w: Float, h: Float, out: FloatArray): Boolean {
            val a = Math.toRadians(yawDeg); val el = Math.toRadians(elevDeg)
            val dx = -sin(a) * cos(el); val dy = sin(el); val dz = cos(a) * cos(el)
            val depth = dx * fx + dy * fy + dz * fz
            if (depth < 0.15) return false
            out[0] = (w / 2.0 + (dx * rx + dz * rz) / depth * focal).toFloat()
            out[1] = (h / 2.0 - (dx * ux + dy * uy + dz * uz) / depth * focal).toFloat()
            out[2] = (1.0 / depth).toFloat().coerceIn(0.6f, 1.6f)
            return true
        }
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            val lyricsOn = UiTheme.skyLyrics
            val hudOn = UiTheme.nowPlayingHud
            val boxOn = UiTheme.skyBox != 0
            if (!lyricsOn && !hudOn && !boxOn) {
                skyVisible = false; alpha = 0f; boxAlpha = 0f
                if (drewSomething) { drewSomething = false; invalidate() }
                postDelayed(this, 400L)
                return
            }
            val e = esp()
            val up = if (e != null && e.hasCam) -e.camPitch else -90.0
            if (lyricsOn) {
                val newAlpha = if (UiTheme.skyMode == 0) {
                    val thr = UiTheme.skyLookAngle.toDouble()
                    ((up - (thr - 10.0)) / 10.0).toFloat().coerceIn(0f, 1f)
                } else 1f
                if (newAlpha > 0f && !skyVisible && e != null) anchorYaw = e.camYaw      // you just looked up: hang the board where you look
                alpha = newAlpha; skyVisible = newAlpha > 0f
            } else { alpha = 0f; skyVisible = false }
            boxAlpha = if (boxOn) (((up - 4.0) / 14.0).coerceIn(0.0, 1.0) * UiTheme.skyBoxAlpha / 100.0).toFloat() else 0f

            val now = SystemClock.uptimeMillis()
            // read Spotify often while something is on screen, rarely while it is not
            val every = if (skyVisible || hudOn) 400L else 3000L
            if (now - lastPoll >= every) {
                lastPoll = now
                val s = SpotifyControls.snapshot(context)
                snap = s
                lyrics = if (s != null && lyricsOn) LyricsProvider.get(s.title, s.artist, s.album, s.durationMs)
                else LyricsProvider.Result(LyricsProvider.State.IDLE)
            }
            if (skyVisible || hudOn || boxAlpha > 0f || drewSomething) {
                invalidate()
                postDelayed(this, 33L)
            } else postDelayed(this, 120L)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(tick)
    }

    override fun onDraw(canvas: Canvas) {
        drewSomething = false
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        applyFont()
        if (UiTheme.skyBox != 0 && boxAlpha > 0f) drawSkyBox(canvas, w, h)
        if (UiTheme.nowPlayingHud) drawHud(canvas, w)
        if (UiTheme.skyLyrics && alpha > 0f) drawLyrics(canvas, w, h)
    }

    private fun applyFont() {
        if (fontApplied == UiTheme.skyFont) return
        fontApplied = UiTheme.skyFont
        val tf = when (fontApplied) {
            1 -> Typeface.create("cursive", Typeface.NORMAL)
            2 -> Typeface.create("monospace", Typeface.BOLD)
            else -> Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        fill.typeface = tf; rim.typeface = tf
    }

    private fun wordColor(i: Int): Int {
        val p = PALETTES[UiTheme.skyPalette.coerceIn(0, PALETTES.size - 1)]
        return if (p.isEmpty()) UiTheme.accent or 0xFF000000.toInt() else p[i % p.size]
    }

    // ---------------------------------------------------------------- skybox

    private fun skyColors(box: Int): IntArray = when (box) {
        1 -> intArrayOf(0xFF02040C.toInt(), 0xFF0A1330.toInt(), 0xB02A4A8C.toInt())      // Night
        2 -> intArrayOf(0xFF241046.toInt(), 0xFF9B3F73.toInt(), 0xB0FF9A5A.toInt())      // Sunset
        3 -> intArrayOf(0xFF020B0E.toInt(), 0xFF083A3A.toInt(), 0xB012526A.toInt())      // Aurora
        4 -> intArrayOf(0xFF0F0322.toInt(), 0xFF4B1672.toInt(), 0xB0B03AA8.toInt())      // Nebula
        else -> intArrayOf(0xFF000000.toInt(), 0xFF030308.toInt(), 0xB00B0B16.toInt())   // Void
    }

    private fun starStrength(box: Int): Float = when (box) { 2 -> 0.25f; 4 -> 0.8f; 3 -> 0.9f; else -> 1f }

    /** A sky above the horizon line of your view. Stars and colour clouds are fixed in the world, so they slide past as you turn. */
    private fun drawSkyBox(canvas: Canvas, w: Float, h: Float) {
        val e = esp() ?: return
        if (!e.hasCam) return
        val cam = Cam(e.camYaw, e.camPitch, e.fov, h)
        val horizon = (h / 2.0 - tan(Math.toRadians(e.camPitch)) * cam.focal).toFloat()
        if (horizon <= 4f) return
        val top = horizon.coerceAtMost(h)
        val box = UiTheme.skyBox
        val key = (box.toLong() shl 32) or (top / 6f).toInt().toLong()
        if (key != shaderKey) {
            shaderKey = key
            shader = LinearGradient(0f, 0f, 0f, top, skyColors(box), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        }
        boxPaint.shader = shader
        boxPaint.alpha = (boxAlpha * 255f).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, top, boxPaint)

        canvas.save()
        canvas.clipRect(0f, 0f, w, top)
        val t = SystemClock.uptimeMillis()
        if (box == 4) {                                           // Nebula: three soft colour clouds fixed in the world
            val clouds = arrayOf(doubleArrayOf(40.0, 38.0, 0x88C040FF.toDouble()), doubleArrayOf(200.0, 55.0, 0x8840A0FF.toDouble()), doubleArrayOf(310.0, 28.0, 0x88FF4FB0.toDouble()))
            for (c in clouds) {
                if (!cam.project(c[0], c[1], w, h, pt)) continue
                val col = c[2].toLong().toInt()
                blobPaint.shader = RadialGradient(pt[0], pt[1], h * 0.6f * pt[2], col, 0x00000000, Shader.TileMode.CLAMP)
                blobPaint.alpha = (boxAlpha * 255f).toInt().coerceIn(0, 255)
                canvas.drawCircle(pt[0], pt[1], h * 0.6f * pt[2], blobPaint)
            }
        }
        if (box == 3) {                                           // Aurora: slow green / teal ribbons that drift as you turn
            val phase = Math.toRadians(e.camYaw) * 3.0
            val tt = t * 0.0006
            blobPaint.shader = null
            for (r in 0..2) {
                val base = top * (0.30f + 0.13f * r); val amp = top * 0.05f; val band = top * 0.16f
                ribbon.reset(); ribbon.moveTo(0f, base)
                var x = 0f
                while (x <= w) { ribbon.lineTo(x, base + amp * sin(x * 0.011 + phase + r * 1.7 + tt).toFloat()); x += 24f }
                x = w
                while (x >= 0f) { ribbon.lineTo(x, base + band + amp * sin(x * 0.011 + phase + r * 1.7 + tt + 0.8).toFloat()); x -= 24f }
                ribbon.close()
                val col = if (r == 1) 0x7A7BFFB0 else 0x6A3DFFA0
                blobPaint.color = col
                blobPaint.alpha = (((col ushr 24) and 0xFF) * boxAlpha).toInt().coerceIn(0, 255)
                canvas.drawPath(ribbon, blobPaint)
            }
        }
        val strength = starStrength(box)
        val fade = (boxAlpha * 1.4f).coerceAtMost(1f)
        for (s in stars) {
            if (!cam.project(s.yaw, s.elev, w, h, pt)) continue
            if (pt[1] >= top) continue
            val tw = 0.65f + 0.35f * sin(t * 0.003 + s.phase).toFloat()
            starPaint.alpha = (255f * strength * tw * fade).toInt().coerceIn(0, 255)
            canvas.drawCircle(pt[0], pt[1], s.size * d, starPaint)
        }
        canvas.restore()
        drewSomething = true
    }

    // ---------------------------------------------------------------- lyrics

    private fun wordsOf(text: String): List<String> = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

    /** When each word of line [i] starts: the line's time is shared out over its words by length. */
    private fun wordStarts(ls: List<LyricsProvider.Line>, i: Int, words: List<String>): DoubleArray {
        val start = ls[i].timeMs.toDouble()
        val end = if (i + 1 in ls.indices) ls[i + 1].timeMs.toDouble() else start + 4000.0
        val span = (end - start).coerceIn(700.0, 9000.0) * 0.85     // the last word lands a little before the next line starts
        var total = 0.0
        for (wd in words) total += wd.length + 1.0
        val out = DoubleArray(words.size)
        var cum = 0.0
        for (k in words.indices) { out[k] = start + span * cum / total; cum += words[k].length + 1.0 }
        return out
    }

    private fun drawLyrics(canvas: Canvas, w: Float, h: Float) {
        val mode = UiTheme.skyMode.coerceIn(0, 2)
        val e = esp()
        val cam = if (mode != 2 && e != null && e.hasCam) Cam(e.camYaw, e.camPitch, e.fov, h) else null
        if (mode != 2 && cam == null) return

        // where the main line goes on the screen
        var cx = w / 2f; var cy = h * 0.72f; var persp = 1f
        if (mode == 0 && cam != null && e != null) {
            val boardYaw = if (UiTheme.skyPinned) anchorYaw else e.camYaw
            if (!cam.project(boardYaw, UiTheme.skyElevation.toDouble(), w, h, pt)) return     // behind you
            cx = pt[0]; cy = pt[1]; persp = pt[2]
        } else if (mode == 1) { cy = h * 0.30f }
        val big = UiTheme.skyTextSize * d * persp

        val message = when (lyrics.state) {
            LyricsProvider.State.READY -> null
            LyricsProvider.State.LOADING -> "\u266A  looking for lyrics\u2026"
            LyricsProvider.State.NONE -> "\u266A  no synced lyrics for this song"
            LyricsProvider.State.IDLE -> if (snap == null) "\u266A  open Spotify and play a song" else null
        }
        if (message != null) {
            line(canvas, message, cx, cy, big * 0.7f, w, 0xFFFFFFFF.toInt(), 0.75f)
            drewSomething = true
            return
        }
        val s = snap ?: return
        val ls = lyrics.lines
        if (ls.isEmpty()) return
        val pos = (s.positionNow() + UiTheme.skyOffsetMs).toDouble()
        var idx = -1
        // last line that has started (a binary search keeps it cheap)
        var lo = 0; var hi = ls.size - 1
        while (lo <= hi) { val mid = (lo + hi) ushr 1; if (ls[mid].timeMs <= pos) { idx = mid; lo = mid + 1 } else hi = mid - 1 }

        if (mode == 1 && cam != null) { drawAround(canvas, w, h, cam, ls, idx, pos, s.title); return }

        fun text(i: Int): String = if (i in ls.indices) ls[i].text.ifBlank { "\u266A" } else ""
        if (UiTheme.skyNextLine) {
            line(canvas, text(idx - 1), cx, cy - big * 1.45f, big * 0.68f, w, wordColor(0), 0.45f)
            line(canvas, text(idx + 1), cx, cy + big * 1.45f, big * 0.68f, w, wordColor(0), 0.45f)
        }
        if (idx < 0) line(canvas, "\u266A", cx, cy, big, w, wordColor(0), 1f)
        else drawBuilt(canvas, ls, idx, pos, cx, cy, big, w)
        drewSomething = true
    }

    /** One line that builds up word by word, each word in its palette colour; words not sung yet are faint. */
    private fun drawBuilt(canvas: Canvas, ls: List<LyricsProvider.Line>, i: Int, pos: Double, cx: Float, cy: Float, size: Float, w: Float) {
        val words = wordsOf(ls[i].text.ifBlank { "\u266A" })
        val starts = wordStarts(ls, i, words)
        fill.textSize = size
        var space = fill.measureText(" ")
        val widths = FloatArray(words.size) { fill.measureText(words[it]) }
        var total = 0f
        for (k in words.indices) total += widths[k] + (if (k > 0) space else 0f)
        var sz = size
        val maxW = w * 0.92f
        if (total > maxW) {                                       // shrink so the whole line fits the screen
            val f = maxW / total
            sz = size * f; space *= f; total = maxW
            for (k in widths.indices) widths[k] *= f
        }
        val byWord = UiTheme.skyWordByWord
        var x = cx - total / 2f
        for (k in words.indices) {
            val age = if (byWord) pos - starts[k] else 1000.0
            val strength = if (age < 0.0) (if (byWord) GHOST else 1f) else GHOST + (1f - GHOST) * (age / 220.0).coerceIn(0.0, 1.0).toFloat()
            line(canvas, words[k], x + widths[k] / 2f, cy, sz, w, wordColor(k), strength)
            x += widths[k] + space
        }
    }

    /** Words appear as they are sung, along an arc in front of where you looked when the line started, and stay fixed in the world. */
    private fun drawAround(canvas: Canvas, w: Float, h: Float, cam: Cam, ls: List<LyricsProvider.Line>, idx: Int, pos: Double, title: String) {
        val now = SystemClock.uptimeMillis()
        if (title != aroundSong) { aroundSong = title; floats.clear(); aroundLine = -2 }
        val size = UiTheme.skyTextSize * d
        val elev = UiTheme.skyElevation * 0.45                                  // floats lower than the Sky board: about half its height
        if (idx >= 0) {
            val words = wordsOf(ls[idx].text.ifBlank { "\u266A" })
            if (idx != aroundLine) {                                           // a new line: lay its words out on an arc in front of you
                aroundLine = idx; aroundPlaced = 0
                fill.textSize = size
                val space = fill.measureText(" ")
                var cum = 0.0
                val centers = DoubleArray(words.size)
                for (k in words.indices) {
                    val wp = fill.measureText(words[k]).toDouble()
                    centers[k] = Math.toDegrees((cum + wp / 2.0) / cam.focal)
                    cum += wp + space
                }
                val totalDeg = Math.toDegrees(cum / cam.focal)
                arcCenters = centers
                arcStart = cam.yaw - totalDeg / 2.0
            }
            val starts = wordStarts(ls, idx, words)
            var sung = 0
            while (sung < words.size && starts[sung] <= pos) sung++
            while (aroundPlaced < sung && aroundPlaced < arcCenters.size) {
                val k = aroundPlaced
                floats += Floating(words[k], arcStart + arcCenters[k], elev + 3.0 * sin(k * 0.9), now, k)
                aroundPlaced++
            }
        }
        val it = floats.iterator()
        while (it.hasNext()) {
            val f = it.next()
            val age = now - f.born
            if (age > FLOAT_LIFE) { it.remove(); continue }
            val fin = (age / 220f).coerceIn(0f, 1f)
            val fout = if (age > FLOAT_LIFE - 1200L) ((FLOAT_LIFE - age) / 1200f).coerceIn(0f, 1f) else 1f
            if (!cam.project(f.yaw, f.elev, w, h, pt)) continue
            line(canvas, f.text, pt[0], pt[1], size * pt[2], w, wordColor(f.colorIdx), fin * fout)
        }
        drewSomething = true
    }

    /** One centred piece of text; shrinks to fit the screen width, with a dark outline when [UiTheme.skyShadow] is on. */
    private fun line(canvas: Canvas, s: String, x: Float, y: Float, size: Float, w: Float, color: Int, strength: Float) {
        if (s.isEmpty()) return
        fill.textSize = size
        val maxW = w * 0.9f
        val tw = fill.measureText(s)
        if (tw > maxW) fill.textSize = size * maxW / tw
        val a = (alpha * strength * 255f).toInt().coerceIn(0, 255)
        val base = y - (fill.ascent() + fill.descent()) / 2f
        if (UiTheme.skyShadow) {
            rim.textSize = fill.textSize
            rim.strokeWidth = fill.textSize * 0.14f
            rim.alpha = (a * 0.85f).toInt()
            canvas.drawText(s, x, base, rim)
        }
        fill.color = color
        fill.alpha = a
        canvas.drawText(s, x, base, fill)
    }

    // ---------------------------------------------------------------- now playing corner

    private fun time(ms: Long): String {
        val t = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(t / 60, t % 60)
    }

    private fun drawHud(canvas: Canvas, w: Float) {
        val s = snap ?: return
        if (s.title.isBlank()) return
        hudText.textSize = 12f * d
        val title = listOf(s.title, s.artist).filter { it.isNotBlank() }.joinToString(" \u2014 ")
        val clock = if (s.durationMs > 0) "${time(s.positionNow())} / ${time(s.durationMs)}" else time(s.positionNow())
        val padX = 8f * d
        val tw = maxOf(hudText.measureText(title), hudText.measureText(clock)).coerceAtMost(w * 0.45f)
        val bw = tw + padX * 2
        val bh = 44f * d
        val left = w - bw - 10f * d
        val top = 10f * d
        rect.set(left, top, left + bw, top + bh)
        canvas.drawRoundRect(rect, 6f * d, 6f * d, hudBg)
        hudText.color = Color.WHITE
        val shown = if (hudText.measureText(title) > tw) title.take(((title.length * tw / hudText.measureText(title)).toInt() - 1).coerceAtLeast(1)) + "\u2026" else title
        canvas.drawText(shown, left + padX, top + 16f * d, hudText)
        hudText.color = 0xFFB4B4B4.toInt()
        canvas.drawText(clock, left + padX, top + 31f * d, hudText)
        if (s.durationMs > 0) {
            val frac = (s.positionNow().toFloat() / s.durationMs).coerceIn(0f, 1f)
            hudBar.color = UiTheme.accent or 0xFF000000.toInt()
            canvas.drawRect(left + padX, top + bh - 5f * d, left + padX + (bw - padX * 2) * frac, top + bh - 3f * d, hudBar)
        }
        drewSomething = true
    }
}
