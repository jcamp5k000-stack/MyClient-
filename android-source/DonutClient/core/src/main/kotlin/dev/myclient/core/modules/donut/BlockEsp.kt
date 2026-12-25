package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.Worker
import dev.myclient.core.modules.AirId
import dev.myclient.core.modules.BlockHash
import dev.myclient.core.modules.BlockNames
import dev.myclient.core.modules.BlockScan
import dev.myclient.core.modules.ChunkBytes
import dev.myclient.core.modules.ManualIds
import dev.myclient.core.modules.PacketNames
import dev.myclient.core.modules.Reflect
import io.netty.buffer.ByteBuf
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateBlockPacket
import java.util.concurrent.ConcurrentHashMap

/**
 * Block ESP: boxes around the blocks that matter on DonutSMP, seen through walls and rock.
 *
 * Groups (each has its own switch and colour): diamond, emerald, ancient debris, gold, iron, copper, coal, redstone,
 * lapis, quartz, spawners, obsidian, crying obsidian, TNT, beacons, end portal frames, respawn anchors, plus an
 * `extra` list for any other block name (e.g. `minecraft:sea_lantern, hopper`).
 * Chests, barrels and shulkers are not here: StorageFinder / ShulkerFinder already read those from block entities.
 *
 * Where block ids come from (works with hashed ids on 1.21.80+ AND with the numbered ids DonutSMP uses):
 *  - The server's creative-item list names every block and carries its id, so every group is resolved by NAME from what
 *    the server itself sent. No id table is shipped in the app.
 *  - On hashed servers the ids of simple blocks are also computed, so they work before the list arrives.
 * Every chunk is scanned for ALL groups, so switching a group on later needs no rescan. Chunks are kept for a while, so
 * when the creative list arrives after the first chunks, they are scanned again.
 */
class BlockEsp(private val customOnly: Boolean = false) : Module("BlockEsp", Category.DONUT), EspSource {
    override val alwaysListen get() = true

    /** Used by StorageESP: [text] is a comma separated list of `123`, `123=Name`, `name=123` or block names. */
    internal fun setCustom(text: String, blocks: Int) {
        if (text == manual.value && blocks == range.value) return      // called for every packet: only work when something changed
        val names = text.split(',', ';').map { it.trim() }.filter { it.isNotEmpty() && ManualIds.parse(it).isEmpty() }
        manual.value = text
        extra.value = names.joinToString(",")
        range.value = blocks
    }

    private val range = setting(Setting.Int("blockRange", 256, 16..512))
    private val maxBoxes = setting(Setting.Int("blockMaxBoxes", 300, 10..600))
    private val extra = setting(Setting.Text("extraBlocks", "", pick = 2))                 // any other block names
    /** Ore ESP by hand: block ids you typed, e.g. "123=Diamond, 456, ancient_debris=789". Each gets its own colour; X-ray keeps them visible. */
    private val manual = setting(Setting.Text("manualIds", ""))
    private val cacheChunks = setting(Setting.Int("rememberChunks", 700, 50..1200))

    private class Group(
        val key: String, val label: String, val color: Int,
        val names: List<String>, val computed: Boolean, val s: Setting.Bool,
    )

    private fun g(key: String, label: String, color: Int, on: Boolean, computed: Boolean, vararg names: String) =
        Group(key, label, color, names.toList(), computed, setting(Setting.Bool(key, on)))

