package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.StorageIndex
import dev.myclient.core.Worker
import dev.myclient.core.modules.donut.BlockEsp
import io.netty.buffer.ByteBuf
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.BlockEntityDataPacket
import org.cloudburstmc.protocol.bedrock.packet.BlockEventPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.ContainerOpenPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateBlockPacket
import java.util.concurrent.ConcurrentHashMap

/**
 * Remembers storage blocks (chests, barrels, shulkers, hoppers...) and highlights them.
 * Collects even while switched off.
 *
 * Three independent sources, so a chest is found even when one of them fails (DonutSMP sometimes sends no block entity):
 *  1. Block entities: every chunk ends with the block entities of that chunk (exact type and position).
 *  2. The block data itself: the chunk's block palette is scanned for chest / barrel / shulker ... block ids. The ids are
 *     computed (hashed servers), read from the server's item list (numbered servers) and LEARNED from the chests that
 *     source 1 reported, so every chest state (facing, open, waterlogged...) ends up known.
 *  3. Live changes: block updates (a chest placed or broken), chest-open animations and containers you open yourself.
 * A chunk that is sent again replaces what was remembered for it, so broken storage disappears.
 * Chests you opened yourself are drawn grey ("looted").
 */
class StorageFinder : Module("StorageESP", Category.RENDER), EspSource {

    override val alwaysListen get() = true

    // ---- what to draw: plain storage only
    private val chests = setting(Setting.Bool("chests", true))             // chests + trapped chests (a double chest = one box)
    private val enderChests = setting(Setting.Bool("enderChests", true))
    private val showShulkers = setting(Setting.Bool("shulkers", true))
    private val barrels = setting(Setting.Bool("barrels", true))
    private val showSpawners = setting(Setting.Bool("spawners", true))
    private val furnaces = setting(Setting.Bool("furnaces", false))        // furnace, blast furnace, smoker, brewing stand
    private val hoppers = setting(Setting.Bool("hoppers", false))          // hopper, dropper, dispenser
    private val range = setting(Setting.Int("rangeBlocks", 512, 16..768))
    // Rendering budget: lower values reduce overlay work in dense bases without changing what is learned.
    private val maxBoxesSetting = setting(Setting.Int("maxBoxes", 600, 100..2000))
    private val refreshMsSetting = setting(Setting.Int("refreshMs", 350, 100..1500))

    // ---- how it is drawn (these used to be in the ESP module's settings)
    private val drawBoxes = setting(Setting.Bool("drawBoxes", true))                      // draw the storage boxes at all
    private val tracersSetting = setting(Setting.Bool("tracers", false))                   // lines to storage, spawners and shulkers
    private val tracerMaxSetting = setting(Setting.Int("tracerMax", 12, 1..100))          // only the nearest N lines, so a big base is not a wall of lines
    private val fillBoxes = setting(Setting.Bool("fill", true))                           // translucent sides, so storage really lights up
    private val fillStrength = setting(Setting.Int("fillStrength", 22, 0..100))
    val showBoxes: Boolean get() = drawBoxes.value
    val tracers: Boolean get() = tracersSetting.value
    val tracerMax: Int get() = tracerMaxSetting.value
    /**
     * DonutSMP only sends chunks about 4 chunks around you unless the game asks for more. When this is above 0 the relay raises
     * the render distance your game asks the server for (never lowers it). The server still decides what it grants: see status.
     */
    private val extendRadius = setting(Setting.Int("extendRadius", 16, 0..48))
    private val blockScan = setting(Setting.Bool("blockScan", true))       // also find storage from the block data (catches chests the server sent no block entity for)
    private val markOpened = setting(Setting.Bool("markOpened", true))     // chests you opened turn grey
    /** Storage remembered from an earlier visit is drawn faint until you see it again. Off = only what you see now. Remembered blocks closer than 48 blocks are never drawn: the game should have shown them already. */
    private val showRemembered = setting(Setting.Bool("showRemembered", false))
    /** Your own blocks: ids like `54` or `54=Name`, or block names like `sea_lantern`, separated by commas. */
    private val customIds = setting(Setting.Text("customIds", "", pick = 2))

    /** Block scanner for [customIds]; block entities only cover real containers. */
    private val custom = BlockEsp(customOnly = true)
    private fun engine(): BlockEsp {
        if (!custom.enabled) {
            custom.context = context
            custom.setEnabledQuiet(true)
        }
        custom.setCustom(customIds.value, range.value)
        return custom
    }

    private val storageIds = setOf(
        "Chest", "EnderChest", "Barrel", "ShulkerBox", "Hopper", "Dispenser", "Dropper",
        "Furnace", "BlastFurnace", "Smoker", "BrewingStand", "MobSpawner", "CopperChest"
    )
    private val openableTypes = setOf("CONTAINER", "HOPPER", "FURNACE", "BLAST_FURNACE", "SMOKER", "DISPENSER", "DROPPER", "BREWING_STAND")

    // ---------------------------------------------------------------- which block ids mean "storage"

    private class Kind(val type: String, val names: List<String>)

    private val dyes = listOf("white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray",
        "cyan", "purple", "blue", "brown", "green", "red", "black")
    private val copperChestNames = listOf("copper_chest", "exposed_copper_chest", "weathered_copper_chest", "oxidized_copper_chest",
        "waxed_copper_chest", "waxed_exposed_copper_chest", "waxed_weathered_copper_chest", "waxed_oxidized_copper_chest")

