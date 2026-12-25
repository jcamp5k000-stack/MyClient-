package dev.myclient.app

import android.content.Context
import android.content.Intent
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread

class LiveDevice(val id: String, val lastSeen: Long, val version: String, val playing: Boolean, val online: Boolean)

/** What the key server knows about one key. */
class Live(
    val id: String, val name: String, val exp: String, val dev: String,
    val revoked: Boolean, val online: Boolean, val lastSeen: Long, val devices: List<LiveDevice>
)

/** One line in the owner's key list: a key made on this phone and/or a key the server has seen. */
class KeyRow(
    val id: String, val name: String, val exp: String, val dev: String,
    val key: String?, val createdText: String?, val live: Live?
) {
    fun revoked() = live?.revoked == true
    fun expired(): Boolean {
        if (exp == "0") return false
        return SimpleDateFormat("yyyyMMdd", Locale.US).format(Date()) > exp
    }
    fun online() = live?.online == true && !revoked()
    fun good() = !revoked() && !expired()
    fun daysLeft(): Int? {
        if (exp == "0") return null
        return runCatching {
            val f = SimpleDateFormat("yyyyMMdd", Locale.US)
            ((f.parse(exp)!!.time - f.parse(f.format(Date()))!!.time) / 86_400_000L).toInt()
        }.getOrNull()
    }
    fun playing() = live?.devices?.any { it.online && it.playing } == true
    fun status(): String = when {
        revoked() -> "REVOKED"
        expired() -> "EXPIRED"
        online() -> if (playing()) "ONLINE \u00B7 playing" else "ONLINE"
        else -> "ACTIVE"
    }
    fun statusColor(): Int = when {
        revoked() || expired() -> 0xFFFF6B6B.toInt()
        online() -> 0xFF66E08A.toInt()
        else -> 0xFFFFC857.toInt()
    }
    fun expiryText(): String {
        if (exp == "0") return "never expires"
        val left = daysLeft()
        return "expires ${exp.substring(0, 4)}-${exp.substring(4, 6)}-${exp.substring(6, 8)}" +
            (if (left != null && left >= 0) " (${left}d left)" else "")
    }
    fun deviceText(): String = if (dev == "*") "any phone" else "phone $dev"
}

/**
 * Optional online part of the key system. Every ~45 s the app tells the key server which key is in use, so the
 * owner can see who is online and revoke a key. If SERVER_URL is empty or the server cannot be reached,
 * everything keeps working offline exactly as before; only an explicit "revoked" answer locks a key.
 * The owner's phone manages the server by signing requests with the private key it already holds.
 */
object Online {

    /** Put your server address here before building, e.g. "https://jc-keys.onrender.com" (https only). */
    const val SERVER_URL = "https://jc-keys.jcamp5k000.workers.dev"

    /** Offline only: no server is ever contacted. Keys are checked on this phone (signature, expiry, device lock). */
    const val OFFLINE_ONLY = false

    val enabled: Boolean get() = !OFFLINE_ONLY && SERVER_URL.isNotBlank()

    @Volatile var cache: List<Live> = emptyList()
    @Volatile var error: String = ""
    @Volatile var cacheAt = 0L
    @Volatile private var busy = false
    @Volatile private var started = false

