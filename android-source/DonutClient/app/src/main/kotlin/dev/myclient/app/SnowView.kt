package dev.myclient.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import java.util.Random
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Festive / gold effects. Used behind the menu, over the game screen, and behind the app.
 * Particles (snow, gold glitter, stars, confetti), garland + hanging baubles, snow drift, candy-cane stripe
 * and a shiny light sweep. Only the particles and the garland are drawn over the game screen (cheap).
 */
class SnowView(context: Context, private val mode: Int) : View(context) {

    companion object {
        const val MENU = 0
        const val SCREEN = 1
        const val APP = 2
    }

    private class Flake {
        var x = 0f; var y = 0f; var r = 0f; var vy = 0f; var phase = 0f; var spin = 0f; var tone = 0
    }

    private val d = resources.displayMetrics.density
    private val flakes = ArrayList<Flake>()
    private val rnd = Random()
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val path = Path()
    private val bulbColors = intArrayOf(
        Color.rgb(255, 64, 64), Color.rgb(64, 220, 96), Color.rgb(255, 205, 64), Color.rgb(80, 160, 255)
    )
    private val goldTones = intArrayOf(
        Color.rgb(255, 215, 64), Color.rgb(255, 236, 150), Color.rgb(255, 183, 40), Color.rgb(255, 248, 220)
    )
    private var last = 0L

    // shimmer sweep (shader built once per size, only moved every frame)
    private val shimmerPaint = Paint()
    private val shimmerMatrix = Matrix()
    private var shimmerShader: LinearGradient? = null
    private var shimmerBand = 0f

    private fun wantSnow() = when (mode) { MENU -> UiTheme.snowPanel; SCREEN -> UiTheme.snowScreen; else -> UiTheme.snowApp }
    private fun wantLights() = when (mode) { SCREEN -> UiTheme.lightsScreen; else -> UiTheme.lights }
    private fun wantShimmer() = UiTheme.shimmer && mode != SCREEN
    private fun wantCandy() = UiTheme.candyCane && mode != SCREEN
    private fun wantPile() = UiTheme.snowPile && mode != SCREEN
    private fun wantAny() = wantSnow() || wantLights() || wantShimmer() || wantCandy() || wantPile()

