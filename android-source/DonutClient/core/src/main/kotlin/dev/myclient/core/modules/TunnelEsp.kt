package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.Worker
import dev.myclient.core.modules.donut.actionBar
import dev.myclient.core.modules.donut.arrowTo
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import java.util.concurrent.ConcurrentHashMap

/**
 * Finds tunnels that somebody dug (or built) through solid ground and draws them as boxes.
 *
 * A mined tunnel is a straight, narrow corridor: 1 block wide and 2 (or 3) high, with solid blocks on both sides, above and
 * below, for many blocks in a row. Natural caves are wide and irregular, so a long perfectly straight 1x2 corridor is almost
 * always player-made. Every chunk the server sends is read once (in the background); only the short list of corridors is kept.
 *
 * Limits: it looks at chunks as they load, so tunnels dug while you watch are not added until the chunk loads again, and
 * chunks the server sends without block data (some servers use sub-chunk requests) can't be read. Vanilla structures with
 * narrow straight corridors can show up too. Local only: nothing is sent to the server.
 */
class TunnelEsp : Module("TunnelESP", Category.RENDER), EspSource {

    override val alwaysListen get() = true

    private val minLen = setting(Setting.Int("minLength", 8, 4..16))                 // shortest straight stretch that counts (in one chunk)
    private val height = setting(Setting.Int("height", 2, 2..3))                     // tunnel height in blocks: 2 = the usual 1x2 tunnel
    private val range = setting(Setting.Int("rangeBlocks", 256, 32..768))
    private val maxBoxes = setting(Setting.Int("maxBoxes", 60, 5..200))              // nearest N are drawn
    private val lowestY = setting(Setting.Int("lowestY", -64, -64..320))
    private val highestY = setting(Setting.Int("highestY", 320, -64..320))
    private val tracers = setting(Setting.Bool("tracers", false))                    // lines to the tunnels (off: lots of lines in a big tunnel net)
    private val shafts = setting(Setting.Bool("shafts", true))                       // also straight 1x1 vertical shafts (dug down or up)
    private val alert = setting(Setting.Bool("alert", true))                         // action-bar hint when a long tunnel shows up close to you

    private class Run(val x0: Int, val y: Int, val z0: Int, val x1: Int, val z1: Int, val h: Int, val vertical: Boolean = false)   // cells, inclusive; for a shaft h = its length

    private val chunks = ConcurrentHashMap<Long, List<Run>>()
    @Volatile private var dimension = 0
    @Volatile private var hashedIds = true
    @Volatile private var epoch = 0
    @Volatile private var read = 0
    @Volatile private var unreadable = 0
    @Volatile private var waitingForAir = 0
    @Volatile private var lastAlert = 0L

