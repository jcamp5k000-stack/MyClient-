package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.StorageIndex
import dev.myclient.core.Worker
import dev.myclient.core.modules.BlockNames
import dev.myclient.core.modules.BlockScan
import dev.myclient.core.modules.ChunkBytes
import dev.myclient.core.modules.Friends
import dev.myclient.core.modules.Reflect
import dev.myclient.core.modules.Waypoints
import dev.myclient.core.modules.clientMessage
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket
import org.cloudburstmc.protocol.bedrock.packet.AddEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.AddPlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelEventPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelSoundEventPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateBlockPacket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.exp
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min

/**
 * Scores every 16x16 chunk you have seen and outlines the suspicious ones (likely bases / stashes / farms).
 *
 * Local only: it reads what the server already sends you. A chunk's score adds up
 *  - storage in it (chests, barrels, shulkers count more, spawners, hoppers...), with a bonus when it is packed tight,
 *  - recent activity: block updates and other players' dig / place sounds, which fade away over time,
 *  - mob crowds (10+ mobs in one chunk = farm or pen).
 *  - NEW: block variety - a chunk that uses far more different blocks than the other chunks you have seen (planks, glass, wool,
 *    concrete... next to natural terrain) is flagged as "unusual". It needs no block names, so it works on numbered-id servers too.
 *  - NEW: players - chunks where other players were seen (more if they stood there) get a fading bonus.
 *  - NEW: neighbouring flagged chunks are merged into ONE base (BASE x chunks) with a summed score; every chunk of it is plated.
 * Chunks at or above `minScore` get a marker (a filled plate with a beam, or the old thin outline); double that is marked HIGH. A compass arrow in the action bar points to the best one.
 */
class ChunkFinder : Module("ChunkFinder", Category.DONUT), EspSource {
    override val alwaysListen get() = true

    private val minScore = setting(Setting.Int("minScore2", 3, 2..100))
    private val range = setting(Setting.Int("rangeBlocks", 512, 32..768))
    private val maxBoxes = setting(Setting.Int("maxChunks", 40, 1..80))
    private val useActivity = setting(Setting.Bool("useActivity", true))
    private val halfLife = setting(Setting.Int("activityHalfLifeMin", 8, 1..60))
    private val alerts = setting(Setting.Bool("alerts", true))
    private val compass = setting(Setting.Bool("compass", false))
    private val plateY = setting(Setting.Int("plateY", 62, -60..200))
    // Look: Outline = the old thin box; Plate = a solid, see-through chunk square with a beam (like other clients' chunk finders).
    private val style = setting(Setting.Int("style", 1, 0..1, listOf("Outline", "Plate")))
    private val plateOpacity = setting(Setting.Int("plateOpacity", 55, 10..90))
    private val plateAt = setting(Setting.Int("plateAt", 0, 0..2, listOf("Chunk top", "Your feet", "Fixed Y")))
    private val beam = setting(Setting.Bool("beam", true))
    // Colour the plate by how sure it is: yellow near minScore, orange in the middle, red at colorCap and above.
    private val colorByScore = setting(Setting.Bool("colorByScore", true))
    private val colorCap = setting(Setting.Int("colorCap", 3, 2..10))     // score, as a multiple of minScore, that counts as "100%"
    private val variety = setting(Setting.Bool("variety", true))          // flag chunks with an unusual number of different blocks
    private val varietyWeight = setting(Setting.Int("varietyWeight", 10, 0..30))   // tenths of a point per step above normal
    private val players = setting(Setting.Bool("players", true))          // chunks where other players were seen
    private val cluster = setting(Setting.Bool("cluster", true))          // merge touching flagged chunks into one base
    private val autoWaypoint = setting(Setting.Bool("autoWaypoint", false)) // drop a waypoint on every new BASE / HIGH chunk (shown by the Waypoints module)

    class Scored(
        val cx: Int, val cz: Int, val score: Double, val reason: String,
        val minY: Int, val maxY: Int,
        val size: Int = 1, val members: List<Scored> = emptyList(),
    ) {
        val centerX get() = cx * 16 + 8.0
        val centerZ get() = cz * 16 + 8.0
    }