    private val frame = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            // ~30 fps: everything is dt/time based so it still looks smooth, and a full-screen redraw 60-120x/s is expensive
            if (wantAny()) { invalidate(); postDelayed(this, if (mode == SCREEN) 66L else 33L) } else postDelayed(this, 500)   // the layer over the game is the expensive one: 15 fps
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        last = 0L
        post(frame)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        shimmerBand = maxOf(w * 0.35f, 90f * d)
        shimmerShader = LinearGradient(
            0f, 0f, shimmerBand, 0f,
            intArrayOf(0x00FFE9A0, 0x4DFFF3C8, 0x00FFE9A0), null, Shader.TileMode.CLAMP
        )
        shimmerPaint.shader = shimmerShader
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val now = SystemClock.uptimeMillis()
        val dt = if (last == 0L) 0.016f else ((now - last) / 1000f).coerceAtMost(0.05f)
        last = now
        if (wantShimmer()) drawShimmer(canvas, w, h, now)
        if (wantSnow()) drawSnow(canvas, w, h, dt, now)
        if (wantPile()) drawPile(canvas, w, h)
        if (wantCandy()) drawCandy(canvas, w, h, now)
        if (wantLights()) drawLights(canvas, w, now)
    }

    // ------------------------------------------------------------ particles

    private fun newFlake(w: Float, h: Float, anywhere: Boolean): Flake {
        val base = (0.8f + UiTheme.snowSize * 0.5f) * d
        return Flake().apply {
            r = base * (0.5f + rnd.nextFloat() * 0.8f)
            x = rnd.nextFloat() * w
            y = if (anywhere) rnd.nextFloat() * h else -r * 2
            vy = (22f + UiTheme.snowSpeed * 16f) * d * (0.6f + r / (base * 1.3f))
            phase = rnd.nextFloat() * 6.28f
            spin = 0.8f + rnd.nextFloat() * 1.6f
            tone = rnd.nextInt(4)
        }
    }

    /** Four-point sparkle, centred on (cx, cy), reaching 2*r in each direction. */
    private fun drawSparkle(canvas: Canvas, cx: Float, cy: Float, r: Float, paint: Paint) {
        path.reset()
        path.moveTo(cx, cy - 2f * r)
        path.quadTo(cx, cy, cx + 2f * r, cy)
        path.quadTo(cx, cy, cx, cy + 2f * r)
        path.quadTo(cx, cy, cx - 2f * r, cy)
        path.quadTo(cx, cy, cx, cy - 2f * r)
        path.close()
        canvas.drawPath(path, paint)
    }

    private fun drawSnow(canvas: Canvas, w: Float, h: Float, dt: Float, now: Long) {
        val target = (if (mode == MENU) UiTheme.snowCount / 3 else UiTheme.snowCount.coerceAtMost(120)).coerceIn(5, 220)
        while (flakes.size < target) flakes.add(newFlake(w, h, true))
        while (flakes.size > target) flakes.removeAt(flakes.size - 1)

        val style = UiTheme.particleStyle
        val color = UiTheme.snowColor
        for (f in flakes) {
            f.y += f.vy * dt
            f.phase += dt * f.spin
            f.x += sin(f.phase) * 14f * d * dt
            if (f.y > h + f.r * 2) {
                val n = newFlake(w, h, false)
                f.x = n.x; f.y = n.y; f.r = n.r; f.vy = n.vy; f.tone = n.tone
            }
            if (f.x < -f.r * 2) f.x = w + f.r else if (f.x > w + f.r * 2) f.x = -f.r

            when (style) {
                1 -> { // gold glitter: twinkling gold sparkles
                    val tw = 0.5f + 0.5f * sin(now / 260.0 + f.phase * 3.0).toFloat()
                    fill.color = goldTones[f.tone]
                    fill.alpha = (70 + 185 * tw).toInt()
                    drawSparkle(canvas, f.x, f.y, f.r * (0.7f + 0.6f * tw), fill)
                }
                2 -> { // stars in the snow colour
                    val tw = 0.5f + 0.5f * sin(now / 340.0 + f.phase * 2.0).toFloat()
                    fill.color = color
                    fill.alpha = (90 + 160 * tw).toInt()
                    drawSparkle(canvas, f.x, f.y, f.r * (0.6f + 0.5f * tw), fill)
                }
                3 -> { // confetti
                    canvas.save()
                    canvas.rotate(f.phase * 57f, f.x, f.y)
                    fill.color = bulbColors[f.tone % bulbColors.size]
                    fill.alpha = 235
                    canvas.drawRect(f.x - f.r, f.y - f.r * 0.55f, f.x + f.r, f.y + f.r * 0.55f, fill)
                    canvas.restore()
                }
                else -> { // snow
                    val a = (130 + 110 * (f.r / (6f * d)).coerceIn(0f, 1f)).toInt()
                    if (f.r > 3.2f * d) {
                        stroke.color = color; stroke.alpha = a; stroke.strokeWidth = (f.r * 0.28f).coerceAtLeast(1f * d)
                        for (i in 0..2) {
                            val ang = (i * 60.0 + f.phase * 20.0) * PI / 180.0
                            val dx = (cos(ang) * f.r * 1.5).toFloat(); val dy = (sin(ang) * f.r * 1.5).toFloat()
                            canvas.drawLine(f.x - dx, f.y - dy, f.x + dx, f.y + dy, stroke)
                        }
                    } else {
                        fill.color = color; fill.alpha = a
                        canvas.drawCircle(f.x, f.y, f.r, fill)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ shimmer, drift, candy cane

    /** A soft golden light band sweeping across, then a short pause. */
    private fun drawShimmer(canvas: Canvas, w: Float, h: Float, now: Long) {
        val sh = shimmerShader ?: return
        val t = (now % 4200L) / 2600f
        if (t > 1f) return
        val x = -shimmerBand + t * (w + shimmerBand)
        shimmerMatrix.reset()
        shimmerMatrix.setTranslate(x, 0f)
        sh.setLocalMatrix(shimmerMatrix)
        canvas.drawRect(0f, 0f, w, h, shimmerPaint)
    }

    private fun drawPile(canvas: Canvas, w: Float, h: Float) {
        val base = h - (if (wantCandy()) 5f * d else 0f)
        fill.color = Color.WHITE; fill.alpha = 225
        path.reset()
        path.moveTo(0f, base)
        var x = 0f
        val step = 6f * d
        while (x <= w + step) {
            val y = base - (4f * d + 3f * d * sin(x / (26f * d)) + 1.5f * d * sin(x / (9f * d)))
            path.lineTo(x, y)
            x += step
        }
        path.lineTo(w + step, base)
        path.close()
        canvas.drawPath(path, fill)
    }

    private fun drawCandy(canvas: Canvas, w: Float, h: Float, now: Long) {
        val bh = 5f * d
        val top = h - bh
        fill.color = Color.WHITE; fill.alpha = 235
        canvas.drawRect(0f, top, w, h, fill)
        fill.color = Color.rgb(220, 40, 48); fill.alpha = 235
        val sw = 10f * d
        val off = (now / 50f) % (sw * 2f)
        var x = -sw * 2f + off
        while (x < w + bh) {
            path.reset()
            path.moveTo(x, h)
            path.lineTo(x + sw, h)
            path.lineTo(x + sw + bh, top)
            path.lineTo(x + bh, top)
            path.close()
            canvas.drawPath(path, fill)
            x += sw * 2f
        }
    }

    // ------------------------------------------------------------ garland + baubles

    private fun swagY(x: Float, swag: Float): Float {
        val t = (x % swag) / swag
        return 5f * d + sin(PI * t).toFloat() * 12f * d
    }

    private fun drawLights(canvas: Canvas, w: Float, now: Long) {
        val spacing = 34f * d
        val n = (w / spacing).toInt().coerceAtLeast(2)
        val step = w / n
        val swag = step * 3
        stroke.color = Color.rgb(20, 70, 36); stroke.alpha = 255; stroke.strokeWidth = 1.5f * d
        var px = 0f; var py = 0f
        for (i in 0..n) {
            val x = i * step
            val y = swagY(x, swag)
            if (i > 0) canvas.drawLine(px, py, x, y, stroke)
            px = x; py = y
        }
        for (i in 0..n) {
            val x = i * step
            val y = swagY(x, swag)
            val tw = 0.5f + 0.5f * sin(now / 300.0 + i * 1.3).toFloat()
            fill.color = bulbColors[i % bulbColors.size]
            fill.alpha = (50 * tw).toInt()
            canvas.drawCircle(x, y + 4f * d, 8f * d, fill)
            fill.alpha = (150 + 105 * tw).toInt()
            canvas.drawCircle(x, y + 4f * d, 3.6f * d, fill)
        }
        if (UiTheme.ornaments) {
            for (i in 1 until n step 3) {
                val x = i * step
                val y = swagY(x, swag)
                val swing = sin(now / 700.0 + i).toFloat() * 2f * d
                val len = (8f + (i % 2) * 6f) * d
                stroke.color = Color.rgb(210, 210, 210); stroke.alpha = 170; stroke.strokeWidth = 1f * d
                canvas.drawLine(x, y, x + swing, y + len, stroke)
                val cx = x + swing
                val cy = y + len + 5f * d
                fill.color = bulbColors[(i / 3) % bulbColors.size]; fill.alpha = 255
                canvas.drawCircle(cx, cy, 5.5f * d, fill)
                fill.color = Color.rgb(255, 215, 64); fill.alpha = 255
                canvas.drawRect(cx - 1.8f * d, cy - 7.2f * d, cx + 1.8f * d, cy - 4.8f * d, fill)
                fill.color = Color.WHITE; fill.alpha = 150
                canvas.drawCircle(cx - 1.8f * d, cy - 1.8f * d, 1.5f * d, fill)
            }
        }
    }
}
