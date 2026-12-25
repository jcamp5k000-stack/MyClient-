package dev.myclient.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View

/**
 * The Christmas version of the menu header: a snow cap with soft drips, holly sprigs with red berries and little gold stars.
 * Static (drawn once per size), so it costs nothing while you play. Used instead of the icing strip by the festive presets.
 */
class FestiveView(context: Context) : View(context) {
    private val d = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val rect = RectF()

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), (24 * d).toInt())

    private fun leaf(c: Canvas, x: Float, y: Float, len: Float, wd: Float, deg: Float, color: Int) {
        c.save(); c.translate(x, y); c.rotate(deg)
        path.reset()
        path.moveTo(0f, 0f)
        path.quadTo(len * 0.5f, -wd, len, 0f)
        path.quadTo(len * 0.5f, wd, 0f, 0f)
        paint.style = Paint.Style.FILL; paint.color = color
        c.drawPath(path, paint)
        // centre vein
        paint.style = Paint.Style.STROKE; paint.strokeWidth = 0.8f * d; paint.color = 0x55000000
        c.drawLine(len * 0.08f, 0f, len * 0.9f, 0f, paint)
        c.restore()
    }

    private fun star(c: Canvas, x: Float, y: Float, r: Float, color: Int) {
        path.reset()
        path.moveTo(x, y - r); path.lineTo(x + r * 0.28f, y - r * 0.28f); path.lineTo(x + r, y); path.lineTo(x + r * 0.28f, y + r * 0.28f)
        path.lineTo(x, y + r); path.lineTo(x - r * 0.28f, y + r * 0.28f); path.lineTo(x - r, y); path.lineTo(x - r * 0.28f, y - r * 0.28f)
        path.close()
        paint.style = Paint.Style.FILL; paint.color = color
        c.drawPath(path, paint)
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val top = 2f * d
        val band = 8f * d
        paint.style = Paint.Style.FILL

        // snow cap: a soft blue-grey underside first, then the white band and its drips on top
        paint.color = 0x33000000
        rect.set(0f, top + 1.5f * d, w, top + band + 1.5f * d); c.drawRoundRect(rect, 4f * d, 4f * d, paint)
        paint.color = 0xFFF6FAFF.toInt()
        rect.set(0f, top, w, top + band); c.drawRoundRect(rect, 4f * d, 4f * d, paint)
        val drips = (w / (30f * d)).toInt().coerceAtLeast(4)
        val gap = w / drips
        val lens = floatArrayOf(6f, 3f, 9f, 4.5f, 7f, 2.5f, 8f, 3.5f)
        for (i in 0 until drips) {
            val cx = gap * (i + 0.5f); val r = 3f * d; val len = lens[i % lens.size] * d
            path.reset()
            path.addRoundRect(cx - r, top + band - 2f * d, cx + r, top + band + len, r, r, Path.Direction.CW)
            paint.color = 0xFFF6FAFF.toInt()
            c.drawPath(path, paint)
        }

        // holly sprigs, evenly spaced; little gold stars in between
        val sprigs = (w / (84f * d)).toInt().coerceAtLeast(2)
        val sg = w / sprigs
        for (i in 0 until sprigs) {
            val cx = sg * (i + 0.5f)
            val cy = top + band * 0.55f
            leaf(c, cx - 1f * d, cy, 12f * d, 4.4f * d, 200f, 0xFF1F7A3E.toInt())
            leaf(c, cx + 1f * d, cy, 12f * d, 4.4f * d, -20f, 0xFF2E9B52.toInt())
            leaf(c, cx, cy, 10f * d, 3.8f * d, 250f, 0xFF248A47.toInt())
            val br = 2.3f * d
            for ((ox, oy) in listOf(-1.6f to -1.2f, 1.8f to -0.4f, 0f to 2f)) {
                paint.style = Paint.Style.FILL; paint.color = 0xFFD32F2F.toInt()
                c.drawCircle(cx + ox * d, cy + oy * d, br, paint)
                paint.color = 0xCCFFFFFF.toInt()
                c.drawCircle(cx + ox * d - 0.7f * d, cy + oy * d - 0.8f * d, br * 0.32f, paint)
            }
            if (i < sprigs - 1) star(c, cx + sg / 2f, cy, 2.6f * d, 0xFFFFD54F.toInt())
        }
    }
}