    // --- Donut tab block list. computed = simple block with no states, so its hashed id can be calculated here.
    private val groups: List<Group> = listOf(
        g("diamond", "Diamond", 0xFF4DEEEA.toInt(), true, true, "diamond_ore", "deepslate_diamond_ore"),
        g("emerald", "Emerald", 0xFF2EE66B.toInt(), true, true, "emerald_ore", "deepslate_emerald_ore"),
        g("ancientDebris", "Ancient debris", 0xFFC8794A.toInt(), true, true, "ancient_debris"),
        g("gold", "Gold", 0xFFFFD83D.toInt(), false, true, "gold_ore", "deepslate_gold_ore", "nether_gold_ore"),
        g("iron", "Iron", 0xFFD8AF93.toInt(), false, true, "iron_ore", "deepslate_iron_ore"),
        g("copper", "Copper", 0xFFE77C56.toInt(), false, true, "copper_ore", "deepslate_copper_ore"),
        g("coal", "Coal", 0xFF9AA0A6.toInt(), false, true, "coal_ore", "deepslate_coal_ore"),
        g("redstone", "Redstone", 0xFFFF2B2B.toInt(), false, true,
            "redstone_ore", "lit_redstone_ore", "deepslate_redstone_ore", "lit_deepslate_redstone_ore"),
        g("lapis", "Lapis", 0xFF3B6CFF.toInt(), false, true, "lapis_ore", "deepslate_lapis_ore"),
        g("quartz", "Quartz", 0xFFF2F2F2.toInt(), false, true, "quartz_ore"),
        g("spawnerBlocks", "Spawner", 0xFFB45CFF.toInt(), true, true, "mob_spawner", "trial_spawner"),
        g("obsidian", "Obsidian", 0xFF7A3CFF.toInt(), false, true, "obsidian"),
        g("cryingObsidian", "Crying obsidian", 0xFFB02CFF.toInt(), false, true, "crying_obsidian"),
        g("tnt", "TNT", 0xFFFF3030.toInt(), false, false, "tnt"),
        g("beacons", "Beacon", 0xFF7FFFD4.toInt(), true, true, "beacon"),
        g("portalFrames", "Portal frame", 0xFF6BFF8A.toInt(), false, false, "end_portal_frame"),
        g("anchors", "Anchor", 0xFFFF4DF0.toInt(), true, false, "respawn_anchor"),
    )
    private val extraColor = 0xFFFFFFFF.toInt()
    private val manualColors = intArrayOf(0xFFFF5252.toInt(), 0xFF40C4FF.toInt(), 0xFFFFEA00.toInt(), 0xFF69F0AE.toInt(),
        0xFFE040FB.toInt(), 0xFFFFAB40.toInt(), 0xFF18FFFF.toInt(), 0xFFB2FF59.toInt())
    private companion object { const val MAX_PER_CHUNK = 6000 }

    private val chunks = ConcurrentHashMap<Long, ConcurrentHashMap<Long, BlockScan.Hit>>()
    private class Raw(val bytes: ByteArray, val sections: Int, val cx: Int, val cz: Int, val dim: Int)
    private val recent = LinkedHashMap<Long, Raw>(512, 0.75f, true)

    @Volatile private var table: Map<Int, Int> = emptyMap()      // block id -> index into [classNames]
    @Volatile private var classNames: List<Pair<String, Int>> = emptyList()   // label + colour per class index
    @Volatile private var classGroup: IntArray = IntArray(0)     // class index -> group index (-1 = extra)
    @Volatile private var extraSig = ""
    @Volatile private var dimension = 0
    @Volatile private var hashedIds = true
    @Volatile private var chunksRead = 0
    @Volatile private var chunksSkipped = 0
    @Volatile private var subRead = 0
    @Volatile private var parseFail = 0
    @Volatile private var missing: List<String> = emptyList()
    @Volatile private var rescanQueued = false
    @Volatile private var firstLogged = false
    @Volatile private var wrongLogged = false

    private val learnHook: () -> Unit = {
        if (!rescanQueued) {
            rescanQueued = true
            Worker.post { Thread.sleep(250); rescanQueued = false; rebuildTable(); rescanAll() }
        }
    }

    init {
        if (customOnly) cacheChunks.value = 250        // StorageESP's helper: it already keeps its own chunk copies
        rebuildTable()
        BlockNames.onLearned += learnHook
    }

