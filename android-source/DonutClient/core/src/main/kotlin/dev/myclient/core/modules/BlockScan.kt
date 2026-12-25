package dev.myclient.core.modules

import java.util.concurrent.ConcurrentHashMap

/**
 * Reads the block palette of chunk sections and reports every block whose id is in a lookup table.
 * Used by BlockEsp. Works with hashed (1.21.80+) and numbered block ids.
 *
 * Only sections whose palette really contains a wanted id are decoded block by block, so scanning is cheap.
 */
internal object BlockScan {

    class Hit(val x: Int, val y: Int, val z: Int, val cls: Int, val rid: Int = 0)

    class Result(
        val hits: List<Hit>,
        val palettes: Int,
        val sawHashAir: Boolean,
        val sawBig: Boolean,
        /** id of the topmost section when that whole section is one block (sky = air), else null. */
        val topUniform: Int?,
        /** how many different block ids the chunk uses (any section's main layer); needs no block names. */
        val distinct: Int = 0,
    )

    class Bad : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** table: block id -> class number (what the caller wants back in [Hit.cls]). */
    fun scan(src: ByteArray, sections: Int, cx: Int, cz: Int, firstSection: Int, table: Map<Int, Int>): Result? {
        for (zeroHasSize in booleanArrayOf(false, true)) {
            try {
                return Reader(src, zeroHasSize, table).run(sections, cx, cz, firstSection)
            } catch (_: Bad) {
            }
        }
        return null
    }

    /** The block id at one world position of a chunk (null when it can't be read). Used to learn ids from blocks we know are there. */
    fun idAt(src: ByteArray, sections: Int, cx: Int, cz: Int, firstSection: Int, x: Int, y: Int, z: Int): Int? {
        for (zeroHasSize in booleanArrayOf(false, true)) {
            try {
                val r = Reader(src, zeroHasSize, emptyMap())
                r.probeSy = y shr 4
                r.probeI = ((x and 15) shl 8) or ((z and 15) shl 4) or (y and 15)
                r.run(sections, cx, cz, firstSection)
                return r.probeId
            } catch (_: Bad) {
            }
        }
        return null
    }

    /**
     * Air map of a whole chunk: true = air. Index = (y * 16 + z) * 16 + x, with y counted from the chunk's lowest section
     * (so world y = [firstSection] * 16 + y). Sections the chunk doesn't contain stay false (= "not air", treated as solid).
     * Null when the chunk can't be read. [airId] is this server's id for air.
     */
    fun airGrid(src: ByteArray, sections: Int, cx: Int, cz: Int, firstSection: Int, airId: Int): BooleanArray? {
        for (zeroHasSize in booleanArrayOf(false, true)) {
            try {
                val r = Reader(src, zeroHasSize, emptyMap())
                val g = BooleanArray(sections * 16 * 256)
                r.gridAir = g; r.gridAirId = airId; r.gridFirst = firstSection; r.gridH = sections * 16
                r.run(sections, cx, cz, firstSection)
                return g
            } catch (_: Bad) {
            }
        }
        return null
    }

    private class Reader(val src: ByteArray, val zeroHasSize: Boolean, val table: Map<Int, Int>) {
        var gridAir: BooleanArray? = null
        var gridAirId = 0
        var gridFirst = 0
        var gridH = 0
        var probeSy = Int.MIN_VALUE
        var probeI = 0
        var probeId: Int? = null
        var p = 0
        var palettes = 0
        var sawHashAir = false
        var sawBig = false
        var topUniform: Int? = null
        val seen = HashSet<Int>()

        fun need(n: Int) { if (n < 0 || p + n > src.size) throw Bad() }
        fun u8(): Int { need(1); return src[p++].toInt() and 0xFF }
        fun varI(): Int {
            var r = 0
            var shift = 0
            while (true) {
                val c = u8()
                r = r or ((c and 0x7F) shl shift)
                if ((c and 0x80) == 0) return (r ushr 1) xor -(r and 1)
                shift += 7
                if (shift > 28) throw Bad()
            }
        }