    private val kinds: List<Kind> = listOf(
        Kind("Chest", listOf("chest", "trapped_chest")),
        Kind("CopperChest", copperChestNames),
        Kind("EnderChest", listOf("ender_chest")),
        Kind("Barrel", listOf("barrel")),
        Kind("ShulkerBox", listOf("undyed_shulker_box") + dyes.map { it + "_shulker_box" }),
        Kind("MobSpawner", listOf("mob_spawner")),
        Kind("Furnace", listOf("furnace", "lit_furnace")),
        Kind("BlastFurnace", listOf("blast_furnace", "lit_blast_furnace")),
        Kind("Smoker", listOf("smoker", "lit_smoker")),
        Kind("BrewingStand", listOf("brewing_stand")),
        Kind("Hopper", listOf("hopper")),
        Kind("Dispenser", listOf("dispenser")),
        Kind("Dropper", listOf("dropper")),
    )

    /**
     * Every block id (hash) a block name can have on a hashed server. A wrong guess costs nothing (no other block has that
     * hash); the ids that are missed are learned from real chests, see [learnFrom].
     */
    private fun hashes(name: String): List<Int> {
        val full = "minecraft:$name"
        val out = ArrayList<Int>()
        out += BlockHash.of(full)
        val dirs = listOf("north", "south", "east", "west")
        fun facing(extra: String? = null) {
            for (f in 0..5) {
                if (extra == null) out += BlockHash.of(full, mapOf("facing_direction" to f))
                else for (b in listOf(true, false)) out += BlockHash.of(full, mapOf("facing_direction" to f, extra to b))
            }
        }
        fun cardinal() { for (d in dirs) out += BlockHash.of(full, mapOf("minecraft:cardinal_direction" to d)) }
        when {
            name.endsWith("chest") -> { facing(); cardinal() }
            name == "barrel" -> facing("open_bit")
            name == "hopper" -> facing("toggle_bit")
            name == "dispenser" || name == "dropper" -> facing("triggered_bit")
            name.endsWith("furnace") || name.endsWith("smoker") -> { facing(); cardinal() }
            name == "brewing_stand" -> for (a in listOf(true, false)) for (b in listOf(true, false)) for (c in listOf(true, false))
                out += BlockHash.of(full, mapOf("brewing_stand_slot_a_bit" to a, "brewing_stand_slot_b_bit" to b, "brewing_stand_slot_c_bit" to c))
        }
        return out
    }

    @Volatile private var table: Map<Int, Int> = emptyMap()           // block id -> index into [kinds]
    @Volatile private var hashedIds = true
    @Volatile private var dimension = 0
    private val learnedIds = ConcurrentHashMap<Int, String>()          // block id -> storage type, learned from block entities
    private val badIds: MutableSet<Int> = ConcurrentHashMap.newKeySet() // learned ids that turned out to be a common block: never learned again
    private val seenIds = ConcurrentHashMap<Int, Int>()                // times an unknown id sat under a block entity
    private class Raw(val bytes: ByteArray, val sections: Int, val cx: Int, val cz: Int, val first: Int, val single: Boolean)
    private val recent = LinkedHashMap<Long, Raw>(256, 0.75f, true)
    @Volatile private var rescanQueued = false
    @Volatile private var forceRescan = false
    private val opened: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val probed: MutableSet<Long> = ConcurrentHashMap.newKeySet()   // positions already read to learn a block id from (once each)
    @Volatile private var chunksRead = 0
    @Volatile private var chunksBad = 0
    @Volatile private var noDataChunks = 0    // chunks sent cached / as sub-chunk requests: no block data inside, only block entities can be read
    @Volatile private var subRead = 0
    @Volatile private var askedRadius = 0      // what your game asked for
    @Volatile private var sentRadius = 0       // what we asked the server for instead
    @Volatile private var grantedRadius = -1   // what the server answered (-1 = no answer yet)
    @Volatile private var farthestChunk = 0    // farthest chunk (in chunks) a chunk has arrived from this session
    @Volatile private var deepFound = 0       // storage found below y=0 (deepslate level)
    @Volatile private var fromBlocks = 0      // storage found by the block data that no block entity reported
    @Volatile private var wrongLogged = false

    private val learnHook: () -> Unit = { queueRescan() }

    init {
        rebuildTable()
        BlockNames.onLearned += learnHook
    }

