package dev.myclient.app

import android.content.Context
import android.provider.Settings
import android.util.Base64
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Offline key system. A key is "JC-" + payload + "." + signature, where the payload is "name|expiry|device".
 * Only the owner's private key (kept outside this project, see keygen.py) can create a valid signature,
 * so keys cannot be made up. Expiry uses the phone's clock; "device" locks a key to one phone.
 */
object License {

    internal const val PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEuIJnFJHHlT2A0JuExzN3GUSGGau+oWFacsnu0G4v9KYWCiRImpFYQ72ifBlKyXYZN63e7ENgSU3JMfZdp6sRpw=="

    /** Low-privilege key that signs the automatic 1-day free keys (name "free" only, always with an expiry). It can never make an owner key. */
    internal const val FREE_PUBLIC_KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEGB8M32EZGD8DPa3AcCmjWJEj0Z5Gotgm5CnqSBUhCSi0V9BPcdVgAtU8YgX8k7P254+xF0tQSytv0RaieiG1BQ=="

    /** Public key page. Each person enters their own device ID on the page; it is never put in the URL. */
    const val GET_KEY_URL = "https://jcamp5k000-stack.github.io/Donut-website-working/key.html"

    class Result(val ok: Boolean, val message: String, val name: String = "", val expiry: String = "")

