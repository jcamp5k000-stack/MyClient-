package dev.myclient.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * The Donut Client signature: a strip of icing with drips and sprinkles along the top of the menu.
 * Drawn once (static), so it costs nothing while you play. The glaze takes the menu's accent colour.
 */
class GlazeView(context: Context, private val glaze: Int) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val sprinkle = intArrayOf(0xFFFFFFFF.toInt(), 0xFFFFE066.toInt(), 0xFF6FE7FF.toInt(), 0xFF9DFF8A.toInt(), 0xFFFF6B6B.toInt())

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (20 * d).toInt())

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val top = 2f * d; val band = 8f * d
        paint.style = Paint.Style.FILL
        // icing band + drips of different length (fixed pattern, so every redraw looks the same)
        paint.color = glaze
        rect.set(0f, top, w, top + band); c.drawRoundRect(rect, 4f * d, 4f * d, paint)
        val drips = (w / (34f * d)).toInt().coerceAtLeast(3)
        val gap = w / drips
        val lens = floatArrayOf(7f, 3f, 10f, 5f, 8f, 2.5f, 9f, 4f)
        for (i in 0 until drips) {
            val cx = gap * (i + 0.5f); val r = 3.2f * d; val len = lens[i % lens.size] * d
            path.reset()
            path.addRoundRect(cx - r, top + band - 2f * d, cx + r, top + band + len, r, r, Path.Direction.CW)
            c.drawPath(path, paint)
        }
        // sprinkles on the band
        paint.style = Paint.Style.STROKE; paint.strokeCap = Paint.Cap.ROUND; paint.strokeWidth = 2f * d
        var seed = 7
        var x = 6f * d; var n = 0
        while (x < w - 6f * d) {
            seed = (seed * 31 + 11) and 0x7FFFFFFF
            val ang = Math.toRadians(((seed % 180) - 90).toDouble())
            val dx = (Math.cos(ang) * 3f * d).toFloat(); val dy = (Math.sin(ang) * 1.6f * d).toFloat()
            val cy = top + band / 2f
            paint.color = sprinkle[n % sprinkle.size]
            c.drawLine(x - dx, cy - dy, x + dx, cy + dy, paint)
            x += 13f * d; n++
        }
    }
}