    private class Act(@Volatile var value: Double, @Volatile var at: Long, @Volatile var minY: Int, @Volatile var maxY: Int)

    private val activity = ConcurrentHashMap<Long, Act>()
    private val mobChunk = ConcurrentHashMap<Long, Long>()   // entity unique id -> chunk key
    private val distinct = ConcurrentHashMap<Long, Int>()    // chunk key -> how many different blocks it uses
    private val presence = ConcurrentHashMap<Long, Act>()    // chunk key -> fading "players were here" value
    private class Other(val unique: Long, val name: String, var x: Double, var y: Double, var z: Double)
    private val others = ConcurrentHashMap<Long, Other>()    // other players the server has loaded for us, by runtime entity id
    @Volatile private var dim = 0
    private val learnHook: () -> Unit = { ChunkIntel.rebuild() }
    init { BlockNames.onLearned += learnHook }
    private var lastPresence = 0L
    private val waypointed = HashSet<Long>()
    private val ignore = setOf(
        "item", "xp_orb", "arrow", "falling_block", "painting", "armor_stand", "fishing_hook", "thrown_trident",
        "snowball", "egg", "ender_pearl", "xp_bottle", "tnt", "area_effect_cloud", "lightning_bolt", "npc", "boat", "minecart"
    )

    @Volatile private var result: List<Scored> = emptyList()
    private var builtAt = 0L
    private var builtVersion = -1
    private var flagged = HashSet<Long>()
    private var lastAlert = 0L
    private var lastCompass = 0L

    private fun key(cx: Int, cz: Int): Long = (cx.toLong() shl 32) xor (cz.toLong() and 0xFFFFFFFFL)

    private fun bump(x: Int, y: Int, z: Int, weight: Double) {
        val k = key(x shr 4, z shr 4)
        val now = System.currentTimeMillis()
        val a = activity.getOrPut(k) { Act(0.0, now, y, y) }
        a.value = decayed(a, now) + weight
        a.at = now
        if (y < a.minY) a.minY = y
        if (y > a.maxY) a.maxY = y
        if (activity.size > 4000) activity.entries.removeIf { decayed(it.value, now) < 0.2 }
    }

    private fun decayed(a: Act, now: Long): Double {
        val halfMs = halfLife.value * 60_000.0
        return a.value * exp(-ln(2.0) * (now - a.at) / halfMs)
    }

    private fun soundName(packet: LevelSoundEventPacket): String =
        (packet.sound as? Enum<*>)?.name ?: packet.sound?.toString() ?: ""

