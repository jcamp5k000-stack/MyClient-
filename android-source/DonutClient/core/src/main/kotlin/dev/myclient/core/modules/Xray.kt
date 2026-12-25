package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.Worker
import io.netty.buffer.Unpooled
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.ClientCacheStatusPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import java.io.ByteArrayOutputStream

/**
 * See ores (and optionally chests / spawners / liquids) through solid rock. Local only: the server is never told.
 *
 * How: every chunk the server sends is a list of sections, each with a small "palette" of block ids. This module
 * rewrites that palette so every block that is NOT on the keep-list points at a see-through block instead
 * (barrier = invisible but still solid, so you don't fall through the ground; glass; or air). The block data itself
 * is not touched, so this is cheap. The untouched original of each chunk is remembered, so switching X-ray off (or
 * changing its settings) re-sends the real chunks.
 *
 * Freecam asks this module to be active while the camera is free (Freecam setting "seeThrough"), so the free camera
 * sees through walls even when the X-ray switch is off.
 *
 * Two styles: 0 = "ores" (hide everything except ores / storage / spawners / extras) and 1 = "terrain" (hide only natural
 * terrain - stone, deepslate, dirt, sand, gravel, netherrack... - so every block a player built stays visible). The free
 * camera uses "terrain" by default: that is what shows bases and tunnels through the ground.
 *
 * Block ids: hashed ids (1.21.80+) are computed; numbered ids (DonutSMP) are learned by block NAME from the server's own
 * creative-item list, and "air" is found by looking at the sky of the first chunks. Chunks that come through sub-chunk
 * requests are rewritten too (only the ones that arrive while X-ray is on); the blob cache is switched off.
 */
class Xray : Module("Xray", Category.RENDER) {

    override val alwaysListen get() = true

    /** 0 = barrier (invisible, solid), 1 = glass (see-through, solid), 2 = air (nothing there; you would fall). */
    private val mode = setting(Setting.Int("mode", 0, 0..2, listOf("Barrier", "Glass", "Air")))
    /** 0 = ores (keep list), 1 = terrain (hide natural terrain only). */
    private val style = setting(Setting.Int("style", 0, 0..1, listOf("Ores", "Terrain")))
    private val ores = setting(Setting.Bool("ores", true))
    private val storage = setting(Setting.Bool("storage", true))          // chests, barrels, shulkers, furnaces, ender chests
    private val spawners = setting(Setting.Bool("spawners", true))
    private val liquids = setting(Setting.Bool("liquids", true))          // water + lava stay visible
    private val extra = setting(Setting.Text("extraBlocks", "", pick = 2))          // e.g. "obsidian, tnt, minecraft:end_portal_frame"
    private val cacheChunks = setting(Setting.Int("rememberChunks", 300, 50..900))

    init {
        SeeThrough.refreshHook = { refresh() }
    }

    private class Orig(val template: LevelChunkPacket, val sections: Int, val bytes: ByteArray) {
        @Volatile var hidden = false
    }

    private val store = LinkedHashMap<Long, Orig>(512, 0.75f, true)   // access order: oldest first
    @Volatile private var keep: Set<Int> = emptySet()
    @Volatile private var hide: Set<Int>? = null          // terrain style: ids that become see-through (null = use keep list)
    @Volatile private var replacement = 0     // NO_SOLID = no solid see-through block known yet: hide nothing (never air, or you fall)
    @Volatile private var subRewritten = 0
    @Volatile private var appliedActive = false
    @Volatile private var appliedSig = 0
    @Volatile private var hashedIds = true
    @Volatile private var kindKnown = false          // have we seen a real chunk palette yet (hashed or numbered ids)?
    @Volatile private var warned = false
    @Volatile private var chunksHidden = 0
    @Volatile private var chunksSeen = 0

    // diagnostics: why chunks were NOT rewritten (shown in the module's status lines)
    @Volatile private var skipRequest = 0     // server sends sub-chunks on request / blob cache
    @Volatile private var skipOdd = 0         // unusual section count
    @Volatile private var parseFail = 0       // palette data didn't look like we expect
    @Volatile private var unchanged = 0       // parsed fine, nothing to hide
    @Volatile private var errors = 0
    @Volatile private var lastError = ""
    @Volatile private var firstLogged = false

