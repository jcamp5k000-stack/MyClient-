package dev.myclient.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import dev.myclient.core.ConfigBundle
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Properties
import java.util.concurrent.Executors

/**
 * Keeps your settings OUTSIDE the app, so they survive uninstalling / re-installing / downloading a new build.
 *
 * Why: Android deletes an app's private storage when you uninstall it, and builds from GitHub Actions are signed with a
 * different debug key every time, so a new version can only be installed after removing the old one. The private copy of
 * your config is gone then. This store mirrors everything into a normal folder on the phone:
 *
 *     /sdcard/jcamptyz/current.properties     module switches + settings (what you had on when you left)
 *     /sdcard/jcamptyz/configs/<name>.properties   your named configs
 *     /sdcard/jcamptyz/ui.properties          GUI look, floating buttons, favourites, server address
 *
 * The first time a fresh install has storage access it RESTORES from that folder (your old state is kept as the
 * config "before-restore"); after that the app's own copy is the master and the folder is its mirror.
 *
 * It needs "All files access" (Android 11+) or the storage permission (Android 9-10), granted once from the app.
 * Without it everything still works exactly as before, just without the survive-a-reinstall copy. The Export / Import
 * buttons (one text file you pick the place for, e.g. Downloads) work without any permission.
 */
object ConfigStore {

    private const val DIR = "jcamptyz"
    private const val BEFORE_RESTORE = "before-restore"

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    @Volatile var lastBackupAt = 0L
        private set
    @Volatile var lastMessage = ""
        private set

    fun dir(): File = File(Environment.getExternalStorageDirectory(), DIR)

    // ---------------------------------------------------------------- permission

    fun hasAccess(ctx: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else ctx.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED

    /** Android 11+: the system screen for "All files access". Android 9-10 uses the normal runtime permission instead. */
    fun accessIntent(ctx: Context): Intent? =
        if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        else null

    // ---------------------------------------------------------------- start-up restore

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences("backup_state", Context.MODE_PRIVATE)

    /** Has this install already met the backup folder (restored from it or written to it)? */
    fun handshakeDone(ctx: Context) = prefs(ctx).getBoolean("handshake", false)

    /**
     * Call BEFORE the config is loaded. On the first start with storage access, copies the backup folder over this
     * install's files. Returns true when something was restored (so a caller that is already running can reload).
     */
    @Synchronized
    fun handshake(ctx: Context, cfgFile: File, cfgDir: File): Boolean {
        val app = ctx.applicationContext
        if (handshakeDone(app) || !hasAccess(app)) return false
        var restored = false
        try {
            val d = dir()
            val extCur = File(d, "current.properties")
            val extCfgs = File(d, "configs").listFiles { f -> f.extension == "properties" }?.toList() ?: emptyList()
            val extUi = File(d, "ui.properties")
            if (extCur.exists() || extCfgs.isNotEmpty() || extUi.exists()) {
                cfgDir.mkdirs()
                if (cfgFile.exists()) cfgFile.copyTo(File(cfgDir, "$BEFORE_RESTORE.properties"), overwrite = true)
                if (extCur.exists()) { extCur.copyTo(cfgFile, overwrite = true); cfgFile.setLastModified(extCur.lastModified()) }
                for (f in extCfgs) {
                    val t = File(cfgDir, f.name)
                    if (f.nameWithoutExtension == BEFORE_RESTORE && t.exists()) continue   // keep the safety copy we just made
                    f.copyTo(t, overwrite = true)
                }
                if (extUi.exists()) runCatching { restoreUi(app, Properties().apply { extUi.inputStream().use { load(it) } }) }
                restored = true
                lastMessage = "Restored your settings from ${d.path}"
            }
            prefs(app).edit().putBoolean("handshake", true).apply()
        } catch (t: Throwable) {
            lastMessage = "Restore failed: ${t.message}"
        }
        return restored
    }

    // ---------------------------------------------------------------- backup

    /** Debounced: copies everything to the backup folder a couple of seconds after the last change. */
    fun schedule(ctx: Context) {
        val app = ctx.applicationContext
        main.removeCallbacksAndMessages(this)
        main.postAtTime({ io.execute { backupNow(app) } }, this, android.os.SystemClock.uptimeMillis() + 2500L)
    }

    /** Mirrors this install's files into the backup folder. Safe to call from any thread. */
    @Synchronized
    fun backupNow(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (!hasAccess(app)) { lastMessage = "No storage access: not protected from reinstall."; return false }
        if (!handshakeDone(app)) {
            // never overwrite an old backup with a brand-new install: restore first
            if (!Host.isReady()) return false
            handshake(app, Host.configFile, Host.configDir())
            if (handshakeDone(app) && Host.isReady()) Host.reloadFromDisk()
        }
        return try {
            val d = dir()
            File(d, "configs").mkdirs()
            val internalCur = Host.configFile
            if (internalCur.exists()) {
                File(d, "current.properties").also { internalCur.copyTo(it, overwrite = true); it.setLastModified(internalCur.lastModified()) }
            }
            val internalCfgs = Host.configDir().listFiles { f -> f.extension == "properties" }?.toList() ?: emptyList()
            for (f in internalCfgs) f.copyTo(File(d, "configs/${f.name}"), overwrite = true)
            // a config you deleted in the app must not come back from the folder
            val keep = internalCfgs.map { it.name }.toSet()
            File(d, "configs").listFiles { f -> f.extension == "properties" }?.forEach { if (it.name !in keep) it.delete() }
            File(d, "ui.properties").outputStream().use { dumpUi(app).store(it, "Donut Client GUI settings") }
            val readme = File(d, "README.txt")
            if (!readme.exists()) readme.writeText(
                "Donut Client backup folder.\n" +
                "This is a copy of your settings that survives uninstalling the app.\n" +
                "When you install a new version and give it 'All files access', it restores from here automatically.\n" +
                "Do not delete this folder if you want to keep your configs.\n")
            lastBackupAt = System.currentTimeMillis()
            lastMessage = "Backed up to ${d.path}"
            true
        } catch (t: Throwable) {
            lastMessage = "Backup failed: ${t.message}"
            false
        }
    }

    /** Re-reads the backup folder on demand (the "Restore" button): the folder wins. */
    @Synchronized
    fun restoreNow(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (!hasAccess(app)) { lastMessage = "No storage access."; return false }
        prefs(app).edit().putBoolean("handshake", false).apply()
        val ok = handshake(app, Host.configFile, Host.configDir())
        if (ok) Host.reloadFromDisk() else if (lastMessage.isEmpty() || lastMessage.startsWith("Restored")) lastMessage = "No backup found in ${dir().path}"
        return ok
    }

    fun statusLine(ctx: Context): String {
        val app = ctx.applicationContext
        if (!hasAccess(app)) return "Not protected: give storage access once so your settings survive a new version."
        val t = if (lastBackupAt > 0) SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(lastBackupAt)) else null
        return "Protected: copy in ${dir().path}" + (if (t != null) " (last backup $t)" else "")
    }

