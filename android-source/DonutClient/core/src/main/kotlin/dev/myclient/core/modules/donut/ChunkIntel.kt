package dev.myclient.core.modules.donut

import dev.myclient.core.modules.BlockHash
import dev.myclient.core.modules.BlockNames
import dev.myclient.core.modules.BlockScan
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * What a loaded chunk really contains, counted from its block data (nothing is guessed or invented).
 *
 * Blocks are grouped by how they show up in the real world:
 *  - STRONG: blocks that never generate naturally and that villages / mineshafts do not use either (glass, concrete, hoppers,
 *    pistons, observers, redstone lamps, TNT, beacons...). A handful of these is a player build.
 *  - SOFT: blocks that players use a lot but that villages and mineshafts also contain (planks, bricks, crafting tables, bookshelves).
 *    They only add a little, and only next to STRONG blocks, so a village or a mineshaft is not flagged.
 *  - VALUABLE: storage blocks of valuables (diamond / emerald / gold / iron / netherite blocks, beacons).
 *  - OBSIDIAN: counted on its own (a handful is a lava pool, dozens is a wall).
 *  - ORE: diamond / emerald ores and ancient debris, counted so an unusually rich chunk stands out.
 *
 * Block ids come from the names the server taught us, plus the computed ids when the server uses hashed block ids.
 * A block with several states (hopper facing...) is listed with all of its states. A name this game version does not use is simply
 * never found, which can only miss something, never invent something.
 *
 * "Below deepslate" = below y=0: nothing in that layer is built by the world generator except mineshafts and ancient cities,
 * whose blocks (planks, fences, rails, deepslate bricks, sculk...) are in no list above.
 */
internal object ChunkIntel {

    const val SOFT = 0
    const val STRONG = 1
    const val VALUABLE = 2
    const val OBSIDIAN = 3
    const val ORE = 4

    class Cell(
        val cx: Int, val cz: Int,
        val soft: Int, val strong: Int, val strongKinds: Int, val deepStrong: Int,
        val valuable: Int, val obsidian: Int, val oreScore: Double,
        /** Box around the strong / valuable / obsidian blocks: minX, minY, minZ, maxX, maxY, maxZ (null if there are none). */
        val box: IntArray?,
        val at: Long,
    )

    private class Cls(val cat: Int, val name: String, val weight: Double)

    @Volatile private var table: Map<Int, Int> = emptyMap()
    @Volatile private var classes: List<Cls> = emptyList()
    @Volatile var hashed = true
    @Volatile var tableSize = 0
        private set

    /** Bumped when a chunk's result changes, so the finder knows to recompute. */
    val version = AtomicInteger(0)
    val cells = ConcurrentHashMap<Long, Cell>()