    /** Style / replacement in force right now: Xray's own settings when it is on, else the free camera's. */
    private fun terrainStyle() = if (enabled) style.value == 1 else SeeThrough.style == 0
    private fun effMode() = if (enabled) mode.value else SeeThrough.mode   // free camera = "air"; third person = barrier / glass

    /** Numbered ids need to know what air looks like first (found from the sky of the first chunks). */
    private fun idsReady() = kindKnown && (hashedIds || AirId.get() != null)

    private fun isActive() = (enabled || SeeThrough.force) && idsReady()

    // ---------------------------------------------------------------- block lists

    private val oreNames = listOf(
        "coal_ore", "iron_ore", "copper_ore", "gold_ore", "redstone_ore", "lit_redstone_ore", "lapis_ore",
        "diamond_ore", "emerald_ore",
        "deepslate_coal_ore", "deepslate_iron_ore", "deepslate_copper_ore", "deepslate_gold_ore",
        "deepslate_redstone_ore", "lit_deepslate_redstone_ore", "deepslate_lapis_ore", "deepslate_diamond_ore",
        "deepslate_emerald_ore", "quartz_ore", "nether_gold_ore", "ancient_debris",
    )

    private val colors = listOf(
        "white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray",
        "light_gray", "cyan", "purple", "blue", "brown", "green", "red", "black",
    )

    private val dirs = listOf("north", "south", "east", "west")

    private val terrainNames = listOf(
        "stone", "deepslate", "cobbled_deepslate", "dirt", "grass_block", "coarse_dirt",
        "rooted_dirt", "podzol", "mycelium", "mud", "clay", "gravel", "sand", "red_sand", "sandstone", "red_sandstone",
        "netherrack", "tuff", "andesite", "granite", "diorite", "calcite", "basalt", "smooth_basalt", "blackstone",
        "end_stone", "bedrock", "snow", "powder_snow", "packed_ice", "ice", "blue_ice", "dripstone_block", "moss_block",
        "hardened_clay", "terracotta", "magma", "soul_sand", "soul_soil",
        "amethyst_block", "budding_amethyst", "crimson_nylium", "warped_nylium",
    ) + colors.map { "${it}_terracotta" }

    /** Block names whose states are consecutive numbered ids around the one the creative list gives (name -> how many either side). */
    private val windows = mapOf(
        "chest" to 3, "trapped_chest" to 3, "ender_chest" to 3, "furnace" to 3, "blast_furnace" to 3, "smoker" to 3,
        "barrel" to 11, "deepslate" to 2, "basalt" to 2,
    )

    /** All ids of a block name: hashed ones computed (simple blocks), plus what the server's own item list told us. */
    private fun idsOf(name: String, hashedStates: List<Map<String, Any>>?, known: Set<Int>): Set<Int> {
        val out = HashSet<Int>()
        val full = "minecraft:$name"
        if (hashedIds) {
            if (hashedStates == null) out += BlockHash.of(full) else for (st in hashedStates) out += BlockHash.of(full, st)
        }
        val learned = BlockNames.idOf(full)
        if (learned != null) {
            out += learned
            val w = windows[name]
            if (w != null && !hashedIds) for (d in -w..w) { val c = learned + d; if (c == learned || c !in known) out += c }
        }
        return out
    }

    private fun buildKeep(): Set<Int> {
        val s = HashSet<Int>()
        val known = BlockNames.allIds()
        val cardinal = dirs.map { mapOf<String, Any>("minecraft:cardinal_direction" to it) }
        val barrels = (0..5).flatMap { f -> listOf(false, true).map { o -> mapOf<String, Any>("facing_direction" to f, "open_bit" to o) } }
        AirId.get()?.let { s += it }
        s += BlockHash.AIR
        if (ores.value) oreNames.forEach { s += idsOf(it, null, known) }
        if (spawners.value) { s += idsOf("mob_spawner", null, known); s += idsOf("trial_spawner", null, known) }
        if (storage.value) {
            for (n in listOf("chest", "trapped_chest", "ender_chest", "furnace", "lit_furnace", "blast_furnace",
                "lit_blast_furnace", "smoker", "lit_smoker")) s += idsOf(n, cardinal, known)
            s += idsOf("barrel", barrels, known)
            s += idsOf("undyed_shulker_box", null, known)
            colors.forEach { s += idsOf("${it}_shulker_box", null, known) }
        }
        if (liquids.value) {
            val depths = (0..15).map { mapOf<String, Any>("liquid_depth" to it) }
            for (n in listOf("water", "flowing_water", "lava", "flowing_lava")) s += idsOf(n, depths, known)
        }
        extra.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach {
            val typed = it.substringAfter('=').trim().toIntOrNull()
            if (typed != null) s += typed else s += idsOf(it.removePrefix("minecraft:"), null, known)
        }
        s += ManualIds.keepAll                // ids typed into BlockEsp / ThirdPersonEsp
        return s
    }