    // ---------------------------------------------------------------- GUI prefs <-> properties

    /** Everything in the GUI prefs as "type:value" text. Keys starting with "__" are internal and skipped. */
    fun dumpUi(ctx: Context): Properties {
        UiTheme.init(ctx)
        val p = Properties()
        val all = UiTheme.prefs?.all ?: return p
        for ((k, v) in all) {
            if (k.startsWith("__")) continue
            when (v) {
                is Int -> p.setProperty(k, "i:$v")
                is Boolean -> p.setProperty(k, "b:$v")
                is Long -> p.setProperty(k, "l:$v")
                is Float -> p.setProperty(k, "f:$v")
                is String -> p.setProperty(k, "s:$v")
            }
        }
        return p
    }

    fun restoreUi(ctx: Context, p: Properties) {
        UiTheme.init(ctx)
        val ed = UiTheme.prefs?.edit() ?: return
        ed.clear()
        for (k in p.stringPropertyNames()) {
            val raw = p.getProperty(k) ?: continue
            if (raw.length < 2 || raw[1] != ':') continue
            val body = raw.substring(2)
            when (raw[0]) {
                'i' -> body.toIntOrNull()?.let { ed.putInt(k, it) }
                'b' -> ed.putBoolean(k, body == "true")
                'l' -> body.toLongOrNull()?.let { ed.putLong(k, it) }
                'f' -> body.toFloatOrNull()?.let { ed.putFloat(k, it) }
                's' -> ed.putString(k, body)
            }
        }
        ed.apply()
        UiTheme.bump()
    }

    // ---------------------------------------------------------------- one-file export / import (no permission needed)

    fun exportText(ctx: Context): String {
        val mm = Host.manager
        val sections = LinkedHashMap<String, Properties>()
        sections["current"] = mm.toProperties()
        for ((n, p) in mm.namedProperties()) sections["config:$n"] = p
        sections["ui"] = dumpUi(ctx)
        return ConfigBundle.write(sections)
    }

    /** Returns a one-line summary for the user. */
    fun importText(ctx: Context, text: String): String {
        if (!ConfigBundle.isBundle(text)) return "That file is not a Donut Client backup."
        val sections = ConfigBundle.read(text)
        val mm = Host.manager
        var configs = 0
        sections["current"]?.let { mm.applyProperties(it) }
        for ((title, p) in sections) if (title.startsWith("config:")) {
            if (mm.putNamed(title.removePrefix("config:"), p, overwrite = true)) configs++
        }
        sections["ui"]?.let { restoreUi(ctx, it) }
        Host.save()
        return "Imported: module settings${if (sections.containsKey("ui")) ", GUI look" else ""} and $configs saved config(s)."
    }
}
