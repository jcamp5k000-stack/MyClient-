package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Inv
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.Worker
import dev.myclient.core.modules.BlockHash
import dev.myclient.core.modules.BlockNames
import dev.myclient.core.modules.BlockScan
import dev.myclient.core.modules.ChunkBytes
import dev.myclient.core.modules.PacketNames
import dev.myclient.core.modules.Reflect
import io.netty.buffer.ByteBuf
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelSoundEventPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateBlockPacket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.floor

/**
 * Marks every Respawn Anchor around you (with its charge, 0-4) and warns when one is placed close to you.
 *
 * Where anchors come from:
 *  1. Chunk data. Anchors that were already standing when the chunk loaded are read out of the chunk's block "palette"
 *     (only sections that really contain an anchor are decoded).
 *  2. Block updates: anchors that are placed, charged or broken while you are there.
 *  3. Sounds: charging / using / setting spawn on an anchor plays a sound at its position. That marks it even when
 *     the chunk data could not be read (shown as plain "Anchor", charge unknown).
 *
 * Block ids: servers on Bedrock 1.21.80+ use hashed ids and the hash is computed here. Older servers and proxies
 * (DonutSMP among them) use numbered ids that differ per game version, so the number is learned from the server itself:
 * the creative-item list / your inventory carry the anchor's block id, and placing one confirms it. In numbered ids
 * the five charge states are consecutive numbers (charge 0..4).
 *
 * Chunks that arrive through the blob cache are avoided by Xray's cache switch (the client says "no cache");
 * chunks that arrive as sub-chunk responses are read too.
 */
class AnchorEsp : Module("AnchorEsp", Category.DONUT), EspSource {
    override val alwaysListen get() = true

    private val range = setting(Setting.Int("range", 96, 16..256))
    private val maxBoxes = setting(Setting.Int("maxBoxes", 40, 5..150))
    private val alertPlaced = setting(Setting.Bool("alertPlaced", true))     // action-bar message when one appears near you
    private val alertRange = setting(Setting.Int("alertRange", 24, 4..128))
    private val sounds = setting(Setting.Bool("sounds", true))               // also mark anchors you hear being charged / used

    private class Anchor(val x: Int, val y: Int, val z: Int, val charge: Int)    // charge -1 = heard, not read from a chunk

    private val anchors = ConcurrentHashMap<Long, Anchor>()
    // ids seen at the exact spot where an anchor sound was heard: a fallback when the server never tells us the anchor id
    private val observed: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    // Raw chunks are kept for a while: the anchor id is often learned AFTER the first chunks arrived (you open creative / place
    // an anchor later), and those chunks must be read again then. This was why anchors already standing nearby never showed.
    private class Raw(val bytes: ByteArray, val sections: Int, val cx: Int, val cz: Int, val dim: Int)
    private val recent = LinkedHashMap<Long, Raw>(256, 0.75f, true)
    private fun rescanAll() {
        val list = synchronized(recent) { recent.values.toList() }
        for (r in list) scan(r.bytes, r.sections, r.cx, r.cz, r.dim, null)
    }
    @Volatile private var chargeOf: Map<Int, Int> = emptyMap()
    @Volatile private var dimension = 0
    @Volatile private var hashedIds = true
    private val typedId = setting(Setting.Text("anchorBlockId", ""))   // optional: the server's number for anchors
    @Volatile private var typedSeen = ""
    private val anchorId: Int? get() = typedId.value.trim().toIntOrNull() ?: BlockNames.idOf(ANCHOR)
    @Volatile private var idsBroken = false              // a chunk "contained" implausibly many anchors: the ids are wrong here
    @Volatile private var chunksRead = 0
    @Volatile private var chunksSkipped = 0
    @Volatile private var parseFail = 0
    @Volatile private var subRead = 0
    @Volatile private var heard = 0
    @Volatile private var lastAlert = 0L
    @Volatile private var firstLogged = false
    @Volatile private var creativeLogged = false

    // an anchor item was just used on a block: the block update that follows tells us the anchor's id
    @Volatile private var pendA = 0L
    @Volatile private var pendB = 0L
    @Volatile private var pendAt = 0L