    private fun pk(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x3FFFFFFL) shl 38) or ((z.toLong() and 0x3FFFFFFL) shl 12) or (y.toLong() and 0xFFFL)

    private fun ckey(cx: Int, cz: Int): Long = (cx.toLong() shl 32) xor (cz.toLong() and 0xFFFFFFFFL)

    private fun firstSection(dim: Int) = if (dim == 0) -4 else 0

    private fun rebuildTable() {
        val t = HashMap<Int, Int>()
        for ((ci, k) in kinds.withIndex()) for (n in k.names) {
            BlockNames.idOf("minecraft:$n")?.let { t[it] = ci }
            if (hashedIds) for (h in hashes(n)) t[h] = ci
        }
        for ((rid, type) in learnedIds) {
            val ci = kinds.indexOfFirst { it.type == type }
            if (ci >= 0) t[rid] = ci
        }
        table = t
    }

    /** New ids were learned: rebuild the id table and read the remembered chunks again (a moment later, so a burst of names is one rescan). */
    private fun queueRescan() {
        if (rescanQueued) return
        rescanQueued = true
        Worker.post {
            Thread.sleep(250)
            rescanQueued = false
            val before = table
            rebuildTable()
            if (table != before || forceRescan) { forceRescan = false; rescanAll() }     // same ids as before = nothing new to find
        }
    }

    private fun r2(d: Int): Long = d.toLong() * d

    private fun rescanAll() {
        val epoch = StorageIndex.epoch.get()
        val list = synchronized(recent) { recent.values.toList() }
        val pcx = (PlayerState.x.toInt()) shr 4; val pcz = (PlayerState.z.toInt()) shr 4
        // nearest chunks first, so what is around you is fixed before what is far away
        for (r in list.sortedBy { val dx = r2(it.cx - pcx); val dz = r2(it.cz - pcz); dx + dz }) parseChunk(r, epoch)
    }

    private fun remember(type: String, x: Int, y: Int, z: Int, generic: Boolean) {
        StorageIndex.put(type, x, y, z, overwrite = !generic)
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (!enabled || packet !is RequestChunkRadiusPacket) return false
        val want = extendRadius.value
        val asked = packet.radius
        askedRadius = asked
        if (want <= 0 || asked >= want) { sentRadius = asked; return false }
        // The relay forwards the game's ORIGINAL bytes, so changing `packet` would do nothing: send an edited copy and drop the original.
        val copy = RequestChunkRadiusPacket()
        Reflect.copyBean(packet, copy)
        Hands.setNum(copy, "Radius", want.toLong())
        Hands.setNum(copy, "MaxRadius", maxOf(want, (Hands.getNum(packet, "MaxRadius") ?: 0L).toInt()).toLong())
        sentRadius = want
        context.sendToServer(copy)
        return true
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (PacketNames.of(packet) == "ChunkRadiusUpdatedPacket") {
            grantedRadius = (Reflect.get(packet, "Radius") as? Number)?.toInt() ?: grantedRadius
        }
        // collects even with no ids typed yet, so a new id shows up in chunks you already loaded
        // (only when ids are typed: the engine keeps its own copy of every chunk, which is wasted memory and CPU otherwise)
        if (customIds.value.isNotBlank()) runCatching { engine().onClientBound(packet) }
        // New world / dimension: forget everything from the old one.
        if (packet is StartGamePacket) {
            StorageIndex.save(dimension)
            StorageIndex.clear(); opened.clear(); probed.clear(); synchronized(recent) { recent.clear() }
            learnedIds.clear(); seenIds.clear(); badIds.clear()
            chunksRead = 0; chunksBad = 0; fromBlocks = 0
            hashedIds = (Reflect.get(packet, "BlockNetworkIdsHashed") as? Boolean) ?: true
            dimension = ((Reflect.get(packet, "DimensionId") ?: Reflect.get(packet, "Dimension")) as? Number)?.toInt() ?: 0
            rebuildTable()
            StorageIndex.load(dimension)
        }
        if (packet is ChangeDimensionPacket) {
            StorageIndex.save(dimension)
            StorageIndex.clear(); opened.clear(); synchronized(recent) { recent.clear() }
            dimension = ((Reflect.get(packet, "Dimension") ?: Reflect.get(packet, "DimensionId")) as? Number)?.toInt() ?: dimension
            StorageIndex.load(dimension)
        }
        // Every chunk carries its block entities (chests, barrels...) at the end of its data, and the block data itself.
        if (packet is LevelChunkPacket) {
            try {
                scanChunk(packet)
            } catch (t: Throwable) {
                // never let a strange chunk break the connection
            }
        }
        // Deep sections can arrive separately, with their own chests.
        if (PacketNames.of(packet) == "SubChunkPacket") runCatching { scanSubChunks(packet) }
        // A block was placed / broken / changed.
        if (packet is UpdateBlockPacket) runCatching {
            if (((Reflect.get(packet, "DataLayer") as? Number)?.toInt() ?: 0) == 0) {
                val pos = packet.blockPosition
                changeBlock(pos.x, pos.y, pos.z, BlockNames.rid(Reflect.get(packet, "Definition")))
            }
        }
        if (PacketNames.of(packet) == "UpdateSubChunkBlocksPacket") runCatching { readSubBlocks(packet) }
        // Chests that anyone opens/closes near you play an animation event: that reveals their position.
        // (Bells, pistons and other blocks use the same event, so the block under it is checked first.)
        if (packet is BlockEventPacket && packet.eventType == 1) {
            val pos = packet.blockPosition
            val ex = pos.x; val ey = pos.y; val ez = pos.z
            Worker.post {
                // Event 1 is not unique to chests on every Bedrock server. Only accept it when
                // the remembered chunk positively identifies a storage block; otherwise bells,
                // pistons and custom server blocks can become phantom ESP targets.
                val k = kindAt(ex, ey, ez)
                if (k != null && k >= 0) remember(kinds[k].type, ex, ey, ez, generic = true)
            }
        }
        // Containers you open yourself.
        if (packet is ContainerOpenPacket && packet.type.toString() in openableTypes) {
            val pos = packet.blockPosition
            val entityId = (Reflect.get(packet, "UniqueEntityId") as? Number)?.toLong() ?: -1L
            // a chest minecart / boat / animal has an entity id; a real block is within reach and not at 0,0,0
            if (entityId != -1L || (pos.x == 0 && pos.y == 0 && pos.z == 0) ||
                (PlayerState.hasPosition && dist(pos.x + 0.5, pos.y + 0.5, pos.z + 0.5) > 12.0)) return false
            val kind = when (packet.type.toString()) {
                "FURNACE" -> "Furnace"; "BLAST_FURNACE" -> "BlastFurnace"; "SMOKER" -> "Smoker"
                "HOPPER" -> "Hopper"; "DISPENSER" -> "Dispenser"; "DROPPER" -> "Dropper"
                "BREWING_STAND" -> "BrewingStand"; else -> "Container"
            }
            remember(kind, pos.x, pos.y, pos.z, generic = true)
            opened.add(pk(pos.x, pos.y, pos.z))
            if (kind != "Container") learnAt(kind, pos.x, pos.y, pos.z)
        }
        if (packet is BlockEntityDataPacket) {
            val id = packet.data.getString("id", "")
            if (id in storageIds) {
                val pos = packet.blockPosition
                remember(id, pos.x, pos.y, pos.z, generic = false)
                learnAt(id, pos.x, pos.y, pos.z)
            }
        }
        return false
    }

    // ---------------------------------------------------------------- live block changes

    private fun readSubBlocks(packet: BedrockPacket) {
        for (e in (Reflect.get(packet, "StandardBlocks") as? List<*>) ?: return) {
            if (e == null) continue
            val pos = Reflect.get(e, "Position") ?: continue
            val x = (Reflect.get(pos, "X") as? Number)?.toInt() ?: continue
            val y = (Reflect.get(pos, "Y") as? Number)?.toInt() ?: continue
            val z = (Reflect.get(pos, "Z") as? Number)?.toInt() ?: continue
            changeBlock(x, y, z, BlockNames.rid(Reflect.get(e, "Definition")))
        }
    }

    /** One block changed: storage appears at once (no need to wait for its block entity), anything else removes what we had there. */
    private fun changeBlock(x: Int, y: Int, z: Int, rid: Int?) {
        if (rid == null) return
        val ci = table[rid]
        if (ci != null) {
            if (blockScan.value) StorageIndex.put(kinds[ci].type, x, y, z, overwrite = false)
            return
        }
        // The id is not a known storage id. On a numbered server a storage state we never saw could hide here, so only
        // forget the block when it is clearly something else (air, or a block whose id we know).
        val air = AirId.get()
        val gone = rid == BlockHash.AIR || (air != null && rid == air) || hashedIds || rid in BlockNames.allIds()
        if (gone) StorageIndex.remove(x, y, z)
    }

    private class BeInfo {
        var id = ""
        var x = 0
        var y = 0
        var z = 0
        var got = 0      // bit 0 = id, 1 = x, 2 = y, 3 = z
        var end = 0
    }

    /** Bounds-checked reader for Bedrock "network" NBT (var-int lengths, zig-zag ints). */
    private class Rd(val b: ByteArray, var p: Int) {
        fun u8(): Int {
            if (p >= b.size) throw IllegalStateException("eof")
            return b[p++].toInt() and 0xFF
        }

        fun skip(n: Int) {
            if (n < 0 || p + n > b.size) throw IllegalStateException("skip")
            p += n
        }

        fun varUInt(): Int {
            var r = 0
            var shift = 0
            while (true) {
                val c = u8()
                r = r or ((c and 0x7F) shl shift)
                if ((c and 0x80) == 0) return r
                shift += 7
                if (shift > 28) throw IllegalStateException("varint")
            }
        }

        fun varInt(): Int {
            val u = varUInt()
            return (u ushr 1) xor -(u and 1)
        }

        fun skipVarLong() {
            var shift = 0
            while (true) {
                val c = u8()
                if ((c and 0x80) == 0) return
                shift += 7
                if (shift > 63) throw IllegalStateException("varlong")
            }
        }

        fun str(): String {
            val n = varUInt()
            if (n < 0 || n > 65535 || p + n > b.size) throw IllegalStateException("string")
            val s = String(b, p, n, Charsets.UTF_8)
            p += n
            return s
        }
    }

    private fun readCompound(r: Rd, depth: Int, info: BeInfo?) {
        if (depth > 16) throw IllegalStateException("too deep")
        while (true) {
            val t = r.u8()
            if (t == 0) return
            val name = r.str()
            if (info != null && t == 8 && name == "id") {
                info.id = r.str(); info.got = info.got or 1
            } else if (info != null && t == 3 && name == "x") {
                info.x = r.varInt(); info.got = info.got or 2
            } else if (info != null && t == 3 && name == "y") {
                info.y = r.varInt(); info.got = info.got or 4
            } else if (info != null && t == 3 && name == "z") {
                info.z = r.varInt(); info.got = info.got or 8
            } else {
                skipValue(r, t, depth)
            }
        }
    }

    private fun skipValue(r: Rd, t: Int, depth: Int) {
        when (t) {
            1 -> r.skip(1)
            2 -> r.skip(2)
            3 -> r.varInt()
            4 -> r.skipVarLong()
            5 -> r.skip(4)
            6 -> r.skip(8)
            7 -> r.skip(r.varInt())
            8 -> r.str()
            9 -> {
                val et = r.u8()
                val n = r.varInt()
                if (n < 0 || n > 100000) throw IllegalStateException("list")
                if (n > 0 && et == 0) throw IllegalStateException("list type")
                for (k in 0 until n) skipValue(r, et, depth + 1)
            }
            10 -> readCompound(r, depth + 1, null)
            11 -> {
                val n = r.varInt()
                if (n < 0 || n > 100000) throw IllegalStateException("int array")
                for (k in 0 until n) r.varInt()
            }
            12 -> {
                val n = r.varInt()
                if (n < 0 || n > 100000) throw IllegalStateException("long array")
                for (k in 0 until n) r.skipVarLong()
            }
            else -> throw IllegalStateException("bad tag")
        }
    }

    /** Tries to read one block-entity compound whose body starts at [start]; null if it is not one. */
    private fun parseBlockEntity(b: ByteArray, start: Int): BeInfo? {
        val info = BeInfo()
        val r = Rd(b, start)
        return try {
            readCompound(r, 0, info)
            info.end = r.p
            if (info.got == 15) info else null
        } catch (e: Exception) {
            null
        }
    }

    /** Copies the chunk bytes (cheap) and parses them on the worker thread, so the network thread never stalls. */
    private fun scanChunk(packet: LevelChunkPacket) {
        val bytes = ChunkBytes.of(packet) ?: return    // one shared copy for every module; the game's own buffer is untouched
        val cx = packet.chunkX
        val cz = packet.chunkZ
        val sections = (Reflect.get(packet, "SubChunksLength") as? Int) ?: 0
        val cached = Reflect.get(packet, "CachingEnabled") == true
        val requested = Reflect.get(packet, "RequestSubChunks") == true
        val readable = !cached && !requested && sections in 1..64
        if (!readable) noDataChunks++
        val raw = Raw(bytes, if (readable) sections else 0, cx, cz, firstSection(dimension), false)
        if (readable) synchronized(recent) {
            recent[ckey(cx, cz)] = raw
            while (recent.size > 450) { val it = recent.entries.iterator(); it.next(); it.remove() }
        }
        val epoch = StorageIndex.epoch.get()
        Worker.post { parseChunk(raw, epoch) }
    }

    private fun scanSubChunks(packet: BedrockPacket) {
        fun int(o: Any, n: String) = (Reflect.get(o, n) as? Number)?.toInt()
        val center = Reflect.get(packet, "CenterPosition") ?: return
        val ccx = int(center, "X") ?: return
        val ccy = int(center, "Y") ?: 0
        val ccz = int(center, "Z") ?: return
        val epoch = StorageIndex.epoch.get()
        for (e in (Reflect.get(packet, "SubChunks") as? List<*>) ?: return) {
            val off = Reflect.get(e ?: continue, "Position") ?: continue
            val buf = Reflect.get(e, "Data") as? ByteBuf ?: continue
            val n = buf.readableBytes()
            if (n < 8 || n > 1_000_000) continue
            val bytes = ByteArray(n)
            buf.getBytes(buf.readerIndex(), bytes)
            val cx = ccx + (int(off, "X") ?: continue)
            val sy = ccy + (int(off, "Y") ?: 0)
            val cz = ccz + (int(off, "Z") ?: continue)
            val raw = Raw(bytes, 1, cx, cz, sy, true)
            subRead++
            Worker.post { parseChunk(raw, epoch) }
        }
    }

    private fun parseChunk(raw: Raw, epoch: Int) {
        val bytes = raw.bytes
        val n = bytes.size
        val bes = ArrayList<BeInfo>()
        var i = 0
        while (i < n - 4) {
            // a block entity is a compound with an empty root name: 0x0A 0x00 ...
            if (bytes[i] == 0x0A.toByte() && bytes[i + 1] == 0.toByte()) {
                val be = parseBlockEntity(bytes, i + 2)
                if (be != null && be.id in storageIds && be.y in -64..512 && (be.x shr 4) == raw.cx && (be.z shr 4) == raw.cz) {
                    bes += be
                    i = be.end
                    continue
                }
            }
            i++
        }

        val fresh = ArrayList<StorageIndex.Pt>()
        val have = HashSet<Long>()
        for (be in bes) { fresh += StorageIndex.Pt(be.id, be.x, be.y, be.z); have += pk(be.x, be.y, be.z) }

        // the block data: finds storage that has no block entity, and teaches us the ids of every chest state
        if (raw.sections > 0 && blockScan.value) {
            learnFrom(raw, bes)
            val t = table
            if (t.isNotEmpty()) {
                val res = BlockScan.scan(raw.bytes, raw.sections, raw.cx, raw.cz, raw.first, t)
                if (res == null) chunksBad++
                else {
                    chunksRead++
                    if (res.palettes > 0) {
                        val h = res.sawHashAir || res.sawBig
                        if (h != hashedIds) { hashedIds = h; forceRescan = true; queueRescan() }
                    }
                    // A learned id (not a named one) that fills a chunk with storage, while the chunk has far fewer block entities, is a
                    // wrong id (a common block that was learned by mistake): forget it for good instead of boxing it everywhere.
                    val perId = HashMap<Int, Int>()
                    for (h in res.hits) perId.merge(h.rid, 1) { a, b -> a + b }
                    val bad = perId.filter { (rid, c) -> c > 120 && learnedIds.containsKey(rid) && bes.size * 3 < c }.keys
                    if (bad.isNotEmpty()) {
                        for (rid in bad) { learnedIds.remove(rid); badIds += rid }
                        rebuildTable(); forceRescan = true; queueRescan()
                        context.log("StorageESP: dropped ${bad.size} wrong block id(s) that matched too many blocks.")
                    }
                    val hits = if (bad.isEmpty()) res.hits else res.hits.filter { it.rid !in bad }
                    if (hits.size > MAX_PER_CHUNK) {
                        // wrong ids would box a whole chunk: ignore this chunk's block data
                        if (!wrongLogged) { wrongLogged = true; context.log("StorageESP: a chunk matched ${hits.size} storage blocks - ids look wrong, ignoring such chunks.") }
                    } else for (h in hits) {
                        if (!have.add(pk(h.x, h.y, h.z))) continue
                        fresh += StorageIndex.Pt(kinds[h.cls].type, h.x, h.y, h.z)
                        fromBlocks++
                    }
                }
            }
        }

        if (epoch != StorageIndex.epoch.get()) return      // you changed world while this was queued
        deepFound += fresh.count { it.y < 0 }
        if (StorageIndex.size > MAX_REMEMBERED) StorageIndex.trim(MAX_REMEMBERED, PlayerState.x, PlayerState.z)
        when {
            raw.single -> {
                val lo = raw.first * 16
                mergeRegion(raw, lo, lo + 15, fresh.filter { it.y in lo..(lo + 15) })
            }
            raw.sections > 0 -> mergeRegion(raw, -100000, 100000, fresh)
            else -> for (p in fresh) StorageIndex.put(p.type, p.x, p.y, p.z)
        }
    }

    /**
     * A chunk was sent again. Storage found in it now replaces what was remembered, but a remembered block is only dropped when the
     * chunk really shows something else there (air, or a block we know). Before, everything not re-found was wiped, so a chest that
     * was seen through a block-entity packet / chest animation (or in a state the id table does not know yet) vanished for good
     * whenever its chunk was sent again - that was "sometimes it doesn't highlight the chest at all".
     */
    private fun mergeRegion(raw: Raw, yMin: Int, yMax: Int, fresh: List<StorageIndex.Pt>) {
        val out = ArrayList<StorageIndex.Pt>(fresh)
        val have = HashSet<Long>()
        for (p in fresh) have += pk(p.x, p.y, p.z)
        var probes = 0
        for (old in StorageIndex.pointsIn(raw.cx, raw.cz, yMin, yMax)) {
            if (pk(old.x, old.y, old.z) in have) continue
            if (probes < 64) { probes++; if (isGone(raw, old)) continue }
            out += old
        }
        StorageIndex.replaceRegion(raw.cx, raw.cz, yMin, yMax, out)
    }

    /** True only when this chunk shows that the remembered storage block is not there any more. Unreadable = keep it. */
    private fun isGone(raw: Raw, p: StorageIndex.Pt): Boolean {
        if (raw.sections <= 0) return false
        val rid = BlockScan.idAt(raw.bytes, raw.sections, raw.cx, raw.cz, raw.first, p.x, p.y, p.z) ?: return false
        if (table.containsKey(rid)) return false
        val air = AirId.get()
        return rid == BlockHash.AIR || (air != null && rid == air) || hashedIds || rid in BlockNames.allIds()
    }

    /** Remembers [rid] as a block id of storage type [type]. Returns true when it is new. [strict] = the position came from an event, not from this chunk's own block entity. */
    private fun learnRid(rid: Int, type: String, strict: Boolean): Boolean {
        if (learnedIds.size >= 200 || learnedIds.containsKey(rid) || rid in badIds) return false
        val known = rid in BlockNames.allIds()                       // a block we already know by name: only believe it after several sightings
        if (strict && known) return false
        val seen = seenIds.merge(rid, 1) { a, b -> a + b } ?: 1
        // Require repeated sightings even when the server item list is populated: one bad NBT candidate must not teach a common block as storage.
        val needed = when { strict -> 2; else -> 3 }
        if (seen < needed) return false
        learnedIds[rid] = type
        return true
    }

    /**
     * What the chunk we remember has at this position: the index into [kinds] when it is a storage block, [UNKNOWN_ID] when the
     * id is one we do not know yet (an unlearned chest state on a numbered server), -1 when it is a block we know is not storage,
     * null when we cannot tell (the chunk was sent without block data).
     */
    private fun kindAt(x: Int, y: Int, z: Int): Int? {
        val raw = synchronized(recent) { recent[ckey(x shr 4, z shr 4)] } ?: return null
        if (raw.sections <= 0) return null
        val rid = BlockScan.idAt(raw.bytes, raw.sections, raw.cx, raw.cz, raw.first, x, y, z) ?: return null
        table[rid]?.let { return it }
        val air = AirId.get()
        if (rid == BlockHash.AIR || (air != null && rid == air)) return -1
        return if (!hashedIds && rid !in BlockNames.allIds()) UNKNOWN_ID else -1
    }

    /** A chest-like block was reported at this position (animation, container, block entity packet): read its block id from the chunk we remembered. */
    private fun learnAt(type: String, x: Int, y: Int, z: Int) {
        if (!blockScan.value) return
        val k = pk(x, y, z)
        if (probed.size > 5000) probed.clear()
        if (!probed.add(k)) return
        val raw = synchronized(recent) { recent[ckey(x shr 4, z shr 4)] } ?: return
        if (raw.sections <= 0) return
        Worker.post {
            val rid = BlockScan.idAt(raw.bytes, raw.sections, raw.cx, raw.cz, raw.first, x, y, z) ?: return@post
            val air = AirId.get()
            if (rid == BlockHash.AIR || (air != null && rid == air) || table.containsKey(rid)) return@post
            if (learnRid(rid, type, strict = true)) queueRescan()
        }
    }

    /**
     * Looks at the block that really sits under some block entities and remembers its id as that storage type. After the
     * same unknown id was seen twice it joins the id table and the remembered chunks are read again.
     */
    private fun learnFrom(raw: Raw, bes: List<BeInfo>) {
        if (bes.isEmpty() || learnedIds.size >= 200) return
        val air = AirId.get()
        var probes = 0
        var added = false
        for (be in bes) {
            if (probes >= 24) break
            probes++
            val rid = BlockScan.idAt(raw.bytes, raw.sections, raw.cx, raw.cz, raw.first, be.x, be.y, be.z) ?: continue
            if (rid == BlockHash.AIR || (air != null && rid == air)) continue
            if (table.containsKey(rid)) continue
            if (learnRid(rid, be.id, strict = false)) added = true
        }
        if (added) queueRescan()
    }

    // ---------------------------------------------------------------- clean ESP output

    private class Item(val type: String, val x: Int, val y: Int, val z: Int, val live: Boolean = true)

    private fun wanted(t: String): Boolean = when (t) {
        "Chest", "Container", "CopperChest" -> chests.value
        "EnderChest" -> enderChests.value
        "Barrel" -> barrels.value
        "ShulkerBox" -> showShulkers.value
        "MobSpawner" -> showSpawners.value
        "Furnace", "BlastFurnace", "Smoker", "BrewingStand" -> furnaces.value
        "Hopper", "Dispenser", "Dropper" -> hoppers.value
        else -> false
    }

    private fun kindOf(t: String) = when (t) {
        "MobSpawner" -> EspKind.SPAWNER
        "ShulkerBox" -> EspKind.SHULKER
        else -> EspKind.STORAGE
    }

    /** Own colour for types that have no colour in the style menu (0 = the colour of its kind). */
    private fun colorOf(t: String): Int = when (t) {
        "EnderChest" -> 0xFF9B6BFF.toInt()
        "Barrel" -> 0xFFC89B5E.toInt()
        "CopperChest" -> 0xFFE77C56.toInt()
        "Furnace", "BlastFurnace", "Smoker" -> 0xFFFF8A3D.toInt()
        "Hopper", "Dispenser", "Dropper" -> 0xFFA7ADB5.toInt()
        "BrewingStand" -> 0xFFE0A8FF.toInt()
        else -> 0
    }

    private val lootedColor = 0xFF6B7280.toInt()

    private fun pretty(t: String): String = when (t) {
        "MobSpawner" -> "Spawner"
        "ShulkerBox" -> "Shulker"
        "EnderChest" -> "Ender chest"
        "CopperChest" -> "Copper chest"
        "BlastFurnace" -> "Blast furnace"
        "BrewingStand" -> "Brewing stand"
        "Container" -> "Container"
        else -> t
    }

    private fun dist(x: Double, y: Double, z: Double) = PlayerState.dist(x, y, z)

    /** Underground (below y=0, deepslate level) the range is never smaller than 512: caves hide nothing from the box, so far storage must still show. */
    private fun effRange(): Int = if (PlayerState.hasPosition && PlayerState.y < 0.0) maxOf(range.value, 512) else range.value

    // espTargets() runs every frame; the real work is redone only when new chests arrive or twice a second.
    private var cache: List<EspTarget> = emptyList()
    private var cacheAt = 0L
    private var cacheVersion = -1

    private var lastSave = 0L
    private var savedVer = -1

    override fun espTargets(): List<EspTarget> {
        val now = System.currentTimeMillis()
        val ver = StorageIndex.version.get()
        StorageIndex.persist = true
        if (now - lastSave > 20_000L) {                    // storage is remembered per server, so far chests stay known after you leave
            lastSave = now
            if (ver != savedVer) { savedVer = ver; StorageIndex.save(dimension) }
        }
        if (ver != cacheVersion || now - cacheAt > refreshMsSetting.value.toLong()) {
            cache = try { build() } catch (t: Throwable) { cache }      // an error keeps the last good boxes instead of blanking the ESP
            cacheVersion = ver
            cacheAt = now
        }
        return cache
    }

    private fun build(): List<EspTarget> {
        val out = ArrayList<EspTarget>()

        // ---------------- block entities + block data: storage and spawners
        val items = StorageIndex.snapshot()
            .filter { wanted(it.type) }
            .map { Item(it.type, it.x, it.y, it.z, it.live) }
            .filter { dist(it.x + 0.5, it.y + 0.5, it.z + 0.5) <= effRange() }
            // remembered from an earlier visit: only far away (close by, the game should have confirmed or removed it already)
            .filter { it.live || (showRemembered.value && dist(it.x + 0.5, it.y + 0.5, it.z + 0.5) > 48.0) }

        // one wireframe per block; touching blocks of the same type share one outline (a double chest looks like one box)
        val occupied = HashMap<String, HashSet<Triple<Int, Int, Int>>>()
        for (i in items) occupied.getOrPut(pretty(i.type)) { HashSet() } += Triple(i.x, i.y, i.z)
        for (i in items) {
            val same = occupied.getValue(pretty(i.type))
            val looted = markOpened.value && isLooted(i, same)
            out += EspTarget(pretty(i.type), kindOf(i.type), i.x.toDouble(), i.y.toDouble(), i.z.toDouble(),
                i.x + 1.0, i.y + 1.0, i.z + 1.0, if (looted) lootedColor else colorOf(i.type), wire = true, edges = outlineEdges(same, i), stale = !i.live,
                fillAlpha = if (fillBoxes.value && i.live) fillStrength.value else -1)
        }

        // nearest first, capped so a huge base cannot stall the overlay
        val result = ArrayList(out
            .sortedBy { dist((it.minX + it.maxX) / 2, (it.minY + it.maxY) / 2, (it.minZ + it.maxZ) / 2) }
            .take(maxBoxesSetting.value))

        // custom ids, drawn the same way (skipping blocks already boxed above)
        if (customIds.value.isNotBlank()) {
            val taken = result.mapTo(HashSet()) { Triple(it.minX.toInt(), it.minY.toInt(), it.minZ.toInt()) }
            val found = engine().espTargets()
            val same = found.groupBy { it.label }.mapValues { (_, list) ->
                list.mapTo(HashSet()) { Triple(it.minX.toInt(), it.minY.toInt(), it.minZ.toInt()) }
            }
            for (t in found) {
                val at = Item(t.label, t.minX.toInt(), t.minY.toInt(), t.minZ.toInt())
                if (Triple(at.x, at.y, at.z) in taken) continue
                result += EspTarget(t.label, t.kind, t.minX, t.minY, t.minZ, t.maxX, t.maxY, t.maxZ, t.color,
                    wire = true, edges = outlineEdges(same.getValue(t.label), at))
            }
        }
        return result
    }

    /** You opened this block, or the half of a double chest next to it. */
    private fun isLooted(i: Item, same: Set<Triple<Int, Int, Int>>): Boolean {
        if (opened.isEmpty()) return false
        if (pk(i.x, i.y, i.z) in opened) return true
        for ((dx, dz) in listOf(1 to 0, -1 to 0, 0 to 1, 0 to -1))
            if (Triple(i.x + dx, i.y, i.z + dz) in same && pk(i.x + dx, i.y, i.z + dz) in opened) return true
        return false
    }

    /** An edge is drawn only if none of the three other blocks touching it is in [same] (Apollon-style merged outline). */
    private fun outlineEdges(same: Set<Triple<Int, Int, Int>>, i: Item): Int {
        var mask = 0
        for (axis in 0..2) for (u in 0..1) for (v in 0..1) {
            val du = if (u == 0) -1 else 1
            val dv = if (v == 0) -1 else 1
            fun has(a: Int, b: Int) = when (axis) {
                0 -> Triple(i.x, i.y + a, i.z + b)
                1 -> Triple(i.x + a, i.y, i.z + b)
                else -> Triple(i.x + a, i.y + b, i.z)
            } in same
            if (!has(du, 0) && !has(0, dv) && !has(du, dv)) mask = mask or EspTarget.edgeBit(axis, u, v)
        }
        return mask
    }

    override fun status(): List<String> {
        val all = StorageIndex.snapshot()
        val lines = ArrayList<String>()
        if (extendRadius.value > 0) {
            lines += "Chunk radius: game asked $askedRadius, relay asked ${sentRadius}, server " +
                (if (grantedRadius < 0) "has not answered yet (rejoin so the game asks again)." else "granted $grantedRadius.")
            if (grantedRadius in 0 until extendRadius.value && grantedRadius <= 4)
                lines += "The server caps you at $grantedRadius chunks, so nothing farther is ever sent. The ESP cannot see what the server does not send."
        }
        if (all.isEmpty()) lines += "No storage seen yet."
        else {
            val counts = all.groupingBy { pretty(it.type) }.eachCount().entries
                .sortedByDescending { it.value }.joinToString(", ") { "${it.value} ${it.key}" }
            lines += "Seen: $counts"
            all.filter { wanted(it.type) }.sortedBy { dist(it.x + 0.5, it.y + 0.5, it.z + 0.5) }.take(8)
                .forEach { lines += "${pretty(it.type)}  ${dist(it.x + 0.5, it.y + 0.5, it.z + 0.5).toInt()}m  (${it.x}, ${it.y}, ${it.z})" }
        }
        if (blockScan.value) {
            lines += "Block scan: ${if (hashedIds) "hashed" else "numbered"} ids, ${table.size} storage ids known (${learnedIds.size} learned from chests), " +
                "$chunksRead chunks read" + (if (chunksBad > 0) ", $chunksBad unreadable" else "") +
                ", $fromBlocks found by block data only"
        }
        lines += "Render budget: ${maxBoxesSetting.value} boxes; refresh ${refreshMsSetting.value}ms. Lower these if the overlay stutters."
        val old = all.count { !it.live }
        if (old > 0) lines += "Remembered: ${all.size} storage blocks ($old from earlier sessions, drawn faint until you see them again)."
        val deep = all.count { it.y < 0 }
        lines += "Below y=0: $deep remembered (${deepFound} seen). Chunks with no readable block data: $noDataChunks, sub-chunks read: $subRead."
        if (noDataChunks > 20 && subRead == 0) lines += "The server sends chunks in cached / sub-chunk mode that this client does not request itself: only the block entities that come with them are used."
        if (customIds.value.isNotBlank()) lines += engine().status()
        return lines
    }

    private companion object {
        const val MAX_PER_CHUNK = 600
        const val UNKNOWN_ID = -2
        const val MAX_REMEMBERED = 50000
    }
}