    private val colors = listOf("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
        "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black")
    private val woods = listOf("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "bamboo", "crimson", "warped", "pale_oak")

    /** A block name and the state combinations it can appear with (empty = no states). */
    private class Def(val name: String, val cat: Int, val weight: Double, val states: List<Map<String, Any>> = emptyList())

    private fun facing(extra: String, extraIsString: Boolean = false, key: String = "facing_direction"): List<Map<String, Any>> {
        val out = ArrayList<Map<String, Any>>()
        for (f in 0..5) for (b in booleanArrayOf(false, true)) out += mapOf(key to f, extra to b)
        return out
    }

    private fun defs(): List<Def> {
        val d = ArrayList<Def>()
        for (c in colors) {
            d += Def("${c}_stained_glass", STRONG, 1.0)
            d += Def("${c}_stained_glass_pane", STRONG, 0.5)
            d += Def("${c}_concrete", STRONG, 1.0)
            d += Def("${c}_concrete_powder", STRONG, 0.6)
        }
        d += Def("glass", STRONG, 1.0)
        d += Def("redstone_lamp", STRONG, 1.5)
        d += Def("lit_redstone_lamp", STRONG, 1.5)
        d += Def("redstone_block", STRONG, 1.5)
        d += Def("tnt", STRONG, 2.0, listOf(false, true).flatMap { a -> listOf(false, true).map { u -> mapOf("explode_bit" to a, "allow_underwater_bit" to u) } })
        d += Def("enchanting_table", STRONG, 2.0)
        d += Def("hopper", STRONG, 1.5, facing("toggle_bit"))
        d += Def("dropper", STRONG, 1.5, facing("triggered_bit"))
        d += Def("dispenser", STRONG, 1.5, facing("triggered_bit"))
        d += Def("observer", STRONG, 1.5, facing("powered_bit", key = "minecraft:facing_direction"))
        d += Def("piston", STRONG, 1.5, (0..5).map { mapOf("facing_direction" to it) })
        d += Def("sticky_piston", STRONG, 1.5, (0..5).map { mapOf("facing_direction" to it) })

        d += Def("diamond_block", VALUABLE, 1.5)
        d += Def("emerald_block", VALUABLE, 1.5)
        d += Def("gold_block", VALUABLE, 1.0)
        d += Def("netherite_block", VALUABLE, 2.0)
        d += Def("iron_block", VALUABLE, 0.6)
        d += Def("beacon", VALUABLE, 3.0)

        d += Def("obsidian", OBSIDIAN, 1.0)

        d += Def("diamond_ore", ORE, 1.0)
        d += Def("deepslate_diamond_ore", ORE, 1.0)
        d += Def("emerald_ore", ORE, 1.0)
        d += Def("deepslate_emerald_ore", ORE, 1.0)
        d += Def("ancient_debris", ORE, 1.5)

        for (w in woods) d += Def("${w}_planks", SOFT, 1.0)
        d += Def("brick_block", SOFT, 1.0)
        d += Def("crafting_table", SOFT, 1.0)
        d += Def("bookshelf", SOFT, 1.0)
        return d
    }

    /** Rebuilds the id table from what the server has taught us so far (call when block names are learned or a world starts). */
    @Synchronized
    fun rebuild() {
        val t = HashMap<Int, Int>()
        val cl = ArrayList<Cls>()
        for (def in defs()) {
            val full = "minecraft:${def.name}"
            val idx = cl.size
            var found = false
            BlockNames.idOf(full)?.let { t[it] = idx; found = true }
            if (hashed) {
                if (def.states.isEmpty()) { t[BlockHash.of(full)] = idx; found = true }
                else for (s in def.states) { runCatching { t[BlockHash.of(full, s)] = idx; found = true } }
            }
            // a class is kept even when no id is known yet, so class numbers stay stable
            cl += Cls(def.cat, def.name, def.weight)
        }
        classes = cl
        table = t
        tableSize = t.size
    }

    fun clear() { cells.clear(); version.incrementAndGet() }

    /**
     * Reads one chunk. Returns how many different blocks the chunk uses (the "variety" the finder also needs), or -1 when the
     * chunk could not be read. The result for the chunk is stored in [cells].
     */
    fun scan(bytes: ByteArray, sections: Int, cx: Int, cz: Int, first: Int): Int {
        if (table.isEmpty()) rebuild()
        val res = BlockScan.scan(bytes, sections, cx, cz, first, table) ?: return -1
        val cls = classes
        var soft = 0; var strong = 0; var deepStrong = 0; var valuable = 0; var obsidian = 0
        var ore = 0.0
        val kinds = HashSet<Int>()
        var minX = Int.MAX_VALUE; var minY = Int.MAX_VALUE; var minZ = Int.MAX_VALUE
        var maxX = Int.MIN_VALUE; var maxY = Int.MIN_VALUE; var maxZ = Int.MIN_VALUE
        for (h in res.hits) {
            val c = cls.getOrNull(h.cls) ?: continue
            when (c.cat) {
                SOFT -> soft++
                STRONG -> { strong++; kinds += h.cls; if (h.y < 0) deepStrong++ }
                VALUABLE -> valuable++
                OBSIDIAN -> obsidian++
                ORE -> { ore += c.weight; continue }
            }
            if (c.cat != SOFT) {
                if (h.x < minX) minX = h.x; if (h.x > maxX) maxX = h.x
                if (h.y < minY) minY = h.y; if (h.y > maxY) maxY = h.y
                if (h.z < minZ) minZ = h.z; if (h.z > maxZ) maxZ = h.z
            }
        }
        val key = (cx.toLong() shl 32) xor (cz.toLong() and 0xFFFFFFFFL)
        if (soft == 0 && strong == 0 && valuable == 0 && obsidian == 0 && ore == 0.0) {
            if (cells.remove(key) != null) version.incrementAndGet()
        } else {
            if (cells.size > 20_000) cells.clear()
            val box = if (minX == Int.MAX_VALUE) null else intArrayOf(minX, minY, minZ, maxX, maxY, maxZ)
            cells[key] = Cell(cx, cz, soft, strong, kinds.size, deepStrong, valuable, obsidian, ore, box, System.currentTimeMillis())
            version.incrementAndGet()
        }
        return res.distinct
    }
}