    private fun http(method: String, path: String, body: String, headers: Map<String, String>): Pair<Int, String>? = try {
        val c = URL(SERVER_URL.trimEnd('/') + path).openConnection() as HttpURLConnection
        c.requestMethod = method
        c.connectTimeout = 8000
        c.readTimeout = 8000
        c.setRequestProperty("Content-Type", "application/json")
        for ((k, v) in headers) c.setRequestProperty(k, v)
        if (method == "POST") {
            c.doOutput = true
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
        }
        val code = c.responseCode
        val text = (if (code in 200..299) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
        c.disconnect()
        Pair(code, text)
    } catch (t: Throwable) {
        null
    }

    private fun signed(ctx: Context, method: String, path: String, body: String): Pair<Int, String>? {
        val ts = System.currentTimeMillis().toString()
        val sig = KeyMaker.sign(ctx, "$ts\n$method\n$path\n$body".toByteArray(Charsets.UTF_8)) ?: return null
        return http(method, path, body, mapOf("X-Ts" to ts, "X-Sig" to sig))
    }

    /** Verify ONYX-format keys against the Supabase key registry. Runs on a worker thread. */
    fun verifySupabase(ctx: Context, key: String): License.Result {
        val app = ctx.applicationContext
        val connection = (URL("https://gtdcdomoewlcguadlboi.supabase.co/functions/v1/verify-onyx-key")
            .openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15000
            readTimeout = 15000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
        }
        return try {
            val body = JSONObject().put("key", key.trim())
                .put("device_id", License.deviceId(app)).put("app_version", "8.11").toString()
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val raw = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            val answer = runCatching { JSONObject(raw) }.getOrNull()
            if (code !in 200..299 || answer?.optBoolean("valid", false) != true) {
                License.clearOnlineCache(app)
                License.Result(false, answer?.optString("error")?.takeIf { it.isNotBlank() }
                    ?: "The key could not be verified. Check your connection and try again.")
            } else {
                val type = answer.optString("key_type", "rewarded")
                val expiry = answer.optString("expires_at").takeIf { it.isNotBlank() && it != "null" }
                License.cacheOnlineResult(app, key, type, expiry)
                License.Result(true, "Welcome", type, expiry ?: "never")
            }
        } catch (_: Throwable) {
            License.Result(false, "Couldn't reach the key server. Check your internet and try again.")
        } finally { connection.disconnect() }
    }

    // ------------------------------------------------------------ every phone: heartbeat

    /** Tells the server this key is in use. true = the owner revoked it, false = fine, null = server not set / unreachable. */
    fun heartbeat(app: Context, key: String): Boolean? {
        if (!enabled || key.isEmpty()) return null
        val ver = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull() ?: ""
        val playing = runCatching { Host.relay.running }.getOrDefault(false)
        val body = JSONObject().put("key", key).put("device", License.deviceId(app))
            .put("version", ver).put("playing", playing).toString()
        val r = http("POST", "/api/heartbeat", body, emptyMap()) ?: return null
        return runCatching {
            if (JSONObject(r.second).optBoolean("revoked", false)) true else if (r.first == 200) false else null
        }.getOrNull()
    }

    private fun onRevoked(app: Context, key: String) {
        License.revokeLocal(app, key)
        License.clear(app)
        Host.addLog("Your key was revoked by the owner.")
        runCatching { app.stopService(Intent(app, OverlayService::class.java)) }
        runCatching { if (Host.relay.running) Host.relay.stop() }
    }

    /** Starts the background heartbeat once per process. */
    fun start(ctx: Context) {
        if (!enabled || started) return
        started = true
        val app = ctx.applicationContext
        thread(isDaemon = true, name = "jc-online") {
            while (true) {
                runCatching {
                    val key = License.saved(app)
                    if (key.startsWith("JC-")) {
                        val revoked = heartbeat(app, key)
                        if (revoked == true) onRevoked(app, key)
                        else if (revoked == false) License.unrevokeLocal(app, key)
                    }
                }
                Thread.sleep(45_000)
            }
        }
    }

    // ------------------------------------------------------------ owner only

    /** Blocking: loads the key list from the server into [cache] (or sets [error]). */
    fun fetch(ctx: Context) {
        if (!enabled) { error = "Server not set"; return }
        cacheAt = System.currentTimeMillis()
        if (!KeyMaker.hasPrivateKey(ctx)) {
            error = "Paste your private key (Make keys, above) to see live status."
            return
        }
        val r = signed(ctx, "GET", "/api/admin/keys", "")
        if (r == null) { error = "Server not reachable."; return }
        if (r.first != 200) {
            error = if (r.first == 401) "Server rejected the owner signature (is this phone's clock right?)." else "Server error ${r.first}."
            return
        }
        runCatching {
            val arr = JSONObject(r.second).getJSONArray("keys")
            val out = ArrayList<Live>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val da = o.getJSONArray("devices")
                val devs = ArrayList<LiveDevice>()
                for (j in 0 until da.length()) {
                    val d = da.getJSONObject(j)
                    devs.add(LiveDevice(d.getString("id"), d.optLong("lastSeen", 0), d.optString("version", ""), d.optBoolean("playing", false), d.optBoolean("online", false)))
                }
                out.add(Live(o.getString("id"), o.getString("name"), o.getString("exp"), o.getString("dev"),
                    o.optBoolean("revoked", false), o.optBoolean("online", false), o.optLong("lastSeen", 0), devs))
            }
            cache = out
            error = ""
        }.onFailure { error = "Unreadable answer from the server." }
    }

    /** Refreshes in the background when the cached list is older than [maxAge]; [done] runs after a refresh finished. */
    fun refreshIfStale(ctx: Context, maxAge: Long = 10_000L, done: () -> Unit) {
        if (!enabled || busy || System.currentTimeMillis() - cacheAt < maxAge) return
        busy = true
        val app = ctx.applicationContext
        thread {
            try { fetch(app) } finally { busy = false }
            done()
        }
    }

    /** Revoke or restore a key by id. [done] gets an error message, or null when it worked. */
    fun setRevoked(ctx: Context, id: String, revoked: Boolean, done: (String?) -> Unit) {
        val app = ctx.applicationContext
        thread {
            val body = JSONObject().put("id", id).put("revoked", revoked).toString()
            val r = signed(app, "POST", "/api/admin/revoke", body)
            val err: String? = when {
                r == null -> "Server not reachable."
                r.first == 200 -> null
                else -> (runCatching { JSONObject(r.second).optString("message") }.getOrNull() ?: "").ifEmpty { "Server error ${r.first}." }
            }
            if (err == null) fetch(app)
            done(err)
        }
    }

    /** Keys made on this phone, merged with what the server has seen (plus keys made elsewhere that the server knows). */
    fun rows(ctx: Context): List<KeyRow> {
        val live = cache.associateBy { it.id }
        val rows = ArrayList<KeyRow>()
        val ids = HashSet<String>()
        for (k in KeyMaker.issued(ctx)) {
            val id = License.keyId(k.key)
            ids.add(id)
            rows.add(KeyRow(id, k.name, k.exp, k.dev, k.key, k.createdText(), live[id]))
        }
        for (l in cache) if (l.id !in ids) rows.add(KeyRow(l.id, l.name, l.exp, l.dev, null, null, l))
        return rows
    }

    fun ago(ts: Long): String {
        if (ts <= 0L) return "never"
        val s = (System.currentTimeMillis() - ts) / 1000
        return when {
            s < 60 -> "just now"
            s < 3600 -> "${s / 60}m ago"
            s < 86400 -> "${s / 3600}h ago"
            else -> "${s / 86400}d ago"
        }
    }
}