    private fun key(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x3FFFFFFL) shl 38) or ((z.toLong() and 0x3FFFFFFL) shl 12) or (y.toLong() and 0xFFFL)

    private fun ckey(cx: Int, cz: Int): Long = (cx.toLong() shl 32) xor (cz.toLong() and 0xFFFFFFFFL)

    // ---------------------------------------------------------------- which block ids are wanted

    private fun rebuildTable() {
        val t = HashMap<Int, Int>()
        val names = ArrayList<Pair<String, Int>>()
        val groupOf = ArrayList<Int>()
        val miss = ArrayList<String>()

        fun addClass(label: String, color: Int, gi: Int): Int {
            names += label to color; groupOf += gi
            return names.size - 1
        }

        for ((gi, grp) in groups.withIndex()) {
            if (customOnly) break          // StorageESP: only the ids the player typed
            val cls = addClass(grp.label, grp.color, gi)
            var found = 0
            for (n in grp.names) {
                val full = "minecraft:$n"
                val learned = BlockNames.idOf(full)
                if (learned != null) {
                    found++
                    t[learned] = cls
                    if (grp.key == "anchors" && !hashedIds) for (c in 1..4) t[learned + c] = cls     // numbered ids: charge 0..4 follow each other
                }
                if (hashedIds && grp.computed) { t[BlockHash.of(full)] = cls; found++ }
                if (hashedIds && grp.key == "anchors") for (c in 0..4) { t[BlockHash.of(full, mapOf("respawn_anchor_charge" to c))] = cls; found++ }
            }
            if (found == 0) miss += grp.label
        }

        val ex = extra.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        for (raw in ex) {
            val full = if (':' in raw) raw else "minecraft:$raw"
            // a name, a number (123) or name=123
            val typed = raw.substringAfter('=').trim().toIntOrNull()
            val id = typed ?: BlockNames.idOf(full) ?: if (hashedIds) BlockHash.of(full) else null
            if (id == null) { miss += raw; continue }
            val title = if (raw.toIntOrNull() != null) "Block $raw" else full.substringBefore('=').removePrefix("minecraft:")
            t[id] = addClass(title.replace('_', ' ').replaceFirstChar { it.uppercase() }, extraColor, -1)
        }
        // ids typed by hand (manualIds): always on, own colour each
        val typed = ManualIds.parse(manual.value)
        extraSig = extra.value + "|" + manual.value
        for ((i, e) in typed.withIndex()) {
            t[e.first] = addClass(e.second, manualColors[i % manualColors.size], -1)
        }
        ManualIds.setEsp(manual.value)
        classGroup = groupOf.toIntArray()
        classNames = names
        missing = miss
        table = t
    }

    private fun groupEnabled(cls: Int): Boolean {
        val gi = classGroup.getOrNull(cls) ?: return false
        return gi < 0 || groups[gi].s.value
    }

    // ---------------------------------------------------------------- packets

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket -> {
                chunks.clear(); synchronized(recent) { recent.clear() }
                chunksRead = 0; chunksSkipped = 0; subRead = 0; parseFail = 0; firstLogged = false
                dimension = ((Reflect.get(packet, "DimensionId") ?: Reflect.get(packet, "Dimension")) as? Number)?.toInt() ?: 0
                hashedIds = (Reflect.get(packet, "BlockNetworkIdsHashed") as? Boolean) ?: true
                BlockNames.reset()
                AirId.reset(hashedIds)
                rebuildTable()
            }
            is ChangeDimensionPacket -> {
                chunks.clear(); synchronized(recent) { recent.clear() }
                dimension = ((Reflect.get(packet, "Dimension") ?: Reflect.get(packet, "DimensionId")) as? Number)?.toInt() ?: dimension
            }
            is LevelChunkPacket -> readChunk(packet)
            is UpdateBlockPacket -> onUpdate(packet)
            is InventoryContentPacket -> BlockNames.learnAll(Reflect.get(packet, "Contents") as? List<*>)
            is InventorySlotPacket -> BlockNames.learnAll(listOf(Reflect.get(packet, "Item")))
            else -> when (PacketNames.of(packet)) {
                "CreativeContentPacket" -> BlockNames.learnAll(Reflect.get(packet, "Contents") as? List<*>)
                "SubChunkPacket" -> readSubChunks(packet)
                "UpdateSubChunkBlocksPacket" -> readSubBlocks(packet)
                else -> {}
            }
        }
        return false
    }

    private fun onUpdate(packet: UpdateBlockPacket) {
        if (((Reflect.get(packet, "DataLayer") as? Number)?.toInt() ?: 0) != 0) return
        val pos = packet.blockPosition
        change(pos.x, pos.y, pos.z, BlockNames.rid(Reflect.get(packet, "Definition")))
    }

    private fun change(x: Int, y: Int, z: Int, rid: Int?) {
        val ck = ckey(x shr 4, z shr 4)
        val cls = if (rid == null) null else table[rid]
        if (cls == null) { chunks[ck]?.remove(key(x, y, z)); return }
        chunks.getOrPut(ck) { ConcurrentHashMap() }[key(x, y, z)] = BlockScan.Hit(x, y, z, cls)
    }

    private fun readSubBlocks(packet: BedrockPacket) {
        for (e in (Reflect.get(packet, "StandardBlocks") as? List<*>) ?: return) {
            if (e == null) continue
            val pos = Reflect.get(e, "Position") ?: continue
            val x = (Reflect.get(pos, "X") as? Number)?.toInt() ?: continue
            val y = (Reflect.get(pos, "Y") as? Number)?.toInt() ?: continue
            val z = (Reflect.get(pos, "Z") as? Number)?.toInt() ?: continue
            change(x, y, z, BlockNames.rid(Reflect.get(e, "Definition")))
        }
    }

    // ---------------------------------------------------------------- reading chunks

    private fun firstSection(dim: Int) = if (dim == 0) -4 else 0

    private fun readChunk(p: LevelChunkPacket) {
        val sections = (Reflect.get(p, "SubChunksLength") as? Int) ?: return
        val cached = Reflect.get(p, "CachingEnabled") == true
        val requested = Reflect.get(p, "RequestSubChunks") == true
        if (!firstLogged) {
            firstLogged = true
            context.log("BlockEsp: first chunk sections=$sections, blobCache=$cached, subChunkRequests=$requested, hashedIds=$hashedIds")
        }
        if (cached || requested || sections <= 0) { chunksSkipped++; return }
        if (sections > 64) return
        val bytes = ChunkBytes.of(p) ?: return
        if (bytes.size < 16 || bytes.size > 4_000_000) return
        val raw = Raw(bytes, sections, p.chunkX, p.chunkZ, dimension)
        synchronized(recent) {
            recent[ckey(raw.cx, raw.cz)] = raw
            while (recent.size > cacheChunks.value) { val it = recent.entries.iterator(); it.next(); it.remove() }
        }
        Worker.post { scanWhole(raw) }
    }

    private fun scanWhole(raw: Raw) {
        val res = BlockScan.scan(raw.bytes, raw.sections, raw.cx, raw.cz, firstSection(raw.dim), table)
        if (res == null) { parseFail++; return }
        observe(res)
        if (res.hits.size > MAX_PER_CHUNK) {          // wrong ids (they would box the whole chunk): ignore this chunk
            if (!wrongLogged) { wrongLogged = true; context.log("BlockEsp: a chunk matched ${res.hits.size} blocks - some block ids are wrong, ignoring such chunks.") }
            chunks.remove(ckey(raw.cx, raw.cz)); return
        }
        val map = ConcurrentHashMap<Long, BlockScan.Hit>()
        for (h in res.hits) map[key(h.x, h.y, h.z)] = h
        if (map.isEmpty()) chunks.remove(ckey(raw.cx, raw.cz)) else chunks[ckey(raw.cx, raw.cz)] = map
        chunksRead++
    }

    /** Learns whether ids are hashed, and what "air" is when they are numbered. */
    private fun observe(res: BlockScan.Result) {
        if (res.palettes > 0) {
            val hashed = res.sawHashAir || res.sawBig
            if (hashed != hashedIds) {
                hashedIds = hashed
                AirId.reset(hashed)
                context.log("BlockEsp: this server uses ${if (hashed) "hashed" else "numbered"} block ids.")
                rebuildTable()
                Worker.post { rescanAll() }        // the chunks read before this used the wrong kind of id
            }
        }
        res.topUniform?.let { if (!hashedIds) AirId.vote(it) }
    }

    private fun rescanAll() {
        val list = synchronized(recent) { recent.values.toList() }
        for (r in list) scanWhole(r)
    }

    private fun readSubChunks(packet: BedrockPacket) {
        val center = Reflect.get(packet, "CenterPosition") ?: return
        val ccx = (Reflect.get(center, "X") as? Number)?.toInt() ?: return
        val ccy = (Reflect.get(center, "Y") as? Number)?.toInt() ?: return
        val ccz = (Reflect.get(center, "Z") as? Number)?.toInt() ?: return
        val list = Reflect.get(packet, "SubChunks") as? List<*> ?: return
        for (e in list) {
            if (e == null) continue
            val off = Reflect.get(e, "Position") ?: continue
            val ox = (Reflect.get(off, "X") as? Number)?.toInt() ?: continue
            val oy = (Reflect.get(off, "Y") as? Number)?.toInt() ?: continue
            val oz = (Reflect.get(off, "Z") as? Number)?.toInt() ?: continue
            val buf = Reflect.get(e, "Data") as? ByteBuf ?: continue
            val n = buf.readableBytes()
            if (n < 8 || n > 1_000_000) continue
            val bytes = ByteArray(n)
            buf.getBytes(buf.readerIndex(), bytes)
            val cx = ccx + ox
            val sy = ccy + oy
            val cz = ccz + oz
            Worker.post { scanSub(bytes, cx, sy, cz) }
        }
    }

    private fun scanSub(bytes: ByteArray, cx: Int, sy: Int, cz: Int) {
        val res = BlockScan.scan(bytes, 1, cx, cz, sy, table)
        if (res == null) { parseFail++; return }
        observe(res)
        val map = chunks.getOrPut(ckey(cx, cz)) { ConcurrentHashMap() }
        map.keys.removeIf { k -> (((k and 0xFFFL).toInt() shl 20) shr 20) shr 4 == sy }        // forget the old picture of this section
        for (h in res.hits) map[key(h.x, h.y, h.z)] = h
        subRead++
    }

    // ---------------------------------------------------------------- display

    private var cache: List<EspTarget> = emptyList()
    private var cacheAt = 0L

    override fun espTargets(): List<EspTarget> {
        if (!enabled) return emptyList()
        if (extra.value + "|" + manual.value != extraSig) { rebuildTable(); Worker.post { rescanAll() } }
        val now = System.currentTimeMillis()
        if (now - cacheAt > 250) {
            cache = try { build() } catch (t: Throwable) { cache }
            cacheAt = now
        }
        return cache
    }

    private fun build(): List<EspTarget> {
        if (!PlayerState.hasPosition) return emptyList()
        val px = PlayerState.x; val py = PlayerState.y; val pz = PlayerState.z
        val r = range.value.toDouble()
        val r2 = r * r
        val pcx = Math.floor(px).toInt() shr 4
        val pcz = Math.floor(pz).toInt() shr 4
        val cr = (r / 16).toInt() + 1
        val names = classNames
        val picked = ArrayList<Pair<Double, BlockScan.Hit>>()
        for (dx in -cr..cr) for (dz in -cr..cr) {
            val map = chunks[ckey(pcx + dx, pcz + dz)] ?: continue
            for (h in map.values) {
                if (!groupEnabled(h.cls)) continue
                val ddx = h.x + 0.5 - px; val ddy = h.y + 0.5 - py; val ddz = h.z + 0.5 - pz
                val d2 = ddx * ddx + ddy * ddy + ddz * ddz
                if (d2 > r2) continue
                picked += d2 to h
            }
        }
        picked.sortBy { it.first }
        val out = ArrayList<EspTarget>(minOf(picked.size, maxBoxes.value))
        for ((_, h) in picked) {
            if (out.size >= maxBoxes.value) break
            val (label, color) = names.getOrNull(h.cls) ?: continue
            out += EspTarget(label, EspKind.BLOCK, h.x.toDouble(), h.y.toDouble(), h.z.toDouble(),
                h.x + 1.0, h.y + 1.0, h.z + 1.0, color)
        }
        return out
    }

    override fun status(): List<String> {
        val lines = ArrayList<String>()
        lines += "Ids: ${if (hashedIds) "hashed" else "numbered"}, ${BlockNames.size} block ids learned from the server" + (if (BlockNames.size == 0) " (waiting for its item list - rejoin if this stays 0)" else "")
        lines += BlockNames.diag()
        lines += "Chunks read $chunksRead, sub-chunks $subRead, unreadable $parseFail" +
            (if (chunksSkipped > 0) ", $chunksSkipped sent a way I can't read" else "")
        if (!hashedIds && AirId.get() == null) lines += "Learning what air looks like on this server..."
        if (missing.isNotEmpty()) lines += "No id for: ${missing.take(6).joinToString(", ")} (not in the server's list; FindBlockId can add it)"
        var total = 0
        val counts = IntArray(classNames.size)
        for (m in chunks.values) for (h in m.values) { total++; if (h.cls < counts.size) counts[h.cls]++ }
        if (total == 0) { lines += "No matching blocks seen yet."; return lines }
        val top = counts.withIndex().filter { it.value > 0 }.sortedByDescending { it.value }.take(6)
        lines += "$total blocks: " + top.joinToString(", ") { "${classNames[it.index].first} ${it.value}" }
        return lines
    }
}