    private fun buildHide(): Set<Int> {
        val s = HashSet<Int>()
        val known = BlockNames.allIds()
        val axis = listOf("x", "y", "z").map { mapOf<String, Any>("pillar_axis" to it) }
        for (n in terrainNames) {
            val states = if (n == "deepslate" || n == "basalt") axis else null
            s += idsOf(n, states, known)
        }
        // blocks the player wants to see stay visible even if they are in the list above
        s -= buildKeepVisible()
        return s
    }

    /** Ids that must never be hidden in terrain style (ores, spawners, whatever is in extraBlocks). */
    private fun buildKeepVisible(): Set<Int> {
        val s = HashSet<Int>()
        val known = BlockNames.allIds()
        extra.value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach {
            val typed = it.substringAfter('=').trim().toIntOrNull()
            if (typed != null) s += typed else s += idsOf(it.removePrefix("minecraft:"), null, known)
        }
        s += ManualIds.keepAll
        return s
    }

    private fun buildReplacement(): Int = when (effMode()) {
        // glass / barrier are SOLID: if none of them is known yet we hide nothing instead of falling back to air,
        // because air has no floor and that is what made you fall through the map (after an rtp for example).
        1 -> BlockNames.idOf("minecraft:glass") ?: if (hashedIds) BlockHash.of("minecraft:glass") else NO_SOLID
        2 -> AirId.get() ?: BlockHash.AIR
        else -> ManualIds.barrier ?: BlockNames.idOf("minecraft:barrier") ?: if (hashedIds) BlockHash.of("minecraft:barrier")
            else (BlockNames.idOf("minecraft:glass") ?: NO_SOLID)
    }

    private fun signature(): Int {
        var h = effMode()
        h = h * 31 + (if (terrainStyle()) 7 else 3)
        h = h * 31 + BlockNames.version
        h = h * 31 + (AirId.get() ?: 0)
        h = h * 31 + (if (ores.value) 1 else 0)
        h = h * 31 + (if (storage.value) 1 else 0)
        h = h * 31 + (if (spawners.value) 1 else 0)
        h = h * 31 + (if (liquids.value) 1 else 0)
        h = h * 31 + extra.value.hashCode()
        h = h * 31 + ManualIds.version
        return h
    }

    private fun rebuildTables() {
        if (terrainStyle()) { hide = buildHide(); keep = emptySet() }
        else { hide = null; keep = buildKeep() }
        replacement = buildReplacement()
    }

