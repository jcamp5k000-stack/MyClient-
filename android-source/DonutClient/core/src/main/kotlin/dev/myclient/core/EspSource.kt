package dev.myclient.core

/**
 * A box to draw on screen. Coordinates are world coordinates (min/max corners).
 * kind: see [EspKind].
 */
class EspTarget(
    val label: String, val kind: Int,
    val minX: Double, val minY: Double, val minZ: Double,
    val maxX: Double, val maxY: Double, val maxZ: Double,
    /** ARGB colour for this box; 0 = use the colour of its [kind]. */
    val color: Int = 0,
    /** Plain thin wireframe: no fill, glow, name tag or tracer. */
    val wire: Boolean = false,
    /** For [wire] boxes: which of the 12 edges to draw, one bit per [edgeBit]. */
    val edges: Int = 0xFFF,
    /** 0..100 = this box uses its own fill strength instead of the ESP module's; -1 = use the module's. */
    val fillAlpha: Int = -1,
    /** No tracer line for this box (used for helper shapes such as a beam). */
    val noTracer: Boolean = false,
    /** Remembered from an earlier session (its chunk is not loaded now, so it may have changed): drawn fainter. */
    val stale: Boolean = false,
) {
    companion object {
        /** Edge running along [axis] (0 = x, 1 = y, 2 = z); [u], [v] = its min/max side (0/1) on the other two axes, in x-y-z order. */
        fun edgeBit(axis: Int, u: Int, v: Int) = 1 shl (axis * 4 + u * 2 + v)
    }
}

/** Implemented by modules that can give the ESP overlay something to draw. */
interface EspSource {
    fun espTargets(): List<EspTarget>
}

/** Look of an ESP box. The overlay picks the colour and outline style from this. */
object EspKind {
    const val STORAGE = 0
    const val PLAYER = 1
    const val WAYPOINT = 2
    const val SPAWNER = 3
    const val DROP = 4
    const val BASE = 5
    const val SHULKER = 6
    const val MOB = 7
    const val CHUNK = 8
    const val ANCHOR = 9
    const val MARKER = 10
    const val BLOCK = 11
}