    private companion object {
        const val ANCHOR = "minecraft:respawn_anchor"
        val FX = intArrayOf(0, 0, 0, 0, -1, 1)       // block face -> offset of the block that gets placed
        val FY = intArrayOf(-1, 1, 0, 0, 0, 0)
        val FZ = intArrayOf(0, 0, -1, 1, 0, 0)
    }

    init { rebuildIds() }

    private fun key(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x3FFFFFFL) shl 38) or ((z.toLong() and 0x3FFFFFFL) shl 12) or (y.toLong() and 0xFFFL)

    private fun d(a: Anchor) = PlayerState.dist(a.x + 0.5, a.y + 0.5, a.z + 0.5)

    // ---------------------------------------------------------------- which block ids are anchors

    private fun rebuildIds() {
        val m = HashMap<Int, Int>()
        if (!idsBroken) {
            if (hashedIds) {
                for (c in 0..4) m[BlockHash.of(ANCHOR, mapOf("respawn_anchor_charge" to c))] = c
            }
            val base = anchorId
            if (base != null) {
                if (hashedIds) m[base] = 0                          // (the hash above already covers it; this guards against a different state layout)
                else for (c in 0..4) m[base + c] = c                // numbered ids: the five charge states follow each other
            }
        }
        for (o in observed) m.putIfAbsent(o, -1)           // charge unknown for these
        chargeOf = m
    }

    /** An anchor sound came from (x,y,z): whatever block the chunk data has there IS an anchor state, so remember its id. */
    private fun observeAt(x: Int, y: Int, z: Int) {
        val raw = synchronized(recent) { recent[((x shr 4).toLong() shl 32) xor ((z shr 4).toLong() and 0xFFFFFFFFL)] } ?: return
        val id = BlockScan.idAt(raw.bytes, raw.sections, raw.cx, raw.cz, if (raw.dim == 0) -4 else 0, x, y, z) ?: return
        if (id == BlockHash.AIR || chargeOf.containsKey(id) || observed.size >= 12) return
        observed += id
        rebuildIds()
        context.log("AnchorEsp: learned anchor block id $id from a sound at $x $y $z.")
        Worker.post { rescanAll() }
    }

    private fun learnFrom(list: List<*>?, why: String) {
        if (BlockNames.learnAll(list) > 0) context.log("AnchorEsp: block ids learned from $why.")
    }

    init {
        BlockNames.onLearned += { rebuildIds(); Worker.post { rescanAll() } }
    }

    // ---------------------------------------------------------------- packets

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (typedId.value != typedSeen) { typedSeen = typedId.value; rebuildIds(); Worker.post { rescanAll() } }
        when (packet) {
            is StartGamePacket -> {
                anchors.clear(); chunksRead = 0; chunksSkipped = 0; parseFail = 0; subRead = 0; heard = 0
                firstLogged = false; creativeLogged = false
                synchronized(recent) { recent.clear() }; observed.clear()
                dimension = ((Reflect.get(packet, "DimensionId") ?: Reflect.get(packet, "Dimension")) as? Number)?.toInt() ?: 0
                hashedIds = (Reflect.get(packet, "BlockNetworkIdsHashed") as? Boolean) ?: true
                BlockNames.reset(); idsBroken = false; pendA = 0L
                rebuildIds()
            }
            is ChangeDimensionPacket -> {
                anchors.clear(); synchronized(recent) { recent.clear() }
                dimension = ((Reflect.get(packet, "Dimension") ?: Reflect.get(packet, "DimensionId")) as? Number)?.toInt() ?: dimension
            }
            is LevelChunkPacket -> readChunk(packet)
            is UpdateBlockPacket -> onUpdate(packet)
            is LevelSoundEventPacket -> if (sounds.value) onSound(packet)
            is InventoryContentPacket -> if (anchorId == null) learnFrom(Reflect.get(packet, "Contents") as? List<*>, "your inventory")
            is InventorySlotPacket -> if (anchorId == null) {
                val id = BlockNames.findIn(Reflect.get(packet, "Item"), ANCHOR)
                if (id != null) rebuildIds()
            }
            else -> when (PacketNames.of(packet)) {
                "CreativeContentPacket" -> {
                    val list = Reflect.get(packet, "Contents") as? List<*>
                    if (list == null && !creativeLogged) { creativeLogged = true; context.log("AnchorEsp: couldn't read the creative item list; place one anchor so I can learn its id.") }
                    learnFrom(list, "the creative list")
                }
                "SubChunkPacket" -> readSubChunks(packet)
                "UpdateSubChunkBlocksPacket" -> readSubBlocks(packet)
                "PlaySoundPacket" -> if (sounds.value) onPlaySound(packet)
                else -> {}
            }
        }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        // You used an anchor item on a block: remember where it lands, the server's block update then reveals the id.
        if (packet is InventoryTransactionPacket && anchorId == null) {
            val type = (Reflect.get(packet, "TransactionType") as? Enum<*>)?.name
            val action = (Reflect.get(packet, "ActionType") as? Number)?.toInt() ?: -1
            if (type == "ITEM_USE" && action == 0 && Inv.idOf(Reflect.get(packet, "ItemInHand")) == ANCHOR) {
                val pos = Reflect.get(packet, "BlockPosition") ?: return false
                val x = (Reflect.get(pos, "X") as? Number)?.toInt() ?: return false
                val y = (Reflect.get(pos, "Y") as? Number)?.toInt() ?: return false
                val z = (Reflect.get(pos, "Z") as? Number)?.toInt() ?: return false
                val face = (Reflect.get(packet, "BlockFace") as? Number)?.toInt() ?: -1
                pendA = key(x, y, z)
                pendB = if (face in 0..5) key(x + FX[face], y + FY[face], z + FZ[face]) else pendA
                pendAt = System.currentTimeMillis()
            }
        }
        return false
    }

    private fun onUpdate(packet: UpdateBlockPacket) {
        if (((Reflect.get(packet, "DataLayer") as? Number)?.toInt() ?: 0) != 0) return      // water layer
        val pos = packet.blockPosition
        val rid = BlockNames.rid(Reflect.get(packet, "Definition"))
        if (rid != null && anchorId == null && pendA != 0L && System.currentTimeMillis() - pendAt < 3000) {
            val k = key(pos.x, pos.y, pos.z)
            if ((k == pendA || k == pendB) && rid != BlockHash.AIR) pendA = 0L
        }
        change(pos.x, pos.y, pos.z, rid)
    }

    /** A single block changed: add / update / drop the anchor there. */
    private fun change(x: Int, y: Int, z: Int, rid: Int?) {
        val k = key(x, y, z)
        val charge = if (rid == null) null else chargeOf[rid]
        if (charge == null) { anchors.remove(k); return }
        val isNew = anchors.put(k, Anchor(x, y, z, charge)) == null
        if (isNew && enabled && alertPlaced.value && PlayerState.hasPosition) {
            val dist = PlayerState.dist(x + 0.5, y + 0.5, z + 0.5)
            val now = System.currentTimeMillis()
            if (dist <= alertRange.value && now - lastAlert > 1500) {
                lastAlert = now
                actionBar(context, "\u00a7dAnchor placed \u00a7f${dist.toInt()}m \u00a77($x $y $z)", 60)
            }
        }
    }

    // ---------------------------------------------------------------- sounds

    private fun onSound(p: LevelSoundEventPacket) {
        val n = (p.sound as? Enum<*>)?.name ?: p.sound?.toString() ?: return
        if (!n.startsWith("RESPAWN_ANCHOR")) return
        val pos = p.position
        heardAnchor(floor(pos.x.toDouble()).toInt(), floor(pos.y.toDouble()).toInt(), floor(pos.z.toDouble()).toInt(), n)
    }

    private fun onPlaySound(p: BedrockPacket) {
        val s = (Reflect.get(p, "Sound") as? String)?.lowercase() ?: return
        if ("respawn_anchor" !in s) return
        val pos = Reflect.get(p, "Position") ?: return
        val x = (Reflect.get(pos, "X") as? Number)?.toDouble() ?: return
        val y = (Reflect.get(pos, "Y") as? Number)?.toDouble() ?: return
        val z = (Reflect.get(pos, "Z") as? Number)?.toDouble() ?: return
        heardAnchor(floor(x).toInt(), floor(y).toInt(), floor(z).toInt(), "RESPAWN_ANCHOR_" + s.substringAfterLast('.').uppercase())
    }

    private fun heardAnchor(x: Int, y: Int, z: Int, sound: String) {
        val k = key(x, y, z)
        val old = anchors[k]
        var charge = old?.charge ?: -1
        if (sound.endsWith("CHARGE") && charge in 0..3) charge++
        if (sound.endsWith("DEPLETE") && charge > 0) charge--
        if (old == null) heard++
        if (old == null || old.charge != charge) anchors[k] = Anchor(x, y, z, charge)
    }

    // ---------------------------------------------------------------- reading anchors out of chunk data

    private fun readChunk(p: LevelChunkPacket) {
        val sections = (Reflect.get(p, "SubChunksLength") as? Int) ?: return
        val cached = Reflect.get(p, "CachingEnabled") == true
        val requested = Reflect.get(p, "RequestSubChunks") == true
        if (!firstLogged) {
            firstLogged = true
            context.log("AnchorEsp: first chunk sections=$sections, blobCache=$cached, subChunkRequests=$requested, hashedIds=$hashedIds, anchorId=$anchorId")
        }
        if (sections <= 0 || sections > 64) return
        if (cached || requested) { chunksSkipped++; return }
        if (idsBroken) return
        val bytes = ChunkBytes.of(p) ?: return             // one shared copy, read only
        if (bytes.size < 16 || bytes.size > 4_000_000) return
        val cx = p.chunkX
        val cz = p.chunkZ
        val dim = dimension
        synchronized(recent) {
            recent[(cx.toLong() shl 32) xor (cz.toLong() and 0xFFFFFFFFL)] = Raw(bytes, sections, cx, cz, dim)
            while (recent.size > 400) { val it = recent.entries.iterator(); it.next(); it.remove() }
        }
        Worker.post { scan(bytes, sections, cx, cz, dim, null) }
    }

    private fun readSubChunks(packet: BedrockPacket) {
        val center = Reflect.get(packet, "CenterPosition") ?: return
        val ccx = (Reflect.get(center, "X") as? Number)?.toInt() ?: return
        val ccy = (Reflect.get(center, "Y") as? Number)?.toInt() ?: return
        val ccz = (Reflect.get(center, "Z") as? Number)?.toInt() ?: return
        val list = Reflect.get(packet, "SubChunks") as? List<*> ?: return
        val dim = dimension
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
            Worker.post { scan(bytes, 1, cx, cz, dim, sy) }
        }
    }

    private fun readSubBlocks(packet: BedrockPacket) {
        for (name in listOf("StandardBlocks", "ExtraBlocks")) {
            for (e in (Reflect.get(packet, name) as? List<*>) ?: continue) {
                if (e == null) continue
                val pos = Reflect.get(e, "Position") ?: continue
                val x = (Reflect.get(pos, "X") as? Number)?.toInt() ?: continue
                val y = (Reflect.get(pos, "Y") as? Number)?.toInt() ?: continue
                val z = (Reflect.get(pos, "Z") as? Number)?.toInt() ?: continue
                if (name == "StandardBlocks") change(x, y, z, BlockNames.rid(Reflect.get(e, "Definition")))
            }
        }
    }

    private class Bad : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** Parses one chunk (or one sub-chunk when [onlySy] is set) with both ways a 1-block section can be written. */
    private fun parse(src: ByteArray, sections: Int, cx: Int, cz: Int, dim: Int, onlySy: Int?): Scanner? {
        val table = chargeOf
        for (zeroHasSize in booleanArrayOf(false, true)) {
            val s = Scanner(src, zeroHasSize, table)
            try {
                s.found = s.run(sections, cx, cz, onlySy ?: if (dim == 0) -4 else 0)
                return s
            } catch (_: Bad) {
            }
        }
        return null
    }

    private fun scan(src: ByteArray, sections: Int, cx: Int, cz: Int, dim: Int, onlySy: Int?) {
        var s = parse(src, sections, cx, cz, dim, onlySy)
        if (s == null) { parseFail++; return }
        // Are this server's ids hashed or numbered? A hashed palette always holds the air hash or huge numbers.
        if (s.palettes > 0) {
            val hashed = s.sawHashAir || s.sawBig
            if (hashed != hashedIds) {
                hashedIds = hashed
                rebuildIds()
                context.log("AnchorEsp: this server uses ${if (hashed) "hashed" else "numbered"} block ids.")
                s = parse(src, sections, cx, cz, dim, onlySy) ?: run { parseFail++; return }
                if (onlySy == null) Worker.post { rescanAll() }
            }
        }
        val found = s.found
        if (found.size > 64) {                  // no chunk holds that many anchors: the ids are wrong for this server
            idsBroken = true
            rebuildIds()
            context.log("AnchorEsp: ${found.size} anchors in one chunk - the block ids don't fit this server, switching the id check off.")
            return
        }
        // the chunk (or section) was sent again: forget the old picture of it
        if (onlySy == null) anchors.values.removeIf { (it.x shr 4) == cx && (it.z shr 4) == cz }
        else anchors.values.removeIf { (it.x shr 4) == cx && (it.z shr 4) == cz && (it.y shr 4) == onlySy }
        for (a in found) anchors[key(a.x, a.y, a.z)] = a
        if (onlySy == null) chunksRead++ else subRead++
    }

    private inner class Scanner(val src: ByteArray, val zeroHasSize: Boolean, val table: Map<Int, Int>) {
        var p = 0
        var found: List<Anchor> = emptyList()
        var palettes = 0
        var sawHashAir = false
        var sawBig = false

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

        fun run(sections: Int, cx: Int, cz: Int, minSection: Int): List<Anchor> {
            val out = ArrayList<Anchor>()
            for (s in 0 until sections) {
                var yIndex = s + minSection
                val storages = when (u8()) {
                    9 -> { val c = u8(); yIndex = u8().toByte().toInt(); c }      // version 9: storage count, then the section's y index
                    8 -> u8()
                    1 -> 1
                    else -> throw Bad()
                }
                if (storages < 0 || storages > 4) throw Bad()
                for (st in 0 until storages) {
                    val hdr = u8()
                    if ((hdr and 1) == 0) throw Bad()                   // not the network format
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
                    if (st != 0 || bits == 0) continue                  // only the first storage holds the blocks; a 1-entry section isn't an anchor wall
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
                        val charge = table[palette[idx]] ?: continue
                        // block order inside a section is x, then z, then y
                        out += Anchor(cx * 16 + ((i shr 8) and 15), yIndex * 16 + (i and 15), cz * 16 + ((i shr 4) and 15), charge)
                    }
                }
            }
            return out
        }
    }

    // ---------------------------------------------------------------- display

    override fun espTargets(): List<EspTarget> {
        if (!enabled) return emptyList()
        return anchors.values.map { it to d(it) }.filter { it.second <= range.value }.sortedBy { it.second }.take(maxBoxes.value).map { (a, _) ->
            val label = if (a.charge > 0) "Anchor [${a.charge}]" else "Anchor"
            EspTarget(label, EspKind.ANCHOR, a.x.toDouble(), a.y.toDouble(), a.z.toDouble(), a.x + 1.0, a.y + 1.0, a.z + 1.0)
        }
    }

    override fun status(): List<String> {
        val mode = if (hashedIds) "hashed" else "numbered"
        val lines = ArrayList<String>()
        when {
            idsBroken -> lines += "Block ids don't fit this server (too many 'anchors' in one chunk): id check is off, sounds still work."
            chargeOf.isEmpty() -> lines += "No anchor block id yet ($mode ids). Type respawn_anchor=ID into FindBlockId; until then only anchor sounds show."
            else -> lines += "Anchor ids ready ($mode ids)."
        }
        lines += "Chunks read $chunksRead, sub-chunks $subRead, unreadable $parseFail" +
            (if (chunksSkipped > 0) ", $chunksSkipped sent a way I can't read" else "") + ", heard $heard"
        val all = anchors.values.sortedBy { d(it) }
        if (all.isEmpty()) { lines += "No respawn anchors seen yet."; return lines }
        lines += "${all.size} anchors seen"
        for (a in all.take(8)) lines += "${d(a).toInt()}m  charge ${if (a.charge < 0) "?" else a.charge.toString()}  (${a.x}, ${a.y}, ${a.z})"
        return lines
    }
}
