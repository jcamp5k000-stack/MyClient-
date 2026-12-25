package dev.myclient.core.net

/** Asks for the next few resource pack pieces early, so the game doesn't wait a full round trip for every piece. */
internal class PackPrefetch(private val window: Int = 12) {
    class Plan(val cached: ByteArray?, val fetch: List<Int>)

    private val counts = HashMap<String, Int>()
    private val asked = HashSet<Pair<String, Int>>()     // requested from the server, not yet given to the game
    private val waiting = HashSet<Pair<String, Int>>()   // the game is waiting for these
    private val held = HashMap<Pair<String, Int>, ByteArray>()

    /** The server just announced a pack: returns the first pieces to request right away, before the game asks for any. */
    @Synchronized fun info(pack: String, count: Int): List<Int> {
        counts[pack] = count
        val first = ArrayList<Int>()
        for (i in 0 until minOf(window, count)) if (asked.add(pack to i)) first.add(i)
        return first
    }

    @Synchronized fun onGameRequest(pack: String, index: Int): Plan {
        val key = pack to index
        val cached = held.remove(key)
        val fetch = ArrayList<Int>()
        if (cached != null) asked.remove(key)
        else {
            waiting.add(key)
            if (asked.add(key)) fetch.add(index)
        }
        val last = (counts[pack] ?: 0) - 1
        for (i in index + 1..minOf(index + window, last)) if (asked.add(pack to i)) fetch.add(i)
        return Plan(cached, fetch)
    }

    /** True: pass it to the game now. False: it arrived early and is kept until the game asks. */
    @Synchronized fun onServerData(pack: String, index: Int, bytes: () -> ByteArray): Boolean {
        val key = pack to index
        if (waiting.remove(key)) { asked.remove(key); return true }
        if (key !in asked) return true
        held[key] = bytes()
        return false
    }

    @Synchronized fun clear() { counts.clear(); asked.clear(); waiting.clear(); held.clear() }
}
