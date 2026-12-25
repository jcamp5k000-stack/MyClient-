package dev.myclient.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

/**
 * Time-synced lyrics from LRCLIB (https://lrclib.net, free, no account). Spotify's media session does not carry lyrics, so they
 * are looked up by title + artist (+ length) and cached per track for this run.
 */
object LyricsProvider {
    class Line(val timeMs: Long, val text: String)

    enum class State { IDLE, LOADING, READY, NONE }

    class Result(val state: State, val lines: List<Line> = emptyList())

    private val cache = ConcurrentHashMap<String, Result>()
    private val loading = ConcurrentHashMap.newKeySet<String>()

    fun key(title: String, artist: String, durationMs: Long) = "$title|$artist|${durationMs / 1000}"

    /** What is known right now; starts a background lookup the first time a track is asked for. */
    fun get(title: String, artist: String, album: String, durationMs: Long): Result {
        if (title.isBlank()) return Result(State.IDLE)
        val k = key(title, artist, durationMs)
        cache[k]?.let { return it }
        if (loading.add(k)) {
            Thread {
                val res = try { fetch(title, artist, album, durationMs) } catch (_: Throwable) { null }
                // a failed network call is not remembered as "no lyrics", so it is tried again next time
                if (res != null) cache[k] = res
                loading.remove(k)
            }.apply { isDaemon = true; start() }
        }
        return Result(State.LOADING)
    }

    private fun fetch(title: String, artist: String, album: String, durationMs: Long): Result? {
        fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
        val cleanTitle = title.replace(Regex("\\s*[(\\[-].*(remaster|live|version|mono|stereo).*$", RegexOption.IGNORE_CASE), "").trim().ifBlank { title }
        val sec = (durationMs / 1000).toInt()
        // 1) exact lookup
        var url = "https://lrclib.net/api/get?track_name=${enc(cleanTitle)}&artist_name=${enc(artist)}" +
            (if (album.isNotBlank()) "&album_name=${enc(album)}" else "") + (if (sec > 0) "&duration=$sec" else "")
        http(url)?.let { body ->
            val lines = parseLrc(JSONObject(body).optString("syncedLyrics", ""))
            if (lines.isNotEmpty()) return Result(State.READY, lines)
        }
        // 2) search, closest length wins
        url = "https://lrclib.net/api/search?track_name=${enc(cleanTitle)}&artist_name=${enc(artist)}"
        val body = http(url) ?: return null
        val arr = JSONArray(body)
        var best: String? = null
        var bestDiff = Int.MAX_VALUE
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val synced = o.optString("syncedLyrics", "")
            if (synced.isBlank()) continue
            val diff = if (sec > 0) Math.abs(o.optDouble("duration", sec.toDouble()).toInt() - sec) else 0
            if (diff < bestDiff) { bestDiff = diff; best = synced }
        }
        val lines = parseLrc(best ?: "")
        return if (lines.isNotEmpty()) Result(State.READY, lines) else Result(State.NONE)
    }

    private fun http(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        return try {
            c.connectTimeout = 6000; c.readTimeout = 8000
            c.setRequestProperty("User-Agent", "DonutClient (lyrics)")
            if (c.responseCode == 404) null
            else if (c.responseCode != 200) throw java.io.IOException("http ${c.responseCode}")
            else c.inputStream.bufferedReader().use { it.readText() }
        } finally { c.disconnect() }
    }

    /** "[01:23.45] words" -> Line(83450, "words"). Several stamps on one line are all kept. Empty text = an instrumental gap. */
    fun parseLrc(lrc: String): List<Line> {
        val out = ArrayList<Line>()
        val stamp = Regex("\\[(\\d{1,3}):(\\d{2})(?:[.:](\\d{1,3}))?]")
        for (raw in lrc.lines()) {
            val stamps = stamp.findAll(raw).toList()
            if (stamps.isEmpty()) continue
            val text = raw.substring(stamps.last().range.last + 1).trim()
            for (m in stamps) {
                val min = m.groupValues[1].toLong()
                val s = m.groupValues[2].toLong()
                val frac = m.groupValues[3]
                val ms = if (frac.isEmpty()) 0L else (frac.padEnd(3, '0').take(3)).toLong()
                out += Line(min * 60_000 + s * 1000 + ms, text)
            }
        }
        out.sortBy { it.timeMs }
        return out
    }
}
