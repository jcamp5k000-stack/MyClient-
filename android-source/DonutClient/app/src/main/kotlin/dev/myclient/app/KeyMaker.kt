package dev.myclient.app

import android.content.Context
import android.util.Base64
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Owner-only key maker that runs on the phone. The private signing key is pasted in ONCE and stays in this
 * app's private storage on that phone only; it is never part of the APK or the project.
 */
object KeyMaker {

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("keymaker", Context.MODE_PRIVATE)
    private const val FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    fun hasPrivateKey(ctx: Context): Boolean = !prefs(ctx).getString("pk", "").isNullOrEmpty()

    fun removePrivateKey(ctx: Context) { prefs(ctx).edit().remove("pk").apply() }

    private fun load(ctx: Context): PrivateKey? {
        val b64 = prefs(ctx).getString("pk", null) ?: return null
        return runCatching {
            KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(b64, Base64.DEFAULT)))
        }.getOrNull()
    }

    /** Accepts the text of jc_private_key.txt (PEM). Returns an error message, or null when it worked. */
    fun importPrivateKey(ctx: Context, text: String): String? {
        val body = text.lines().filter { !it.startsWith("-----") }.joinToString("").filter { !it.isWhitespace() }
        if (body.isEmpty()) return "Paste the whole text of the private key file."
        return try {
            val der = Base64.decode(body, Base64.DEFAULT)
            val priv = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(der))
            // prove it is the key that matches the public key inside this app
            val test = "test".toByteArray()
            val sig = Signature.getInstance("SHA256withECDSA").run { initSign(priv); update(test); sign() }
            val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(License.PUBLIC_KEY, Base64.DEFAULT)))
            val ok = Signature.getInstance("SHA256withECDSA").run { initVerify(pub); update(test); verify(sig) }
            if (!ok) return "That private key does not match this app."
            prefs(ctx).edit().putString("pk", Base64.encodeToString(der, Base64.NO_WRAP)).apply()
            null
        } catch (t: Throwable) {
            "Could not read that key."
        }
    }

    /** Signs [data] with the owner's private key (used to prove to the key server that the owner is asking). */
    fun sign(ctx: Context, data: ByteArray): String? {
        val priv = load(ctx) ?: return null
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(priv); update(data); sign() }
        return Base64.encodeToString(sig, FLAGS)
    }

    /** One key this phone has issued. [exp] is "0" (never) or yyyyMMdd; [dev] is "*" or a device id. */
    class Issued(val name: String, val created: Long, val exp: String, val dev: String, val key: String) {
        private fun today() = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        fun active(): Boolean = exp == "0" || today() <= exp
        /** Whole days left, or null for a key that never expires. Negative once expired. */
        fun daysLeft(): Int? {
            if (exp == "0") return null
            return runCatching {
                val f = SimpleDateFormat("yyyyMMdd", Locale.US)
                val end = f.parse(exp)!!.time
                val now = f.parse(today())!!.time
                ((end - now) / 86_400_000L).toInt()
            }.getOrNull()
        }
        fun expiryText(): String = if (exp == "0") "never expires" else "expires ${exp.substring(0, 4)}-${exp.substring(4, 6)}-${exp.substring(6, 8)}"
        fun deviceText(): String = if (dev == "*") "any phone" else "phone $dev"
        fun createdText(): String = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date(created))
    }

    /** A second private copy of the list, so losing the preferences does not lose every key you made. */
    private fun ledgerFile(ctx: Context) = java.io.File(ctx.applicationContext.filesDir, "keys_ledger.json")

    /** Every key made on this phone, newest first. Lives only in this app's private storage. */
    fun issued(ctx: Context): List<Issued> {
        val raw = (prefs(ctx).getString("ledger", "") ?: "").ifEmpty { runCatching { ledgerFile(ctx).readText() }.getOrDefault("") }
        if (raw.isEmpty()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Issued(o.getString("n"), o.getLong("t"), o.getString("e"), o.getString("d"), o.getString("k"))
            }
        }.getOrDefault(emptyList()).sortedByDescending { it.created }
    }

    private fun writeIssued(ctx: Context, list: List<Issued>) {
        val arr = JSONArray()
        for (k in list) arr.put(JSONObject().put("n", k.name).put("t", k.created).put("e", k.exp).put("d", k.dev).put("k", k.key))
        prefs(ctx).edit().putString("ledger", arr.toString()).commit()
        runCatching { ledgerFile(ctx).writeText(arr.toString()) }
    }

    class ImportResult(val added: Int, val already: Int, val expired: Int, val invalid: Int)

    /**
     * Adds keys made earlier (by this or an older version, on this or another phone) to the list of active keys. Every key in [text]
     * is checked against the app's signing key, so only genuine owner keys are added; expired ones and ones already listed are skipped.
     */
    fun importKeys(ctx: Context, text: String): ImportResult {
        val have = issued(ctx).map { it.key }.toHashSet()
        val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
        val add = ArrayList<Issued>()
        var already = 0; var expired = 0; var invalid = 0
        for (k in Regex("JC-[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+").findAll(text).map { it.value }.distinct()) {
            val p = License.parse(k)
            if (p == null || p.free) { invalid++; continue }                 // not genuine, or a free key (not an owner key)
            if (k in have) { already++; continue }
            if (p.exp != "0" && today > p.exp) { expired++; continue }
            add += Issued(p.name, System.currentTimeMillis() - add.size, p.exp, p.dev, k)   // when it was really made is unknown: "now"
        }
        if (add.isNotEmpty()) writeIssued(ctx, issued(ctx) + add)
        return ImportResult(add.size, already, expired, invalid)
    }

    /** Every active key in the list, one per line (to move them to another phone or keep a copy). */
    fun exportActive(ctx: Context): String = issued(ctx).filter { it.active() }.joinToString("\n") { it.key }

    fun forget(ctx: Context, key: String) { writeIssued(ctx, issued(ctx).filter { it.key != key }) }

    /** days <= 0 means never expires; device "" or "*" means any phone. */
    fun make(ctx: Context, name: String, days: Int, device: String): String? {
        val priv = load(ctx) ?: return null
        val cleanName = name.replace("|", "").trim().ifEmpty { return null }
        val exp = if (days <= 0) "0" else {
            val c = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, days) }
            SimpleDateFormat("yyyyMMdd", Locale.US).format(c.time)
        }
        val dev = device.trim().ifEmpty { "*" }
        val payload = "$cleanName|$exp|$dev".toByteArray()
        val sig = Signature.getInstance("SHA256withECDSA").run { initSign(priv); update(payload); sign() }
        val key = "JC-" + Base64.encodeToString(payload, FLAGS) + "." + Base64.encodeToString(sig, FLAGS)
        writeIssued(ctx, issued(ctx) + Issued(cleanName, System.currentTimeMillis(), exp, dev, key))
        return key
    }
}