    private const val FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    /** Short id of this phone, shown on the key screen so the owner can issue a device-locked key. */
    fun deviceId(ctx: Context): String {
        val raw = Settings.Secure.getString(ctx.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val h = MessageDigest.getInstance("SHA-256").digest(("jc:" + raw).toByteArray())
        return h.joinToString("") { "%02x".format(it) }.take(10)
    }

    /** Stable UUID-form device identifier for the Minecraft Bedrock login chain. */
    fun minecraftDeviceId(ctx: Context): String =
        java.util.UUID.nameUUIDFromBytes(("onyx-minecraft:" + deviceId(ctx)).toByteArray(Charsets.UTF_8)).toString()

    fun check(ctx: Context, key: String): Result {
        try {
            val k = key.trim()
            if (k.startsWith("ONYX-")) return onlineCachedResult(ctx, k)
                ?: Result(false, "Connect to the internet and verify this ONYX key.")
            if (!k.startsWith("JC-") || !k.contains('.')) return Result(false, "Enter a valid ONYX key.")
            val (p, s) = k.removePrefix("JC-").split('.', limit = 2)
            val payload = Base64.decode(p, FLAGS)
            val sig = Base64.decode(s, FLAGS)
            fun verifies(pubB64: String): Boolean {
                val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(pubB64, Base64.DEFAULT)))
                return Signature.getInstance("SHA256withECDSA").run { initVerify(pub); update(payload); verify(sig) }
            }
            val mainOk = verifies(PUBLIC_KEY)
            val freeOk = !mainOk && verifies(FREE_PUBLIC_KEY)
            if (!mainOk && !freeOk) return Result(false, "Invalid key.")
            if (keyId(k) in revokedIds(ctx)) return Result(false, "This key was revoked by the owner.")
            val f = String(payload).split('|')
            if (f.size != 3) return Result(false, "Invalid key.")
            val (name, exp, dev) = f
            // keys from the free-key signer may only be "free" keys and must expire
            if (freeOk && (name != "free" || exp == "0")) return Result(false, "Invalid key.")
            if (exp != "0") {
                val today = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                if (today > exp) return Result(false, "This key expired on $exp.")
            }
            if (dev != "*" && dev != deviceId(ctx)) return Result(false, "This key is locked to a different phone.")
            return Result(true, "Welcome, $name", name, if (exp == "0") "never" else exp)
        } catch (t: Throwable) {
            return Result(false, "Invalid key.")
        }
    }

    private fun onlineCachedResult(ctx: Context, key: String): Result? {
        val p = prefs(ctx)
        val hash = MessageDigest.getInstance("SHA-256").digest(key.trim().uppercase().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        if (p.getString("online_key_hash", null) != hash) return null
        if (p.getString("online_device", null) != deviceId(ctx)) return null
        val checked = p.getLong("online_checked_at", 0L)
        if (checked <= 0L || System.currentTimeMillis() - checked > 6 * 60 * 60 * 1000L) return null
        val type = p.getString("online_key_type", "rewarded") ?: "rewarded"
        val expiry = p.getString("online_expires_at", "") ?: ""
        return Result(true, "Welcome", type, expiry.ifBlank { "never" })
    }

    fun cacheOnlineResult(ctx: Context, key: String, keyType: String, expiresAt: String?) {
        val hash = MessageDigest.getInstance("SHA-256").digest(key.trim().uppercase().toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        prefs(ctx).edit().putString("online_key_hash", hash)
            .putString("online_device", deviceId(ctx))
            .putLong("online_checked_at", System.currentTimeMillis())
            .putString("online_key_type", keyType)
            .putString("online_expires_at", expiresAt ?: "").apply()
    }

    fun clearOnlineCache(ctx: Context) {
        prefs(ctx).edit().remove("online_key_hash").remove("online_device")
            .remove("online_checked_at").remove("online_key_type").remove("online_expires_at").apply()
    }

    /** What is inside a key whose signature is genuine. [free] = signed by the free-key signer. Expiry, device and revocation are NOT looked at here. */
    class Parsed(val name: String, val exp: String, val dev: String, val free: Boolean)

    fun parse(key: String): Parsed? {
        try {
            val k = key.trim()
            if (!k.startsWith("JC-") || !k.contains('.')) return null
            val (p, s) = k.removePrefix("JC-").split('.', limit = 2)
            val payload = Base64.decode(p, FLAGS)
            val sig = Base64.decode(s, FLAGS)
            fun verifies(pubB64: String): Boolean {
                val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(pubB64, Base64.DEFAULT)))
                return Signature.getInstance("SHA256withECDSA").run { initVerify(pub); update(payload); verify(sig) }
            }
            val main = verifies(PUBLIC_KEY)
            val free = !main && verifies(FREE_PUBLIC_KEY)
            if (!main && !free) return null
            val f = String(payload).split('|')
            if (f.size != 3) return null
            return Parsed(f[0], f[1], f[2], free)
        } catch (t: Throwable) {
            return null
        }
    }

    /** Short stable id of a key (same on the key server). */
    fun keyId(key: String): String =
        MessageDigest.getInstance("SHA-256").digest(key.trim().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }.take(16)

    private fun revokedIds(ctx: Context): Set<String> = prefs(ctx).getStringSet("revoked", emptySet()) ?: emptySet()

    /** Remembered on this phone so a revoked key stays locked even without internet. */
    fun revokeLocal(ctx: Context, key: String) {
        prefs(ctx).edit().putStringSet("revoked", HashSet(revokedIds(ctx)) + keyId(key)).apply()
    }

    fun unrevokeLocal(ctx: Context, key: String) {
        val id = keyId(key)
        if (id in revokedIds(ctx)) prefs(ctx).edit().putStringSet("revoked", HashSet(revokedIds(ctx)) - id).apply()
    }

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("license", Context.MODE_PRIVATE)

    // The license key is stored only as ciphertext in app-private storage. The AES key
    // lives in Android Keystore, so copying the file to another device is not sufficient.
    private fun localFile(ctx: Context) = java.io.File(ctx.applicationContext.filesDir, "license.key.enc")

    @Volatile private var migrated = false

    fun saved(ctx: Context): String {
        val app = ctx.applicationContext
        DeviceVault.read(localFile(app))?.let { return it.trim() }

        // One-time migration from earlier builds. Remove the old plaintext copies immediately
        // after successfully moving the key into the device-bound vault.
        if (!migrated) {
            migrated = true
            val prefs = prefs(app)
            val oldPrefs = prefs.getString("key", "") ?: ""
            val oldPrivate = java.io.File(app.filesDir, "license.key")
            val oldExternal = java.io.File(ConfigStore.dir(), "license.key")
            val legacy = oldPrefs.ifEmpty {
                runCatching { if (oldPrivate.exists()) oldPrivate.readText().trim() else "" }.getOrDefault("")
            }.ifEmpty {
                runCatching { if (ConfigStore.hasAccess(app) && oldExternal.exists()) oldExternal.readText().trim() else "" }.getOrDefault("")
            }
            if (legacy.startsWith("JC-")) {
                runCatching { DeviceVault.write(localFile(app), legacy) }
                prefs.edit().remove("key").commit()
            }
            runCatching { oldPrivate.delete() }
            if (runCatching { ConfigStore.hasAccess(app) }.getOrDefault(false)) runCatching { oldExternal.delete() }
        }
        return DeviceVault.read(localFile(app))?.trim().orEmpty()
    }

    fun save(ctx: Context, key: String) {
        val app = ctx.applicationContext
        val k = key.trim()
        require(k.startsWith("JC-") || k.startsWith("ONYX-")) { "Invalid client key" }
        DeviceVault.write(localFile(app), k)
        prefs(app).edit().remove("key").commit()
        runCatching { java.io.File(app.filesDir, "license.key").delete() }
        if (runCatching { ConfigStore.hasAccess(app) }.getOrDefault(false)) {
            runCatching { java.io.File(ConfigStore.dir(), "license.key").delete() }
        }
    }

    /** Forgets the key on this device. */
    fun clear(ctx: Context) {
        val app = ctx.applicationContext
        DeviceVault.delete(localFile(app))
        clearOnlineCache(app)
        prefs(app).edit().remove("key").commit()
    }

    /**
     * True only when the key saved on this phone is valid right now AND is the owner key: a JC- key signed with the
     * main private key and named "owner". Online (ONYX-) keys and free keys never count, whatever the server says.
     * Gates every owner-only screen.
     */
    fun isOwner(ctx: Context): Boolean {
        if (Host.keyless) return false
        val k = saved(ctx).trim()
        val signed = parse(k) ?: return false      // null for ONYX- keys and bad signatures
        if (signed.free || signed.name != "owner") return false
        val r = check(ctx, k)
        return r.ok
    }

    /** True when a saved key is valid right now. Checked again before the menu or relay starts. */
    fun isValid(ctx: Context): Boolean = saved(ctx).isNotEmpty() && check(ctx, saved(ctx)).ok
}