    override fun onClientBound(packet: BedrockPacket): Boolean {
        // Activity tracking (block updates, sounds) is only worth the work while the module is switched on.
        if (!enabled && packet !is StartGamePacket && packet !is ChangeDimensionPacket &&
            packet !is AddEntityPacket && packet !is RemoveEntityPacket && packet !is LevelChunkPacket) return false
        when (packet) {
            is StartGamePacket, is ChangeDimensionPacket -> {
                activity.clear(); mobChunk.clear(); distinct.clear(); presence.clear(); others.clear(); waypointed.clear(); flagged = HashSet(); result = emptyList()
                dim = ((Reflect.get(packet, "DimensionId") ?: Reflect.get(packet, "Dimension")) as? Number)?.toInt() ?: 0
                ChunkIntel.clear()
                if (packet is StartGamePacket) ChunkIntel.hashed = (Reflect.get(packet, "BlockNetworkIdsHashed") as? Boolean) ?: true
                ChunkIntel.rebuild()
            }
            is LevelChunkPacket -> if (enabled) readVariety(packet)
            is UpdateBlockPacket -> {
                val p = packet.blockPosition
                bump(p.x, p.y, p.z, 0.3)
            }
            is LevelSoundEventPacket -> {
                val n = soundName(packet)
                if (n == "BREAK" || n == "PLACE" || n.startsWith("BREAK_BLOCK") || n.startsWith("PLACE_BLOCK")) {
                    val p = packet.position
                    // your own digging is not interesting
                    if (PlayerState.dist(p.x.toDouble(), p.y.toDouble(), p.z.toDouble()) > 6.0) {
                        bump(Math.floor(p.x.toDouble()).toInt(), Math.floor(p.y.toDouble()).toInt(), Math.floor(p.z.toDouble()).toInt(), 1.0)
                    }
                }
            }
            is LevelEventPacket -> {
                val n = (packet.type as? Enum<*>)?.name ?: return false
                if (n.contains("DESTROY_BLOCK")) {
                    val p = packet.position
                    if (PlayerState.dist(p.x.toDouble(), p.y.toDouble(), p.z.toDouble()) > 6.0) {
                        bump(Math.floor(p.x.toDouble()).toInt(), Math.floor(p.y.toDouble()).toInt(), Math.floor(p.z.toDouble()).toInt(), 1.0)
                    }
                }
            }
            is AddEntityPacket -> {
                val id = (packet.identifier ?: return false).removePrefix("minecraft:")
                if (id !in ignore) {
                    val p = packet.position
                    mobChunk[packet.uniqueEntityId] = key(Math.floor(p.x.toDouble()).toInt() shr 4, Math.floor(p.z.toDouble()).toInt() shr 4)
                }
            }
            is AddPlayerPacket -> {
                val p = packet.position
                others[packet.runtimeEntityId] = Other(packet.uniqueEntityId, packet.username ?: "", p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
            }
            is MovePlayerPacket -> others[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble(); it.z = p.z.toDouble()
            }
            is MoveEntityAbsolutePacket -> others[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble(); it.z = p.z.toDouble()
            }
            is RemoveEntityPacket -> {
                mobChunk.remove(packet.uniqueEntityId)
                others.entries.removeIf { it.value.unique == packet.uniqueEntityId }
            }
            else -> {}
        }
        return false
    }

    /**
     * Once a second, every other player we can see adds a little "players were here" to the chunk they stand in (it fades with the
     * half-life setting). Friends and players right next to you are skipped, so your own base / group never flags itself.
     */
    private fun trackPlayers(now: Long) {
        if (!players.value || now - lastPresence < 1000L) return
        lastPresence = now
        for (o in others.values) {
            if (Friends.isFriend(o.name)) continue
            if (PlayerState.hasPosition && PlayerState.dist(o.x, o.y, o.z) < 8.0) continue
            val y = Math.floor(o.y).toInt()
            val k = key(Math.floor(o.x).toInt() shr 4, Math.floor(o.z).toInt() shr 4)
            val a = presence.getOrPut(k) { Act(0.0, now, y, y) }
            a.value = decayed(a, now) + 1.0
            a.at = now
            if (y < a.minY) a.minY = y
            if (y > a.maxY) a.maxY = y
        }
        if (presence.size > 2000) presence.entries.removeIf { decayed(it.value, now) < 0.2 }
    }

    /** Counts the different blocks of a freshly loaded chunk (background thread; needs no block names). */
    private fun readVariety(p: LevelChunkPacket) {
        val sections = (Reflect.get(p, "SubChunksLength") as? Int) ?: return
        if (Reflect.get(p, "CachingEnabled") == true || Reflect.get(p, "RequestSubChunks") == true) return
        if (sections <= 0 || sections > 64) return
        // only chunks near you are read, so the flood of chunks on join cannot stall the connection
        if (PlayerState.hasPosition) {
            val pcx = Math.floor(PlayerState.x).toInt() shr 4; val pcz = Math.floor(PlayerState.z).toInt() shr 4
            if (abs(p.chunkX - pcx) > 24 || abs(p.chunkZ - pcz) > 24) return
        }
        val bytes = ChunkBytes.of(p) ?: return
        if (bytes.size < 16 || bytes.size > 4_000_000) return
        val cx = p.chunkX; val cz = p.chunkZ; val first = if (dim == 0) -4 else 0
        Worker.post {
            // one pass over the chunk's blocks: the real blocks of ChunkIntel (player-made, valuable, ore) and how many kinds there are
            val v = ChunkIntel.scan(bytes, sections, cx, cz, first)
            if (v > 0) {
                if (distinct.size > 30_000) distinct.clear()
                distinct[key(cx, cz)] = v
            }
        }
    }

    private class Acc(val cx: Int, val cz: Int) {
        var storage = 0.0
        var count = 0
        var shulkers = 0
        var spawners = 0
        var deepest = 0
        var minY = Int.MAX_VALUE
        var maxY = Int.MIN_VALUE
    }

    private fun weight(type: String): Double = when (type) {
        "ShulkerBox" -> 3.0
        "Chest", "Barrel", "Container" -> 1.0
        "MobSpawner" -> 2.0
        "EnderChest" -> 0.6
        "Hopper", "Dispenser", "Dropper" -> 0.6
        else -> 0.4   // furnaces, brewing stands
    }

    private fun build(): List<Scored> {
        val now = System.currentTimeMillis()
        val accs = HashMap<Long, Acc>()
        for (p in StorageIndex.snapshot()) {
            val cx = p.x shr 4; val cz = p.z shr 4
            val a = accs.getOrPut(key(cx, cz)) { Acc(cx, cz) }
            a.storage += weight(p.type) * (if (p.y < 0) 2.0 else 1.0); a.count++
            if (p.y < a.deepest) a.deepest = p.y
            if (p.type == "ShulkerBox") a.shulkers++
            if (p.type == "MobSpawner") a.spawners++
            if (p.y < a.minY) a.minY = p.y
            if (p.y > a.maxY) a.maxY = p.y
        }
        val mobs = HashMap<Long, Int>()
        for (k in mobChunk.values) mobs[k] = (mobs[k] ?: 0) + 1
        if (useActivity.value) for (k in activity.keys) if (k !in accs) accs[k] = Acc((k shr 32).toInt(), k.toInt())

        // "unusual blocks": how far each chunk's block variety is above what is normal on this server (median + spread)
        var medianV = 0.0; var spreadV = 2.0
        val varietyOn = variety.value && distinct.size >= 40
        if (varietyOn) {
            val vals = distinct.values.sorted()
            medianV = vals[vals.size / 2].toDouble()
            val devs = vals.map { abs(it - medianV) }.sorted()
            spreadV = max(devs[devs.size / 2] * 1.4826, 2.0)
            for ((k, v) in distinct) if ((v - medianV) / spreadV >= 3.0 && k !in accs) accs[k] = Acc((k shr 32).toInt(), k.toInt())
        }
        for ((k, c) in ChunkIntel.cells) if (k !in accs) accs[k] = Acc(c.cx, c.cz)
        if (players.value) for ((k, a) in presence) if (k !in accs && decayed(a, now) >= 1.0) accs[k] = Acc((k shr 32).toInt(), k.toInt())
        for (k in mobs.keys) if (k !in accs && (mobs[k] ?: 0) >= 10) accs[k] = Acc((k shr 32).toInt(), k.toInt())

        val out = ArrayList<Scored>()
        for ((k, a) in accs) {
            var total = a.storage
            if (a.count >= 4 && a.maxY - a.minY <= 10) total *= 1.25      // packed tight = storage room
            val reasons = ArrayList<String>()
            if (a.count > 0) reasons += "${a.count} storage"
            if (a.shulkers > 0) reasons += "${a.shulkers} shulker"
            if (a.spawners > 0) reasons += "${a.spawners} spawner"
            if (a.deepest < 0) reasons += "deep y${a.deepest}"
            var minY = a.minY; var maxY = a.maxY
            if (useActivity.value) {
                val act = activity[k]
                if (act != null) {
                    val v = decayed(act, now)
                    if (v >= 1.0) {
                        total += v * 1.5
                        if (v >= 3.0) reasons += "active"
                        minY = minOf(minY, act.minY); maxY = maxOf(maxY, act.maxY)
                    }
                }
            }
            if (varietyOn) {
                val v = distinct[k]
                if (v != null) {
                    val z = (v - medianV) / spreadV
                    if (z >= 2.5) {
                        total += minOf(z - 1.0, 5.0) * varietyWeight.value / 10.0
                        reasons += "unusual blocks ($v types)"
                    }
                }
            }
            // the real blocks counted in the chunk (see ChunkIntel): player-made blocks, hidden builds below y=0, valuables, rich ore
            val c = ChunkIntel.cells[k]
            if (c != null) {
                val surface = c.strong - c.deepStrong
                if (surface >= 4) {
                    total += min(surface, 80) * 0.5 + (if (c.strongKinds >= 3) min(c.strongKinds - 2, 4).toDouble() else 0.0) +
                        (if (c.soft > 0) min(c.soft / 40.0, 3.0) else 0.0)      // planks / bricks only count next to blocks villages never have
                    reasons += "$surface built blocks (${c.strongKinds} kinds)"
                }
                if (c.deepStrong >= 4) {
                    // below deepslate level nothing natural is built except mineshafts and ancient cities (whose blocks are not counted)
                    total += min(c.deepStrong, 80) * 0.75 + (if (c.strongKinds >= 3) min(c.strongKinds - 2, 4).toDouble() else 0.0)
                    reasons += "${c.deepStrong} hidden below y=0"
                }
                if (c.valuable > 0) { total += min(c.valuable, 10) * 1.5; reasons += "${c.valuable} valuable blocks" }
                if (c.obsidian >= 16) { total += min(c.obsidian / 8.0, 6.0); reasons += "${c.obsidian} obsidian" }
                if (c.oreScore >= 14.0) { total += 4.0 + min((c.oreScore - 14.0) / 4.0, 4.0); reasons += "${c.oreScore.toInt()} rare ores" }
                c.box?.let { minY = minOf(minY, it[1]); maxY = maxOf(maxY, it[4]) }
            }
            if (players.value) {
                val pa = presence[k]
                if (pa != null) {
                    val v = decayed(pa, now)
                    if (v >= 1.0) {
                        total += minOf(v, 12.0) * 0.8
                        reasons += "players seen"
                        minY = minOf(minY, pa.minY); maxY = maxOf(maxY, pa.maxY)
                    }
                }
            }
            val m = mobs[k] ?: 0
            if (m >= 10) { total += minOf(m, 60) / 5.0; reasons += "$m mobs" }
            if (total < minScore.value) continue
            if (minY == Int.MAX_VALUE) { minY = (PlayerState.y - 2).toInt(); maxY = (PlayerState.y + 4).toInt() }
            out += Scored(a.cx, a.cz, total, reasons.joinToString(", "), minY, maxY)
        }
        return clusterUp(out.sortedByDescending { it.score })
    }

    /** Touching flagged chunks (also diagonally) become one base with the summed score. */
    private fun clusterUp(list: List<Scored>): List<Scored> {
        if (!cluster.value || list.size < 2) return list
        val byKey = HashMap<Long, Scored>()
        for (s in list) byKey[key(s.cx, s.cz)] = s
        val seen = HashSet<Long>()
        val out = ArrayList<Scored>()
        for (s in list) {
            if (!seen.add(key(s.cx, s.cz))) continue
            val members = ArrayList<Scored>()
            val stack = ArrayList<Scored>()
            stack.add(s)
            while (stack.isNotEmpty()) {
                val c = stack.removeAt(stack.size - 1)
                members += c
                for (dx in -1..1) for (dz in -1..1) {
                    if (dx == 0 && dz == 0) continue
                    val nk = key(c.cx + dx, c.cz + dz)
                    val n = byKey[nk] ?: continue
                    if (seen.add(nk)) stack.add(n)
                }
            }
            if (members.size == 1) { out += s; continue }
            val best = members.maxByOrNull { it.score }!!
            out += Scored(best.cx, best.cz, members.sumOf { it.score }, best.reason,
                members.minOf { it.minY }, members.maxOf { it.maxY }, members.size, members)
        }
        return out.sortedByDescending { it.score }
    }

    private fun refresh(): List<Scored> {
        val now = System.currentTimeMillis()
        val ver = StorageIndex.version.get() + ChunkIntel.version.get()
        if ((ver != builtVersion && now - builtAt > 400) || now - builtAt > 1000) {
            result = try { build() } catch (t: Throwable) { result }       // an error keeps the last good list
            builtVersion = ver; builtAt = now
        }
        return result
    }

    private fun level(s: Scored): String =
        (if (s.size >= 2) "BASE x${s.size}" else if (s.score >= minScore.value * 2) "HIGH" else "SUS") +
            (if (s.reason.contains("below y=0") || s.reason.contains("deep y")) " DEEP" else "")

    /** How sure this chunk is a base, 0..100: 0% at minScore, 100% at colorCap x minScore (and above). */
    private fun basePercent(score: Double): Int {
        val lo = minScore.value.toDouble()
        val hi = lo * colorCap.value
        if (hi <= lo) return 100
        return (((score - lo) / (hi - lo)) * 100.0).coerceIn(0.0, 100.0).toInt()
    }

    /** 0% = yellow, 50% = orange, 100% = red. Plain linear blend, no library needed. */
    private fun colorForPercent(pct: Int): Int {
        val t = pct / 100.0
        val r = 255
        val g = (235 * (1.0 - t)).toInt().coerceIn(0, 255)
        val b = 40
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun say(text: String) = context.sendToClient(clientMessage(text))

    private fun addWaypoint(s: Scored): Boolean {
        val wp = Waypoints.instance ?: return false
        val name = (if (s.size >= 2) "base" else "chunk") + "_${s.cx * 16}_${s.cz * 16}"
        wp.add(name, s.centerX, (s.maxY + 1).toDouble(), s.centerZ)
        return true
    }

    /** Chat commands (never sent to the server):  .chunks  lists the finds,  .chunkwp [n]  saves the best n as waypoints. */
    private fun command(packet: TextPacket): Boolean {
        val msg = packet.message?.trim() ?: return false
        if (!msg.startsWith(".chunks") && !msg.startsWith(".chunkwp")) return false
        if (!enabled) { say("ChunkFinder is switched off."); return true }
        val list = refresh()
        if (msg.startsWith(".chunks")) {
            if (list.isEmpty()) say("No suspicious chunk yet.")
            else list.sortedByDescending { it.score }.take(8).forEach {
                say("${level(it)} ${it.score.toInt()}  ${PlayerState.flatDist(it.centerX, it.centerZ).toInt()}m  (${it.cx * 16}, ${it.cz * 16})  ${it.reason}")
            }
            return true
        }
        val n = (msg.split(' ').getOrNull(1)?.toIntOrNull() ?: 3).coerceIn(1, 10)
        val best = list.sortedByDescending { it.score }.take(n)
        if (best.isEmpty()) say("No suspicious chunk yet.")
        else if (Waypoints.instance == null) say("The Waypoints module is missing.")
        else { best.forEach { addWaypoint(it) }; say("Saved ${best.size} waypoint(s). Switch the Waypoints module on to see them (.wp list).") }
        return true
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is TextPacket) return command(packet)
        if (packet !is PlayerAuthInputPacket || !enabled) return false      // nothing to compute while switched off
        trackPlayers(System.currentTimeMillis())
        val list = refresh()
        val now = System.currentTimeMillis()

        // alert for chunks that just crossed the line
        val nowFlagged = HashSet<Long>()
        for (s in list) nowFlagged += key(s.cx, s.cz)
        val fresh = list.filter { key(it.cx, it.cz) !in flagged }
        flagged = nowFlagged
        if (autoWaypoint.value) for (s in fresh) {
            if ((s.size >= 2 || s.score >= minScore.value * 2) && waypointed.size < 40 && waypointed.add(key(s.cx, s.cz))) addWaypoint(s)
        }
        if (alerts.value && fresh.isNotEmpty() && now - lastAlert > 4000) {
            lastAlert = now
            val s = fresh.maxByOrNull { it.score }!!
            actionBar(context, "\u00a7c${level(s)} chunk \u00a7f${(s.score).toInt()} \u00a77at ${s.cx * 16} ${s.cz * 16} (${s.reason})", 80)
            return false
        }

        // compass to the best chunk
        if (compass.value && now - lastCompass > 1000 && now - lastAlert > 3500) {
            val best = list.filter { PlayerState.flatDist(it.centerX, it.centerZ) <= range.value * 2.0 }
                .maxByOrNull { it.score / (1.0 + PlayerState.flatDist(it.centerX, it.centerZ) / 100.0) }
            if (best != null) {
                lastCompass = now
                val d = PlayerState.flatDist(best.centerX, best.centerZ).toInt()
                actionBar(context, "\u00a7c${arrowTo(PlayerState.x, PlayerState.z, PlayerState.yaw, best.centerX, best.centerZ)} \u00a7f${level(best)} chunk ${d}m", 30)
            }
        }
        return false
    }

    override fun espTargets(): List<EspTarget> {
        if (!enabled) return emptyList()
        return refresh()
            .filter { PlayerState.flatDist(it.centerX, it.centerZ) <= range.value }
            .sortedByDescending { it.score / (1.0 + PlayerState.flatDist(it.centerX, it.centerZ) / 250.0) }
            .take(maxBoxes.value)
            .flatMap { s ->
                val pct = basePercent(s.score)
                val label = "${level(s)} ${pct}% ${s.cx * 16}, ${s.cz * 16}"
                val tint = if (colorByScore.value) colorForPercent(pct) else 0
                val parts = if (s.members.isEmpty()) listOf(s) else s.members     // a base plates every chunk it covers
                val out = ArrayList<EspTarget>(parts.size * 2 + 1)
                for (m in parts) {
                    val x0 = m.cx * 16.0; val z0 = m.cz * 16.0
                    val best = m.cx == s.cx && m.cz == s.cz
                    val tag = if (best) label else ""
                    if (style.value == 0) {
                        val y = plateY.value.toDouble()
                        out += EspTarget(tag, EspKind.CHUNK, x0, y, z0, x0 + 16.0, y + 0.1, z0 + 16.0, color = tint)
                        continue
                    }
                    // Plate: the whole chunk square, strongly filled, sitting where the find is (or at your feet / a fixed height)
                    val y = when (plateAt.value) {
                        0 -> (m.maxY + 1).toDouble()
                        1 -> Math.floor(PlayerState.y - 1.62)
                        else -> plateY.value.toDouble()
                    }
                    out += EspTarget(tag, EspKind.CHUNK, x0, y, z0, x0 + 16.0, y + 0.1, z0 + 16.0, fillAlpha = plateOpacity.value, color = tint)
                    if (beam.value) {
                        // the chunk's four vertical borders going up from the plate, like a Java client's chunk column: the whole chunk reads
                        // as a box even from far away (same colour as the plate)
                        val vertical = EspTarget.edgeBit(1, 0, 0) or EspTarget.edgeBit(1, 0, 1) or EspTarget.edgeBit(1, 1, 0) or EspTarget.edgeBit(1, 1, 1)
                        out += EspTarget("", EspKind.CHUNK, x0, y, z0, x0 + 16.0, y + 48.0, z0 + 16.0,
                            color = tint, wire = true, edges = vertical, noTracer = true)
                    }
                }
                out
            }
    }

    override fun status(): List<String> {
        val list = refresh()
        val head = ArrayList<String>()
        if (variety.value) head += if (distinct.size >= 40) "Block variety: ${distinct.size} chunks measured." else "Block variety: learning (${distinct.size}/40 chunks)."
        if (list.isEmpty()) return head + listOf("No suspicious chunk yet (score >= ${minScore.value}).", "Fly around - chunks, players and activity fill it in.")
        return head + list.sortedBy { PlayerState.flatDist(it.centerX, it.centerZ) }.take(8).map {
            "${level(it)} ${it.score.toInt()}  ${PlayerState.flatDist(it.centerX, it.centerZ).toInt()}m  chunk ${it.cx},${it.cz}  (${it.cx * 16}, ${it.cz * 16})  ${it.reason}"
        }
    }

    /** `.chunks` helper for other modules: the current list. */
    fun flaggedChunks(): List<Scored> = result
}