        fun run(sections: Int, cx: Int, cz: Int, firstSection: Int): Result {
            val out = ArrayList<Hit>()
            for (s in 0 until sections) {
                var yIndex = s + firstSection
                val storages = when (u8()) {
                    9 -> { val c = u8(); yIndex = u8().toByte().toInt(); c }
                    8 -> u8()
                    1 -> 1
                    else -> throw Bad()
                }
                if (storages < 0 || storages > 4) throw Bad()
                for (st in 0 until storages) {
                    val hdr = u8()
                    if ((hdr and 1) == 0) throw Bad()
                    val bits = hdr shr 1
                    val perWord = when (bits) {
                        0 -> 0; 1 -> 32; 2 -> 16; 3 -> 10; 4 -> 8; 5 -> 6; 6 -> 5; 8 -> 4; 16 -> 2
                        else -> throw Bad()
                    }
                    val wordBytes = if (bits == 0) 0 else ((4096 + perWord - 1) / perWord) * 4
                    need(wordBytes)
                    val wordsAt = p
                    p += wordBytes
                    val explicitSize = !(bits == 0 && !zeroHasSize)
                    val n = if (explicitSize) varI() else 1
                    if (n < 1 || n > 4096) throw Bad()
                    val palette = IntArray(n) { varI() }
                    palettes++
                    for (id in palette) {
                        if (id == BlockHash.AIR) sawHashAir = true
                        if (id < 0 || id > 100_000) sawBig = true
                    }
                    if (st == 0 && yIndex == probeSy) {
                        if (bits == 0) probeId = palette[0]
                        else {
                            val at = wordsAt + (probeI / perWord) * 4
                            val w = (src[at].toInt() and 0xFF) or ((src[at + 1].toInt() and 0xFF) shl 8) or
                                ((src[at + 2].toInt() and 0xFF) shl 16) or ((src[at + 3].toInt() and 0xFF) shl 24)
                            val idx = (w ushr ((probeI % perWord) * bits)) and ((1 shl bits) - 1)
                            if (idx < n) probeId = palette[idx]
                        }
                    }
                    if (st == 0) for (id in palette) seen += id
                    val g = gridAir
                    if (g != null && st == 0) {          // air map requested (TunnelEsp)
                        val base = (yIndex - gridFirst) * 16
                        if (base >= 0 && base + 16 <= gridH) {
                            if (bits == 0) {
                                if (palette[0] == gridAirId) java.util.Arrays.fill(g, base * 256, (base + 16) * 256, true)
                            } else {
                                val gm = (1 shl bits) - 1
                                for (i in 0 until 4096) {
                                    val at = wordsAt + (i / perWord) * 4
                                    val w = (src[at].toInt() and 0xFF) or ((src[at + 1].toInt() and 0xFF) shl 8) or
                                        ((src[at + 2].toInt() and 0xFF) shl 16) or ((src[at + 3].toInt() and 0xFF) shl 24)
                                    val idx = (w ushr ((i % perWord) * bits)) and gm
                                    if (idx < n && palette[idx] == gridAirId) g[((base + (i and 15)) * 16 + ((i shr 4) and 15)) * 16 + ((i shr 8) and 15)] = true
                                }
                            }
                        }
                    }
                    if (st != 0) continue
                    if (bits == 0) {
                        if (s == sections - 1) topUniform = palette[0]
                        // a whole section made of one block: a wanted block there is a solid wall, not worth boxes
                        continue
                    }
                    if (table.isEmpty()) continue
                    var hit = false
                    for (id in palette) if (id in table) { hit = true; break }
                    if (!hit) continue
                    val mask = (1 shl bits) - 1
                    for (i in 0 until 4096) {
                        val at = wordsAt + (i / perWord) * 4
                        val w = (src[at].toInt() and 0xFF) or ((src[at + 1].toInt() and 0xFF) shl 8) or
                            ((src[at + 2].toInt() and 0xFF) shl 16) or ((src[at + 3].toInt() and 0xFF) shl 24)
                        val idx = (w ushr ((i % perWord) * bits)) and mask
                        if (idx >= n) continue
                        val cls = table[palette[idx]] ?: continue
                        // block order inside a section is x, then z, then y
                        out += Hit(cx * 16 + ((i shr 8) and 15), yIndex * 16 + (i and 15), cz * 16 + ((i shr 4) and 15), cls, palette[idx])
                    }
                }
            }
            return Result(out, palettes, sawHashAir, sawBig, topUniform, seen.size)
        }
    }
}

/**
 * The block id of "air" on this server. With hashed ids it is a constant; with numbered ids it differs per game version,
 * so it is found by looking at the sky: the top section of a chunk is nearly always one single block, and that block is air.
 */
internal object AirId {
    private val votes = ConcurrentHashMap<Int, Int>()
    @Volatile var hashed = true
    @Volatile private var best = BlockHash.AIR

    /** Air id to use now, or null while it isn't known yet (numbered ids, not enough chunks seen). */
    fun get(): Int? = ManualIds.air ?: if (hashed) BlockHash.AIR else if (votes.getOrDefault(best, 0) >= 3) best else null

    fun reset(hashedIds: Boolean) {
        hashed = hashedIds
        votes.clear()
        best = BlockHash.AIR
    }

    fun vote(id: Int) {
        val n = votes.merge(id, 1) { a, b -> a + b } ?: return
        if (n > votes.getOrDefault(best, 0)) best = id
    }
}
