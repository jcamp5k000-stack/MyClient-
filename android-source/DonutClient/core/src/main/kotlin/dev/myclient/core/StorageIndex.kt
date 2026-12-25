package dev.myclient.core

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Every storage block (chest, barrel, shulker, spawner...) seen in the loaded chunks.
 * [dev.myclient.core.modules.StorageFinder] fills it; StorageFinder's ESP, BaseFinder, SpawnerFinder and
 * ShulkerFinder all read from it, so the chunk data is only parsed once.
 *
 * Performance: positions are packed into a Long key (no string building), and [snapshot] / [ofType] hand out
 * a cached copy that is rebuilt at most ~3 times a second, no matter how many modules ask for it.
 */
object StorageIndex {
    /** [live] = seen in a chunk loaded this session; false = remembered from an earlier session (may be gone now). */
    class Pt(val type: String, val x: Int, val y: Int, val z: Int, val live: Boolean = true)

    private val points = ConcurrentHashMap<Long, Pt>()

    /** Folder for the remembered storage files (set by the app) and the server being played ("host:port", set by the relay). */
    @Volatile var storeDir: File? = null
    @Volatile var serverKey: String = ""

    private fun storeFile(dim: Int): File? {
        val d = storeDir ?: return null
        if (serverKey.isEmpty()) return null
        val safe = serverKey.filter { it.isLetterOrDigit() || it == '.' || it == '-' }.take(60)
        return File(d, "storage_${safe}_$dim.txt")
    }

    /** Mirrors StorageESP's "rememberStorage" switch, and the dimension last saved/loaded, so a disconnect can save without knowing either. */
    @Volatile var persist = true
    @Volatile private var lastDim = 0

    /** Called when the game or the server disconnects: whatever was found this session is written right away. */
    fun saveLast() { if (persist) save(lastDim) }

    /** Writes everything remembered for this server + dimension (in the background). Never writes an empty list over a file. */
    fun save(dim: Int) {
        lastDim = dim
        val f = storeFile(dim) ?: return
        val list = points.values.toList()
        if (list.isEmpty()) return
        Worker.post {
            f.parentFile?.mkdirs()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.bufferedWriter().use { w -> for (p in list) { w.write("${p.type} ${p.x} ${p.y} ${p.z}"); w.newLine() } }
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    /** Loads what was remembered for this server + dimension. Those blocks count as not live until a loaded chunk confirms them. */
    fun load(dim: Int) {
        lastDim = dim
        val f = storeFile(dim) ?: return
        if (!f.exists()) return
        Worker.post {
            try {
                var n = 0
                f.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        if (n >= 60000) break
                        val t = line.split(' ')
                        if (t.size != 4) continue
                        val x = t[1].toIntOrNull() ?: continue; val y = t[2].toIntOrNull() ?: continue; val z = t[3].toIntOrNull() ?: continue
                        val k = key(x, y, z)
                        if (!points.containsKey(k)) { points[k] = Pt(t[0], x, y, z, live = false); n++ }
                    }
                }
                version.incrementAndGet()
            } catch (_: Throwable) { }
        }
    }

    /** Bumped on every change so readers can cache work until something new arrives. */
    val version = AtomicInteger(0)

    /** Bumped on [clear]: background tasks started before a world change use it to drop their stale results. */
    val epoch = AtomicInteger(0)

    val size: Int get() = points.size

    private fun key(x: Int, y: Int, z: Int): Long =
        ((x.toLong() and 0x3FFFFFFL) shl 38) or ((z.toLong() and 0x3FFFFFFL) shl 12) or (y.toLong() and 0xFFFL)

    /** Returns true if this position was not known yet. */
    fun put(type: String, x: Int, y: Int, z: Int, overwrite: Boolean = true): Boolean {
        // Reject impossible coordinates before they enter the persistent index. This also protects
        // against malformed/custom block-entity packets on busy multiplayer servers.
        if (y !in -64..512 || kotlin.math.abs(x.toLong()) > 30_000_000L || kotlin.math.abs(z.toLong()) > 30_000_000L) return false
        val k = key(x, y, z)
        var changed = false
        var inserted = false
        points.compute(k) { _, old ->
            if (old != null && !overwrite) return@compute old
            val next = Pt(type, x, y, z, live = true)
            if (old == null) { inserted = true; changed = true }
            else if (old.type != type || !old.live) changed = true
            next
        }
        if (changed) version.incrementAndGet()
        return inserted
    }

    /**
     * Keeps memory bounded without ever refusing NEW (nearby) storage: when more than [max] blocks are remembered, the ones
     * farthest from ([px], [pz]) are forgotten. (Before, a full index silently ignored every new chunk, so after a long
     * flight the ESP stopped showing anything new.)
     */
    fun trim(max: Int, px: Double, pz: Double) {
        if (points.size <= max) return
        val keep = (max * 0.85).toInt()
        val sorted = points.entries.sortedBy { val dx = it.value.x + 0.5 - px; val dz = it.value.z + 0.5 - pz; dx * dx + dz * dz }
        for (i in keep until sorted.size) points.remove(sorted[i].key)
        version.incrementAndGet()
    }

    /** Forgets one block (it was broken or replaced). */
    fun remove(x: Int, y: Int, z: Int): Boolean {
        val had = points.remove(key(x, y, z)) != null
        if (had) version.incrementAndGet()
        return had
    }

    /**
     * A chunk (or one section of it, [yMin]..[yMax]) was sent again: drop what we remembered there and store [fresh] instead,
     * so storage that was broken since is not drawn any more. Only bumps [version] when something really changed.
     */
    fun replaceRegion(cx: Int, cz: Int, yMin: Int, yMax: Int, fresh: List<Pt>) {
        var changed = false
        val old = HashMap<Long, Pt>()
        val it = points.entries.iterator()
        while (it.hasNext()) {
            val e = it.next()
            val p = e.value
            if ((p.x shr 4) == cx && (p.z shr 4) == cz && p.y in yMin..yMax) { old[e.key] = p; it.remove() }
        }
        for (p in fresh) {
            val k = key(p.x, p.y, p.z)
            val prev = old.remove(k)
            if (prev == null || prev.type != p.type) changed = true
            points[k] = p
        }
        if (old.isNotEmpty()) changed = true
        if (changed) version.incrementAndGet()
    }

    /** Everything remembered in chunk ([cx], [cz]) between [yMin] and [yMax]. */
    fun pointsIn(cx: Int, cz: Int, yMin: Int, yMax: Int): List<Pt> =
        points.values.filter { (it.x shr 4) == cx && (it.z shr 4) == cz && it.y in yMin..yMax }

    fun clear() {
        points.clear()
        epoch.incrementAndGet()
        version.incrementAndGet()
        snapVer = -1
    }

    // ---- cached read side ----
    @Volatile private var snapVer = -1
    @Volatile private var snapAt = 0L
    @Volatile private var snap: List<Pt> = emptyList()
    @Volatile private var byType: Map<String, List<Pt>> = emptyMap()

    private fun refreshSnap() {
        val v = version.get()
        if (v == snapVer) return
        val now = System.currentTimeMillis()
        if (snapVer != -1 && now - snapAt < 300) return     // chunks are streaming in: reuse the last copy for a moment
        synchronized(this) {
            val v2 = version.get()
            if (v2 == snapVer) return
            val list = points.values.toList()
            snap = list
            byType = list.groupBy { it.type }
            snapVer = v2
            snapAt = now
        }
    }

    fun snapshot(): List<Pt> { refreshSnap(); return snap }

    fun ofType(type: String): List<Pt> { refreshSnap(); return byType[type] ?: emptyList() }
}