    private fun key(cx: Int, cz: Int) = (cx.toLong() shl 32) xor (cz.toLong() and 0xFFFFFFFFL)

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) {
            chunks.clear(); epoch++
            read = 0; unreadable = 0; waitingForAir = 0
            hashedIds = (Reflect.get(packet, "BlockNetworkIdsHashed") as? Boolean) ?: true
            dimension = ((Reflect.get(packet, "DimensionId") ?: Reflect.get(packet, "Dimension")) as? Number)?.toInt() ?: 0
        } else if (packet is ChangeDimensionPacket) {
            chunks.clear(); epoch++
            dimension = ((Reflect.get(packet, "Dimension") ?: Reflect.get(packet, "DimensionId")) as? Number)?.toInt() ?: dimension
        } else if (packet is LevelChunkPacket) {
            try { readChunk(packet) } catch (_: Throwable) { /* a strange chunk must never break the connection */ }
        }
        return false
    }

    private fun readChunk(p: LevelChunkPacket) {
        val sections = (Reflect.get(p, "SubChunksLength") as? Int) ?: return
        if (Reflect.get(p, "CachingEnabled") == true || Reflect.get(p, "RequestSubChunks") == true || sections !in 1..64) { unreadable++; return }
        val bytes = ChunkBytes.of(p) ?: return
        val cx = p.chunkX; val cz = p.chunkZ
        val first = if (dimension == 0) -4 else 0
        val myEpoch = epoch
        val hashed = hashedIds
        Worker.post {
            var air = AirId.get()
            if (air == null) {                                   // numbered ids: the air id is learned from the sky of a few chunks
                if (!hashed) BlockScan.scan(bytes, sections, cx, cz, first, emptyMap())?.topUniform?.let { AirId.vote(it) }
                air = AirId.get()
            }
            if (air == null) { waitingForAir++; return@post }
            val grid = BlockScan.airGrid(bytes, sections, cx, cz, first, air)
            if (grid == null) { unreadable++; return@post }
            val runs = findRuns(grid, sections * 16, first * 16, cx, cz)
            if (myEpoch != epoch) return@post                    // the world changed while we were working
            read++
            val had = chunks.containsKey(key(cx, cz))
            if (runs.isEmpty()) chunks.remove(key(cx, cz)) else chunks[key(cx, cz)] = runs
            if (!had && runs.isNotEmpty()) maybeAlert(runs)
            if (chunks.size > 6000) chunks.keys.take(1000).forEach { chunks.remove(it) }
        }
    }

    /** Straight 1-wide corridors of [h] air blocks, walled in on both sides, with a solid floor and ceiling. */
    private fun findRuns(air: BooleanArray, rows: Int, baseY: Int, cx: Int, cz: Int): List<Run> {
        val h = height.value
        val need = minLen.value
        val out = ArrayList<Run>()
        fun a(x: Int, y: Int, z: Int): Boolean = air[(y * 16 + z) * 16 + x]
        // outside the chunk we can't see: assume solid, so a tunnel isn't cut short at the chunk edge
        fun solid(x: Int, y: Int, z: Int): Boolean = x !in 0..15 || z !in 0..15 || y < 0 || y >= rows || !a(x, y, z)

        // a cell is a corridor cell along X when it has [h] air above each other, solid floor / ceiling and solid walls to both sides (z-1, z+1)
        fun cellX(x: Int, y: Int, z: Int): Boolean {
            if (y < 1 || y + h >= rows) return false
            for (k in 0 until h) { if (!a(x, y + k, z) || !solid(x, y + k, z - 1) || !solid(x, y + k, z + 1)) return false }
            return solid(x, y - 1, z) && solid(x, y + h, z)
        }
        fun cellZ(x: Int, y: Int, z: Int): Boolean {
            if (y < 1 || y + h >= rows) return false
            for (k in 0 until h) { if (!a(x, y + k, z) || !solid(x - 1, y + k, z) || !solid(x + 1, y + k, z)) return false }
            return solid(x, y - 1, z) && solid(x, y + h, z)
        }
        for (y in 1 until rows - h) {
            val wy = baseY + y
            if (wy < lowestY.value || wy > highestY.value) continue
            for (z in 0..15) {                                   // runs along X
                var x = 0
                while (x < 16) {
                    if (!cellX(x, y, z)) { x++; continue }
                    val s = x
                    while (x < 16 && cellX(x, y, z)) x++
                    if (x - s >= need) out += Run(cx * 16 + s, wy, cz * 16 + z, cx * 16 + x - 1, cz * 16 + z, h)
                }
            }
            for (x in 0..15) {                                   // runs along Z
                var z = 0
                while (z < 16) {
                    if (!cellZ(x, y, z)) { z++; continue }
                    val s = z
                    while (z < 16 && cellZ(x, y, z)) z++
                    if (z - s >= need) out += Run(cx * 16 + x, wy, cz * 16 + s, cx * 16 + x, cz * 16 + z - 1, h)
                }
            }
            if (out.size > 60) break                              // a chunk full of corridors is a structure or a maze, not worth more boxes
        }
        if (shafts.value && out.size <= 60) {                     // straight vertical 1x1 shafts, walled in on all four sides
            fun cellY(x: Int, y: Int, z: Int) = a(x, y, z) && solid(x - 1, y, z) && solid(x + 1, y, z) && solid(x, y, z - 1) && solid(x, y, z + 1)
            for (x in 0..15) for (z in 0..15) {
                var y = 0
                while (y < rows) {
                    if (!cellY(x, y, z)) { y++; continue }
                    val s = y
                    while (y < rows && cellY(x, y, z)) y++
                    val wy = baseY + s
                    if (y - s >= need && wy + (y - s) >= lowestY.value && wy <= highestY.value)
                        out += Run(cx * 16 + x, wy, cz * 16 + z, cx * 16 + x, cz * 16 + z, y - s, vertical = true)
                }
            }
        }
        return out
    }

    /** A long tunnel in a chunk that just loaded, close to you: say which way it is. At most one hint every 15 seconds. */
    private fun maybeAlert(runs: List<Run>) {
        if (!enabled || !alert.value || !PlayerState.hasPosition) return
        val now = System.currentTimeMillis()
        if (now - lastAlert < 15_000L) return
        var best: Run? = null; var bestD = 128.0
        for (r in runs) {
            val len = if (r.vertical) r.h else maxOf(r.x1 - r.x0, r.z1 - r.z0) + 1
            if (len < 12) continue
            val d = PlayerState.dist((r.x0 + r.x1 + 1) / 2.0, r.y.toDouble(), (r.z0 + r.z1 + 1) / 2.0)
            if (d < bestD) { best = r; bestD = d }
        }
        val r = best ?: return
        lastAlert = now
        val cx = (r.x0 + r.x1 + 1) / 2.0; val cz = (r.z0 + r.z1 + 1) / 2.0
        actionBar(context, "\u00a76${if (r.vertical) "Shaft" else "Tunnel"} \u00a7f${arrowTo(PlayerState.x, PlayerState.z, PlayerState.yaw, cx, cz)} ${bestD.toInt()}m \u00a77(${r.x0} ${r.y} ${r.z0})", 80)
    }

    override fun espTargets(): List<EspTarget> {
        if (!enabled || !PlayerState.hasPosition) return emptyList()
        val px = PlayerState.x; val py = PlayerState.y; val pz = PlayerState.z
        val r = range.value.toDouble()
        val near = ArrayList<Pair<Double, Run>>()
        for (list in chunks.values) for (run in list) {
            val dx = (run.x0 + run.x1 + 1) / 2.0 - px; val dy = run.y - py; val dz = (run.z0 + run.z1 + 1) / 2.0 - pz
            val d = Math.sqrt(dx * dx + dy * dy + dz * dz)
            if (d <= r) near += d to run
        }
        near.sortBy { it.first }
        return near.take(maxBoxes.value).map { (_, run) ->
            val len = if (run.vertical) run.h else maxOf(run.x1 - run.x0, run.z1 - run.z0) + 1
            EspTarget((if (run.vertical) "shaft " else "tunnel ") + len, EspKind.BLOCK,
                run.x0.toDouble(), run.y.toDouble(), run.z0.toDouble(),
                run.x1 + 1.0, (run.y + run.h).toDouble(), run.z1 + 1.0,          // for a shaft h is its length, so the box is tall
                color = 0xFFFFA726.toInt(), wire = true, noTracer = !tracers.value)
        }
    }

    override fun status(): List<String> {
        val lines = ArrayList<String>()
        lines += "${chunks.values.sumOf { it.size }} tunnel stretches in ${chunks.size} chunks (read $read chunks)."
        if (waitingForAir > 0) lines += "Waiting to learn this server's air block ($waitingForAir chunks skipped)."
        if (unreadable > 0) lines += "$unreadable chunks had no readable block data."
        lines += "Looks for straight 1 x ${height.value} corridors, at least ${minLen.value} long. Chunks are read as they load."
        return lines
    }
}
