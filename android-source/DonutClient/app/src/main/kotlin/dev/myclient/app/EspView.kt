package dev.myclient.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.modules.Esp
import dev.myclient.core.modules.StorageFinder
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Transparent full-screen layer that draws the ESP: outlined boxes (3D wireframe for blocks, rounded 2D for players),
 * soft glow + fill, name tags with distance, and tracers. Allocation-free per frame, and it stops redrawing
 * while nothing on screen is moving, so it costs the game almost nothing when you stand still.
 */
class EspView(
    context: Context,
    private val esp: () -> Esp?,
    private val sources: () -> List<EspSource>,
) : View(context) {

    private val density = resources.displayMetrics.density
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tagBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tagBar = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL) }
    private val distPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.create("sans-serif", Typeface.NORMAL) }
    private val debugPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density; color = Color.WHITE; setShadowLayer(3f * density, 0f, 0f, Color.BLACK)
    }

    // reusable scratch space (nothing below allocates per frame)
    private val edges = FloatArray(48)
    private val BITS = intArrayOf(1, 2, 4)
    private val NEAR = 0.1
    private val FACES = arrayOf(
        intArrayOf(0, 1, 3, 2), intArrayOf(4, 5, 7, 6),      // x min / max
        intArrayOf(0, 1, 5, 4), intArrayOf(2, 3, 7, 6),      // y min / max
        intArrayOf(0, 2, 6, 4), intArrayOf(1, 3, 7, 5),      // z min / max
    )
    private val tmpRect = RectF()
    private val boxRect = RectF()
    private val distTxt = Array(1025) { "${it}m" }
    private val widthCache = HashMap<String, Float>()
    private var widthCacheSize = -1f

    private class Lbl { var text = ""; var dist = 0; var d = 0f; var dy = 0; var cx = 0f; var y = 0f; var a = 0f; var color = 0; val rect = RectF() }
    private val upTxt = Array(300) { "\u25B2$it" }
    private val downTxt = Array(300) { "\u25BC$it" }
    private val byDist = Comparator<Lbl> { x, y -> x.d.compareTo(y.d) }
    private val lblPool = ArrayList<Lbl>()
    private var lblCount = 0
    private var lastDrawn = 0

    // smoothed camera (the game sends position/rotation 20x per second; we draw at a higher rate)
    private var cx = 0.0; private var cy = 0.0; private var cz = 0.0
    private var cyaw = 0.0; private var cpitch = 0.0
    private var camInit = false
    private var settled = false

    // camera basis + projection, filled once per frame
    private var bfx = 0.0; private var bfy = 0.0; private var bfz = 0.0
    private var brx = 0.0; private var brz = 0.0
    private var bux = 0.0; private var buy = 0.0; private var buz = 0.0
    private var focal = 1.0
    private var halfW = 0.0; private var halfH = 0.0

    // sources rebuild their box lists only ~12x per second instead of every frame
    private val cachedAt = HashMap<EspSource, Long>()
    private val cachedList = HashMap<EspSource, List<EspTarget>>()
    private fun targetsOf(src: EspSource, now: Long): List<EspTarget> {
        val last = cachedAt[src]
        if (last == null || now - last >= 80L) {
            cachedList[src] = try { src.espTargets() } catch (t: Throwable) { emptyList() }
            cachedAt[src] = now
        }
        return cachedList[src] ?: emptyList()
    }

    private fun isActive(e: Esp): Boolean = e.enabled || sources().any { (it as? Module)?.enabled == true }

    // ---- redraw only when something changed ----
    private var wasActive = false
    private var lastSig = 0
    private var kx = 0.0; private var ky = 0.0; private var kz = 0.0; private var kyaw = 0.0; private var kpitch = 0.0
    private var drawEma = 2.0          // how long one frame takes to draw (ms); slow frames make the overlay back off

    private fun cameraMoved(e: Esp): Boolean {
        val m = abs(e.camX - kx) > 0.02 || abs(e.camY - ky) > 0.02 || abs(e.camZ - kz) > 0.02 ||
            abs(e.camYaw - kyaw) > 0.1 || abs(e.camPitch - kpitch) > 0.1
        if (m) { kx = e.camX; ky = e.camY; kz = e.camZ; kyaw = e.camYaw; kpitch = e.camPitch }
        return m
    }

    /** A cheap fingerprint of everything that would be drawn: when it is unchanged and the camera is still, nothing needs drawing. */
    private fun targetSig(now: Long, e: Esp): Int {
        var h = 1
        for (source in sources()) {
            if (!e.enabled && (source as? Module)?.enabled != true) continue
            val list = targetsOf(source, now)
            h = h * 31 + list.size
            for (t in list) {
                h = h * 31 + t.label.hashCode()
                h = h * 31 + (t.minX * 4).toInt()
                h = h * 31 + (t.minY * 4).toInt()
                h = h * 31 + (t.minZ * 4).toInt()
            }
        }
        return h
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!isAttachedToWindow) return
            val e = esp()
            if (e != null && e.hasCam && isActive(e)) {
                wasActive = true
                if (e.debug) { invalidate(); postDelayed(this, 100L); return }
                val now = SystemClock.uptimeMillis()
                val moved = cameraMoved(e)
                val sig = targetSig(now, e)
                if (moved || sig != lastSig || !settled) {
                    lastSig = sig
                    invalidate()
                    val fps = e.drawFps.coerceIn(15, 90)
                    // never spend more than about a third of the time drawing: a slow frame lengthens the wait
                    postDelayed(this, maxOf(1000L / fps, (drawEma * 3.0).toLong()))
                } else {
                    postDelayed(this, 80L)       // nothing moved and nothing changed: no redraw at all
                }
            } else {
                if (wasActive) { wasActive = false; invalidate() }      // one last draw clears the old boxes
                postDelayed(this, 400L)
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        post(tick)
    }

    private fun tagWidth(s: String): Float {
        if (widthCacheSize != text.textSize) { widthCache.clear(); widthCacheSize = text.textSize }
        if (widthCache.size > 300) widthCache.clear()
        return widthCache.getOrPut(s) { text.measureText(s) }
    }

    override fun onDraw(canvas: Canvas) {
        val t0 = System.nanoTime()
        drawAll(canvas)
        drawEma = drawEma * 0.85 + ((System.nanoTime() - t0) / 1_000_000.0) * 0.15
    }

    private fun drawAll(canvas: Canvas) {
        val e = esp() ?: return
        if (!isActive(e)) { camInit = false; lastDrawn = 0; return }
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val lineW = UiTheme.espLine * 0.75f * density
        line.strokeWidth = lineW
        glowPaint.strokeWidth = lineW * 3.2f
        text.textSize = UiTheme.espText * density
        distPaint.textSize = UiTheme.espText * 0.82f * density

        if (!e.hasCam) {
            if (e.debug) canvas.drawText("ESP: waiting for your position - join the server and move", 16f * density, 60f * density, debugPaint)
            return
        }

        // ---- smooth the camera ----
        val k = (1.0 - e.smooth / 100.0).coerceIn(0.05, 1.0)
        if (!camInit || abs(e.camX - cx) > 20 || abs(e.camZ - cz) > 20 || abs(e.camY - cy) > 20) {
            cx = e.camX; cy = e.camY; cz = e.camZ; cyaw = e.camYaw; cpitch = e.camPitch; camInit = true
            settled = false
        } else {
            cx += (e.camX - cx) * k; cy += (e.camY - cy) * k; cz += (e.camZ - cz) * k
            val dyaw = ((e.camYaw - cyaw + 540.0) % 360.0 + 360.0) % 360.0 - 180.0
            cyaw += dyaw * k
            cpitch += (e.camPitch - cpitch) * k
            settled = abs(e.camX - cx) < 0.003 && abs(e.camY - cy) < 0.003 && abs(e.camZ - cz) < 0.003 &&
                abs(dyaw) < 0.03 && abs(e.camPitch - cpitch) < 0.03
        }

        halfW = w / 2.0; halfH = h / 2.0
        focal = halfH / tan(Math.toRadians(e.fov) / 2.0)
        val yaw = Math.toRadians(cyaw)
        val pitch = Math.toRadians(cpitch)
        val sy = sin(yaw); val cyw = cos(yaw); val sp = sin(pitch); val cp = cos(pitch)
        // forward, right, up (Minecraft: +X east, +Z south, yaw 0 faces +Z, pitch > 0 looks down)
        bfx = -sy * cp; bfy = -sp; bfz = cyw * cp
        brx = -cyw; brz = -sy
        bux = -sy * sp; buy = cp; buz = cyw * sp

        val glowOn = e.glow && lastDrawn <= 12
        var total = 0
        var drawn = 0
        lblCount = 0
        val nowMs = android.os.SystemClock.uptimeMillis()
        val maxR2 = e.maxRange.toDouble() * e.maxRange
        val fillBase = e.fillOpacity * 255 / 100
        var storageTracerCount = 0                             // same for the storage section's own lines (capped by its tracerMax)
        var tracerCount = 0                                    // how many block tracers were drawn this frame (capped by tracerMax)
        for (source in sources()) {
            if (!e.enabled && (source as? Module)?.enabled != true) continue
            for (t in targetsOf(source, nowMs)) {
                total++
                if (t.kind == EspKind.STORAGE && source is StorageFinder && !source.showBoxes) continue
                if (t.kind == EspKind.PLAYER && !e.showPlayers) continue
                val mx = (t.minX + t.maxX) / 2 - cx; val my = (t.minY + t.maxY) / 2 - cy; val mz = (t.minZ + t.maxZ) / 2 - cz
                val d2 = mx * mx + my * my + mz * mz
                if (d2 > (if (t.wire) maxOf(maxR2, 768.0 * 768.0) else maxR2)) continue      // block boxes (storage, custom ids) follow the module's own range, not this cut-off
                // tracer first, so things behind you or off to the side still get a line pointing at them.
                // Blocks (storage, spawners, shulkers, anchors, custom ids, and every plain wireframe box) follow the block-tracer
                // switch; players, mobs and drops follow the entity one. Wireframe boxes used to be skipped here: that was the bug.
                val blockKind = t.wire || t.kind == EspKind.BLOCK || t.kind == EspKind.STORAGE || t.kind == EspKind.SPAWNER ||
                    t.kind == EspKind.SHULKER || t.kind == EspKind.ANCHOR
                if (t.noTracer) {
                    // helper shape: no line
                } else if (blockKind) {
                    if (source is StorageFinder) {      // the Storage section has its own line switch and limit
                        if (source.tracers && storageTracerCount < source.tracerMax) { drawTracer(canvas, t, mx, my, mz, d2, e, w, h); storageTracerCount++ }
                    } else if (e.blockTracers && tracerCount < e.tracerMax) { drawTracer(canvas, t, mx, my, mz, d2, e, w, h); tracerCount++ }
                } else if (e.showTracers) drawTracer(canvas, t, mx, my, mz, d2, e, w, h)

                // corners in camera space (right, up, depth); corner index = x*4 + y*2 + z
                var anyFront = false
                var i = 0
                for (xi in 0..1) for (yi in 0..1) for (zi in 0..1) {
                    toCam(i, if (xi == 0) t.minX else t.maxX, if (yi == 0) t.minY else t.maxY, if (zi == 0) t.minZ else t.maxZ)
                    if (cd[i] >= NEAR) anyFront = true
                    i++
                }
                if (!anyFront) continue

                // the 12 edges, cut at the near plane so a box you stand next to keeps drawing instead of vanishing
                var ne = 0
                var minX = Float.MAX_VALUE; var maxX = -Float.MAX_VALUE; var minY = Float.MAX_VALUE; var maxY = -Float.MAX_VALUE
                for (a0 in 0 until 8) for (bit in BITS) {
                    if (a0 and bit != 0) continue
                    if (t.wire) {
                        val x = (a0 shr 2) and 1; val y = (a0 shr 1) and 1; val z = a0 and 1
                        val edge = when (bit) { 4 -> EspTarget.edgeBit(0, y, z); 2 -> EspTarget.edgeBit(1, x, z); else -> EspTarget.edgeBit(2, x, y) }
                        if (t.edges and edge == 0) continue
                    }
                    val b0 = a0 or bit
                    if (!clipEdge(a0, b0)) continue
                    edges[ne++] = ex0; edges[ne++] = ey0; edges[ne++] = ex1; edges[ne++] = ey1
                    if (ex0 < minX) minX = ex0; if (ex0 > maxX) maxX = ex0; if (ey0 < minY) minY = ey0; if (ey0 > maxY) maxY = ey0
                    if (ex1 < minX) minX = ex1; if (ex1 > maxX) maxX = ex1; if (ey1 < minY) minY = ey1; if (ey1 > maxY) maxY = ey1
                }
                if (ne == 0) continue
                if (maxX < -w || minX > 2 * w || maxY < -h || minY > 2 * h) continue
                drawn++
                val color = if (t.color != 0) t.color else colorFor(t.kind)
                val a = if (e.distanceFade) (1.0 - sqrt(d2) / 300.0).toFloat().coerceIn(0.45f, 1f) else 1f   // optional fade; off = never lose a far box underground
                line.strokeWidth = lineW * (if (t.kind == EspKind.SPAWNER) 1.7f else 1f)                     // spawners are drawn thicker
                val is2d = e.boxStyle == 1
                val ownFill = t.fillAlpha >= 0                       // e.g. the chunk plate: its own strength, even if the ESP fill switch is off
                val fb = if (ownFill) t.fillAlpha * 255 / 100 else fillBase

                if (t.wire) {                                   // thin coloured outline and nothing else
                    val bw = maxX - minX; val bh = maxY - minY
                    val wa = if (t.stale) 120 else 255          // remembered from an earlier session: fainter
                    val minPx = 9f * density                    // far away the real box is a few pixels: keep a readable square so storage never vanishes at range
                    if (bw < minPx && bh < minPx) {
                        val mx0 = (minX + maxX) / 2f; val my0 = (minY + maxY) / 2f
                        val half = minPx / 2f
                        boxRect.set(mx0 - half, my0 - half, mx0 + half, my0 + half)
                        line.strokeWidth = lineW + 2f * density
                        line.color = Color.BLACK; line.alpha = wa * 150 / 255
                        canvas.drawRect(boxRect, line)
                        line.strokeWidth = lineW * 1.3f
                        line.color = color; line.alpha = wa
                        canvas.drawRect(boxRect, line)
                    } else {
                        if (ownFill && fb > 0 && !t.stale) {            // storage "lights up": translucent sides facing you, under the outline
                            fillPaint.color = color; fillPaint.alpha = (a * fb).toInt()
                            for (f in 0 until 6) {
                                val vis = when (f) {
                                    0 -> cx < t.minX; 1 -> cx > t.maxX
                                    2 -> cy < t.minY; 3 -> cy > t.maxY
                                    4 -> cz < t.minZ; else -> cz > t.maxZ
                                }
                                if (vis) drawFace(canvas, FACES[f])
                            }
                        }
                        line.color = color; line.alpha = wa
                        canvas.drawLines(edges, 0, ne, line)
                    }
                    continue
                }

                if (is2d) {
                    boxRect.set(minX, minY, maxX, maxY)
                    val r = 4f * density
                    if (e.fill || ownFill) { fillPaint.color = color; fillPaint.alpha = (a * fb).toInt(); canvas.drawRoundRect(boxRect, r, r, fillPaint) }
                    line.color = color; line.alpha = (a * 255).toInt()
                    canvas.drawRoundRect(boxRect, r, r, line)
                } else {
                    // translucent sides (only the ones facing you), then the outline: Meteor's "both" shape mode
                    if ((e.fill || ownFill) && fb > 0) {
                        fillPaint.color = color; fillPaint.alpha = (a * fb).toInt()
                        for (f in 0 until 6) {
                            val vis = when (f) {
                                0 -> cx < t.minX; 1 -> cx > t.maxX
                                2 -> cy < t.minY; 3 -> cy > t.maxY
                                4 -> cz < t.minZ; else -> cz > t.maxZ
                            }
                            if (vis) drawFace(canvas, FACES[f])
                        }
                    }
                    if (glowOn) { glowPaint.color = color; glowPaint.alpha = (a * 38).toInt(); canvas.drawLines(edges, 0, ne, glowPaint) }
                    val sw = line.strokeWidth                       // dark rim first so colours read on any background
                    line.color = Color.BLACK; line.alpha = (a * 150).toInt(); line.strokeWidth = sw + 2f * density
                    canvas.drawLines(edges, 0, ne, line)
                    line.strokeWidth = sw
                    line.color = color; line.alpha = (a * 255).toInt()
                    canvas.drawLines(edges, 0, ne, line)
                }

                if (lblCount == lblPool.size) lblPool.add(Lbl())
                lblPool[lblCount++].also {
                    it.text = t.label; it.cx = (minX + maxX) / 2f; it.y = minY; it.a = a; it.color = color
                    it.dist = if (e.distance) sqrt(d2).toInt().coerceIn(0, 1024) else -1
                    it.d = d2.toFloat()
                    it.dy = if (e.heightHint && abs(my) >= 3.0) Math.round(my).toInt() else 0
                }
            }
        }
        if (lblCount > 1) java.util.Collections.sort(lblPool.subList(0, lblCount), byDist)   // nearest tags first
        drawTags(canvas, e.maxLabels)
        lastDrawn = drawn
        if (e.debug) canvas.drawText("ESP  targets: $total  on screen: $drawn  fov ${e.fov.toInt()}${if (settled) "  idle" else ""}", 16f * density, 60f * density, debugPaint)
    }

    // ---- 3D helpers (camera space = right, up, depth; nothing here allocates) ----
    private val cr = DoubleArray(8)
    private val cu = DoubleArray(8)
    private val cd = DoubleArray(8)
    private val pr = DoubleArray(8)
    private val pu = DoubleArray(8)
    private val pd = DoubleArray(8)
    private val qr = DoubleArray(8)
    private val qu = DoubleArray(8)
    private val qd = DoubleArray(8)
    private val facePath = android.graphics.Path()
    private var ex0 = 0f; private var ey0 = 0f; private var ex1 = 0f; private var ey1 = 0f

    private fun toCam(i: Int, x: Double, y: Double, z: Double) {
        val dx = x - cx; val dy = y - cy; val dz = z - cz
        cd[i] = dx * bfx + dy * bfy + dz * bfz
        cr[i] = dx * brx + dz * brz
        cu[i] = dx * bux + dy * buy + dz * buz
    }

    private fun sx(r: Double, d: Double): Float = (halfW + r / d * focal).toFloat().coerceIn(-20000f, 20000f)
    private fun sy(u: Double, d: Double): Float = (halfH - u / d * focal).toFloat().coerceIn(-20000f, 20000f)

    /** Cuts the edge a-b at the near plane and projects it into ex0..ey1. False when the whole edge is behind you. */
    private fun clipEdge(a: Int, b: Int): Boolean {
        var ar = cr[a]; var au = cu[a]; var ad = cd[a]
        var br = cr[b]; var bu = cu[b]; var bd = cd[b]
        if (ad < NEAR && bd < NEAR) return false
        if (ad < NEAR) { val t = (NEAR - ad) / (bd - ad); ar += (br - ar) * t; au += (bu - au) * t; ad = NEAR }
        else if (bd < NEAR) { val t = (NEAR - bd) / (ad - bd); br += (ar - br) * t; bu += (au - bu) * t; bd = NEAR }
        ex0 = sx(ar, ad); ey0 = sy(au, ad); ex1 = sx(br, bd); ey1 = sy(bu, bd)
        return true
    }

    /** Fills one box side (4 corners), clipped against the near plane. Uses [fillPaint]. */
    private fun drawFace(canvas: Canvas, c: IntArray) {
        var n = 4
        for (k in 0 until 4) { pr[k] = cr[c[k]]; pu[k] = cu[c[k]]; pd[k] = cd[c[k]] }
        // Sutherland-Hodgman against depth >= NEAR
        var m = 0
        for (k in 0 until n) {
            val j = (k + 1) % n
            val kin = pd[k] >= NEAR; val jin = pd[j] >= NEAR
            if (kin) { qr[m] = pr[k]; qu[m] = pu[k]; qd[m] = pd[k]; m++ }
            if (kin != jin) {
                val t = (NEAR - pd[k]) / (pd[j] - pd[k])
                qr[m] = pr[k] + (pr[j] - pr[k]) * t; qu[m] = pu[k] + (pu[j] - pu[k]) * t; qd[m] = NEAR; m++
            }
        }
        n = m
        if (n < 3) return
        facePath.rewind()
        for (k in 0 until n) {
            val x = sx(qr[k], qd[k]); val y = sy(qu[k], qd[k])
            if (k == 0) facePath.moveTo(x, y) else facePath.lineTo(x, y)
        }
        facePath.close()
        canvas.drawPath(facePath, fillPaint)
    }

    /**
     * Line from the tracer origin (crosshair, bottom or top of the screen) to the centre of a box, with a dark rim so it reads on
     * any background. Behind you it points the way the box is, ending near the screen edge.
     */
    private fun drawTracer(canvas: Canvas, t: EspTarget, mx: Double, my: Double, mz: Double, d2: Double, e: Esp, w: Float, h: Float) {
        val depth = mx * bfx + my * bfy + mz * bfz
        val right = mx * brx + mz * brz
        val up = mx * bux + my * buy + mz * buz
        // Bad/stale coordinates must never turn into screen-spanning radial lines.
        if (!depth.isFinite() || !right.isFinite() || !up.isFinite() || !d2.isFinite()) return
        val cxs = w / 2f; val cys = h / 2f
        val ox = cxs
        val oy = when (e.tracerFrom) { 0 -> cys; 1 -> h - 6f * density; else -> 6f * density }
        val tx: Float; val ty: Float
        if (depth >= NEAR) {
            val px = halfW + right / depth * focal
            val py = halfH - up / depth * focal
            if (!px.isFinite() || !py.isFinite() || px < -w || px > w * 2.0 || py < -h || py > h * 2.0) return
            tx = px.toFloat()
            ty = py.toFloat()
        } else {
            val len = sqrt(right * right + up * up)
            if (len < 1e-6) return
            val reach = minOf(w, h) * 0.42f
            tx = cxs + (right / len).toFloat() * reach
            ty = cys - (up / len).toFloat() * reach
        }
        val color = if (t.color != 0) t.color else colorFor(t.kind)
        val a = if (e.distanceFade) (1.0 - sqrt(d2) / 300.0).toFloat().coerceIn(0.45f, 1f) else 1f
        if (!tx.isFinite() || !ty.isFinite()) return
        val ex = tx.coerceIn(-w, w * 2f); val ey = ty.coerceIn(-h, h * 2f)
        val width = e.tracerWidth * density * 0.9f
        line.strokeWidth = width + 2f * density
        line.color = Color.BLACK; line.alpha = (a * 130).toInt()
        canvas.drawLine(ox, oy, ex, ey, line)
        line.strokeWidth = width
        line.color = color; line.alpha = (a * 255).toInt()
        canvas.drawLine(ox, oy, ex, ey, line)
    }

    private fun drawTags(canvas: Canvas, maxTags: Int) {
        val padX = 5f * density
        val barW = 0f
        val tagH = text.textSize + 7f * density
        val r = 5f * density
        var placed = 0
        for (i in 0 until lblCount) {
            if (placed >= maxTags) break
            val l = lblPool[i]
            val labelW = tagWidth(l.text)
            val dText = if (l.dist >= 0) distTxt[l.dist] else null
            val dW = if (dText != null) distPaint.measureText(dText) + 5f * density else 0f
            val vText = if (l.dy > 0) upTxt[l.dy.coerceAtMost(299)] else if (l.dy < 0) downTxt[(-l.dy).coerceAtMost(299)] else null
            val vW = if (vText != null) distPaint.measureText(vText) + 5f * density else 0f
            val tw = barW + padX + labelW + dW + vW + padX
            val left = l.cx - tw / 2f
            val top = l.y - tagH - 4f * density
            tmpRect.set(left, top, left + tw, top + tagH)
            var clash = false
            for (k in 0 until placed) if (RectF.intersects(lblPool[k].rect, tmpRect)) { clash = true; break }
            if (clash) continue
            if (placed != i) { val tmp = lblPool[placed]; lblPool[placed] = l; lblPool[i] = tmp }
            l.rect.set(tmpRect)
            placed++
            tagBg.color = 0x90000000.toInt(); tagBg.alpha = (l.a * 144).toInt()
            canvas.drawRoundRect(tmpRect, 2f * density, 2f * density, tagBg)
            val baseline = top + tagH / 2f - (text.ascent() + text.descent()) / 2f
            text.color = Color.WHITE; text.alpha = (l.a * 255).toInt()
            canvas.drawText(l.text, left + barW + padX, baseline, text)
            if (dText != null) {
                distPaint.color = 0xFFB4B4B4.toInt(); distPaint.alpha = (l.a * 230).toInt()
                canvas.drawText(dText, left + barW + padX + labelW + 5f * density, baseline, distPaint)
            }
            if (vText != null) {
                distPaint.color = if (l.dy > 0) 0xFF8FE3FF.toInt() else 0xFFFFC38F.toInt(); distPaint.alpha = (l.a * 240).toInt()
                canvas.drawText(vText, left + barW + padX + labelW + dW + 5f * density, baseline, distPaint)
            }
        }
    }

    private fun colorFor(kind: Int): Int = when (kind) {
        EspKind.STORAGE -> UiTheme.espStorage
        EspKind.PLAYER -> UiTheme.espPlayer
        EspKind.WAYPOINT -> UiTheme.espWaypoint
        EspKind.SPAWNER -> UiTheme.espSpawner
        EspKind.DROP -> UiTheme.espDrop
        EspKind.BASE -> UiTheme.espBase
        EspKind.SHULKER -> UiTheme.espShulker
        EspKind.MOB -> UiTheme.espMob
        EspKind.CHUNK -> UiTheme.espChunk
        EspKind.ANCHOR -> UiTheme.espAnchor
        EspKind.MARKER -> UiTheme.espMarker
        EspKind.BLOCK -> Color.WHITE
        else -> Color.WHITE
    }
}