    // ---------------------------------------------------------------- packets

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) {
            synchronized(store) { store.clear() }
            chunksHidden = 0; chunksSeen = 0
            hashedIds = (Reflect.get(packet, "BlockNetworkIdsHashed") as? Boolean) ?: true
            kindKnown = false
            AirId.reset(hashedIds)
            rebuildTables()
            return false
        }
        if (packet is ChangeDimensionPacket) {
            synchronized(store) { store.clear() }
            chunksHidden = 0; chunksSeen = 0
            return false
        }
        if (packet is InventoryContentPacket) { learned(Reflect.get(packet, "Contents") as? List<*>); return false }
        when (PacketNames.of(packet)) {
            "CreativeContentPacket" -> { learned(Reflect.get(packet, "Contents") as? List<*>); return false }
            "SubChunkPacket" -> return try { onSubChunks(packet) } catch (t: Throwable) {
                errors++; lastError = "${t.javaClass.simpleName}: ${t.message}"; false
            }
        }
        if (packet is LevelChunkPacket) {
            return try {
                onChunk(packet)
            } catch (t: Throwable) {                        // a strange chunk must never break the connection
                errors++
                lastError = "${t.javaClass.simpleName}: ${t.message}"
                if (errors == 1) context.log("Xray error: $lastError")
                false
            }
        }
        return false
    }

    /** Looks at one chunk's palettes: are block ids hashed or numbered? And, when numbered, which id is air (the sky)? */
    private fun detectKind(bytes: ByteArray, sections: Int) {
        val r = BlockScan.scan(bytes, sections, 0, 0, 0, emptyMap()) ?: return
        if (r.palettes == 0) return
        val hashed = r.sawHashAir || r.sawBig
        if (!kindKnown) {
            if (hashed != hashedIds) { hashedIds = hashed; AirId.reset(hashed) }
            kindKnown = true
            context.log("Xray: this server uses ${if (hashed) "hashed" else "numbered"} block ids.")
            rebuildTables()
        }
        if (!hashed) {
            r.topUniform?.let { AirId.vote(it) }
            if (AirId.get() != null && replacement == BlockHash.AIR) rebuildTables()
        }
    }

    private var learnedAt = 0
    private fun learned(list: List<*>?) {
        BlockNames.learnAll(list)
        if (BlockNames.version != learnedAt) {
            learnedAt = BlockNames.version
            if (enabled || SeeThrough.force) refresh()        // new block names: rebuild the lists and re-send the chunks
        }
    }

    /** Sub-chunk responses (servers that stream chunks on request): rewrite each section and send the copy instead. */
    private fun onSubChunks(packet: BedrockPacket): Boolean {
        if (!isActive()) return false
        if (rebuildNeeded()) rebuildTables()
        val list = Reflect.get(packet, "SubChunks") as? List<*> ?: return false
        var changedAny = false
        for (e in list) {
            if (e == null) continue
            val buf = Reflect.get(e, "Data") as? io.netty.buffer.ByteBuf ?: continue
            val n = buf.readableBytes()
            if (n < 8 || n > 1_000_000) continue
            val bytes = ByteArray(n)
            buf.getBytes(buf.readerIndex(), bytes)
            val out = transform(bytes, 1) ?: continue
            if (Reflect.set(e, "Data", Unpooled.wrappedBuffer(out))) { changedAny = true; subRewritten++ }
        }
        if (!changedAny) return false
        val np = packet.javaClass.getDeclaredConstructor().newInstance() as BedrockPacket
        Reflect.copyBean(packet, np)
        context.sendToClient(np)
        return true
    }

    private fun rebuildNeeded() = (terrainStyle() && hide == null) || (!terrainStyle() && keep.isEmpty())

    override fun onServerBound(packet: BedrockPacket): Boolean {
        // Tell the server we do NOT support the chunk blob cache, so it sends full chunks that X-ray can rewrite.
        if (packet is ClientCacheStatusPacket && Reflect.get(packet, "Supported") == true) {
            val c = ClientCacheStatusPacket()
            Reflect.set(c, "Supported", false)
            context.sendToServer(c)
            return true
        }
        // Cheap once-per-input-packet check: did the switch, Freecam or a setting change?
        if (packet is PlayerAuthInputPacket) {
            val want = isActive()
            if (want != appliedActive || (want && signature() != appliedSig)) refresh()
        }
        return false
    }

    override fun onEnable() = refresh()
    override fun onDisable() = refresh()

    private fun onChunk(p: LevelChunkPacket): Boolean {
        val sections = (Reflect.get(p, "SubChunksLength") as? Int) ?: return false
        val cached = Reflect.get(p, "CachingEnabled") == true
        val requested = Reflect.get(p, "RequestSubChunks") == true
        if (!firstLogged) {
            firstLogged = true
            context.log("Xray: first chunk has sections=$sections, blobCache=$cached, subChunkRequests=$requested, " +
                "active=${isActive()}, hashedIds=$hashedIds")
        }
        if ((!kindKnown || (!hashedIds && AirId.get() == null)) && sections in 1..64 && !cached && !requested) {
            val b = ChunkBytes.of(p)
            if (b != null) Worker.post { detectKind(b, sections) }
        }
        if (sections <= 0 || sections > 64) { skipOdd++; return false }
        if (cached || requested) {
            skipRequest++
            if (!warned) { warned = true; context.log("Xray: this server sends sub-chunks on request / blob cache; those chunks can't be rewritten yet.") }
            return false
        }
        val bytes = ChunkBytes.of(p) ?: return false      // shared copy: only read from it (the game's own buffer stays intact)
        if (bytes.size < 16 || bytes.size > 4_000_000) return false

        val template = LevelChunkPacket()
        Reflect.copyBean(p, template)
        template.data = null

        val key = (p.chunkX.toLong() shl 32) xor (p.chunkZ.toLong() and 0xFFFFFFFFL)
        val orig = Orig(template, sections, bytes)
        synchronized(store) {
            store[key] = orig
            while (store.size > cacheChunks.value) {
                val oldest = store.entries.iterator()
                oldest.next(); oldest.remove()
            }
        }
        chunksSeen++
        if (!isActive()) return false

        if (rebuildNeeded()) rebuildTables()
        val out = transform(bytes, sections) ?: return false
        send(template, out)
        orig.hidden = true
        chunksHidden++
        return true                                    // cancel the original; the rewritten copy was sent instead
    }

    private fun send(template: LevelChunkPacket, data: ByteArray) {
        val np = LevelChunkPacket()
        Reflect.copyBean(template, np)
        np.data = Unpooled.wrappedBuffer(data)
        context.sendToClient(np)
    }

    // ---------------------------------------------------------------- refresh (re-send remembered chunks)

    /** Own thread: the shared [Worker] can be busy parsing hundreds of chunks, and a late re-send is what let you fall. */
    private val refresher = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "jc-xray").apply { isDaemon = true; priority = Thread.NORM_PRIORITY + 1 }
    }

    fun refresh() {
        appliedActive = isActive()
        appliedSig = signature()
        try { refresher.execute { try { doRefresh() } catch (t: Throwable) { errors++; lastError = "${t.javaClass.simpleName}: ${t.message}" } } } catch (_: Throwable) { }
    }

    private fun doRefresh() {
        rebuildTables()
        val active = isActive()
        val items = synchronized(store) { store.values.toList() }
            .let { l ->
                // the chunks around you first, so the ground under your feet is fixed before the far ones
                if (!PlayerState.hasPosition) l else l.sortedBy {
                    val dx = it.template.chunkX * 16 + 8 - PlayerState.x
                    val dz = it.template.chunkZ * 16 + 8 - PlayerState.z
                    dx * dx + dz * dz
                }
            }
        var sent = 0
        var hiddenNow = 0
        for (o in items) {
            val out = if (active) transform(o.bytes, o.sections) else null
            if (out == null && !o.hidden) continue         // nothing to hide and nothing to undo
            send(o.template, out ?: o.bytes)
            o.hidden = out != null
            sent++
            if (o.hidden) hiddenNow++
        }
        chunksHidden = hiddenNow
        if (sent > 0) context.log("Xray ${if (active) "on" else "off"}: re-sent $sent chunks.")
    }

    // ---------------------------------------------------------------- chunk rewriting

    private companion object { const val NO_SOLID = Int.MIN_VALUE }

    internal class Bad : RuntimeException() {
        override fun fillInStackTrace(): Throwable = this
    }

    /** Returns the rewritten chunk data, or null when it can't be parsed or nothing needed changing. */
    private fun transform(src: ByteArray, sections: Int): ByteArray? {
        val k = keep
        val h = hide
        val r = replacement
        if (r == NO_SOLID) return null
        if (h == null && k.isEmpty()) return null
        if (h != null && h.isEmpty()) return null
        // How a 0-bit storage (one block type for the whole section) is written differs between servers: try both.
        for (zeroHasSize in booleanArrayOf(false, true)) {
            try {
                val res = Rewriter(src, zeroHasSize, k, h, r).run(sections)
                if (res == null) unchanged++
                return res
            } catch (_: Bad) {
            }
        }
        parseFail++
        return null
    }

    internal class Rewriter(val src: ByteArray, val zeroHasSize: Boolean, val keep: Set<Int>, val hide: Set<Int>?, val repl: Int) {
        var p = 0
        val out = ByteArrayOutputStream(src.size + 256)
        var changed = false

        fun need(n: Int) { if (n < 0 || p + n > src.size) throw Bad() }
        fun u8(): Int { need(1); return src[p++].toInt() and 0xFF }

        fun varU(): Int {
            var r = 0
            var shift = 0
            while (true) {
                val c = u8()
                r = r or ((c and 0x7F) shl shift)
                if ((c and 0x80) == 0) return r
                shift += 7
                if (shift > 28) throw Bad()
            }
        }

        fun varI(): Int { val u = varU(); return (u ushr 1) xor -(u and 1) }

        fun writeVarI(v: Int) {
            var u = (v shl 1) xor (v shr 31)
            while (true) {
                if ((u and 0x7F.inv()) == 0) { out.write(u); return }
                out.write((u and 0x7F) or 0x80)
                u = u ushr 7
            }
        }

        fun run(sections: Int): ByteArray? {
            for (s in 0 until sections) {
                val start = p
                val storages = when (u8()) {
                    9 -> { val c = u8(); u8(); c }       // version 9: storage count, then the section's y index
                    8 -> u8()
                    1 -> 1
                    else -> throw Bad()
                }
                if (storages < 0 || storages > 4) throw Bad()
                out.write(src, start, p - start)

                for (st in 0 until storages) {
                    val hdrPos = p
                    val hdr = u8()
                    if ((hdr and 1) == 0) throw Bad()    // not the network format
                    val bits = hdr shr 1
                    val perWord = when (bits) {
                        0 -> 0; 1 -> 32; 2 -> 16; 3 -> 10; 4 -> 8; 5 -> 6; 6 -> 5; 8 -> 4; 16 -> 2
                        else -> throw Bad()
                    }
                    val wordBytes = if (bits == 0) 0 else ((4096 + perWord - 1) / perWord) * 4
                    need(wordBytes)
                    out.write(src, hdrPos, 1 + wordBytes)     // header + packed block indices: copied unchanged
                    p += wordBytes

                    val explicitSize = !(bits == 0 && !zeroHasSize)
                    val n = if (explicitSize) varI() else 1
                    if (n < 1 || n > 4096) throw Bad()
                    if (explicitSize) writeVarI(n)
                    for (e in 0 until n) {
                        val id = varI()
                        val mapped = if (hide != null) (if (id in hide) repl else id) else (if (id in keep) id else repl)
                        if (mapped != id) changed = true
                        writeVarI(mapped)
                    }
                }
            }
            out.write(src, p, src.size - p)                   // biomes, block entities, ...: untouched
            return if (changed) out.toByteArray() else null
        }
    }

    override fun status(): List<String> {
        val m = when (effMode()) { 1 -> "glass"; 2 -> "air (you'd fall - use with Freecam)"; else -> "barrier (invisible, still solid)" }
        val lines = ArrayList<String>()
        lines += (if (terrainStyle()) "Hiding natural terrain only (everything built stays visible)" else "Hiding everything except ores / storage") + " as: $m"
        lines += "Ids: ${if (hashedIds) "hashed" else "numbered"}, ${BlockNames.size} block names learned" +
            (if (!hashedIds) (if (AirId.get() == null) ", still learning air" else ", air found") else "")
        if (replacement == NO_SOLID) lines += "No solid hide-block known yet (glass/barrier id missing), so nothing is hidden. Type a barrier id in ThirdPersonEsp if this stays."
        lines += BlockNames.diag()
        lines += "Chunks seen ${chunksSeen}, rewritten ${chunksHidden}, sub-chunks rewritten $subRewritten."
        if (skipRequest + skipOdd + parseFail + unchanged + errors > 0) {
            lines += "Skipped: $skipRequest sub-chunk/cache, $skipOdd odd size, $parseFail unreadable, $unchanged nothing to hide, $errors errors."
        }
        if (lastError.isNotEmpty()) lines += "Last error: $lastError"
        if (!enabled && SeeThrough.freecamForce) lines += "Freecam is on, so X-ray is active for the camera."
        if (!enabled && !SeeThrough.freecamForce && SeeThrough.thirdForce) lines += "Third person is on, so X-ray is active for the camera."
        lines += "Hidden blocks can't be mined while X-ray is on - switch it off to dig."
        return lines
    }
}
