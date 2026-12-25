package dev.myclient.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.myclient.core.ClientContext
import dev.myclient.core.Module
import dev.myclient.core.Official
import dev.myclient.core.ModuleManager
import dev.myclient.core.modules.registerDefaults
import dev.myclient.core.net.RakRelay
import net.raphimc.minecraftauth.step.bedrock.session.StepFullBedrockSession.FullBedrockSession
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import java.io.File

/**
 * Process-wide state. The modules and the relay live here (not inside MainActivity) so the floating menu
 * keeps working while Minecraft is in front, even if Android destroys or recreates the launcher screen.
 */
object Host {
    private val main = Handler(Looper.getMainLooper())

    val logLines = mutableStateListOf<String>()
    var account by mutableStateOf<FullBedrockSession?>(null)

    @Volatile private var managerRef: ModuleManager? = null
    @Volatile private var relayRef: RakRelay? = null
    @Volatile private var ready = false

    /** Opened without a key: Official mode only (FPS options), locked until a valid key is entered. */
    @Volatile var keyless = false
    var official by mutableStateOf(false)
    var officialPreset by mutableStateOf(2)

    val manager: ModuleManager get() = managerRef ?: error("Host.init() not called")
    val relay: RakRelay get() = relayRef ?: error("Host.init() not called")

    @Volatile private var appCtx: Context? = null

    lateinit var configFile: File
        private set
    lateinit var accountFile: File
        private set

    @Synchronized
    fun init(ctx: Context) {
        if (ready) return
        val app = ctx.applicationContext
        appCtx = app
        configFile = File(app.filesDir, "config.properties")
        accountFile = File(app.filesDir, "bedrockSession.enc")
        // Migrate the previous plaintext session once, then erase the old copy.
        val legacySession = File(app.filesDir, "bedrockSession.json")
        if (!accountFile.exists() && legacySession.exists()) {
            runCatching {
                DeviceVault.write(accountFile, legacySession.readText())
                legacySession.delete()
            }
        }

        // If the app ever crashes, keep the reason in files/last_crash.txt and say so in the log on the next start
        val crashFile = File(app.filesDir, "last_crash.txt")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching { crashFile.writeText("${java.util.Date()}  thread ${t.name}\n${e.stackTraceToString().take(8000)}") }
            previous?.uncaughtException(t, e)
        }
        runCatching {
            if (crashFile.exists()) {
                val first = crashFile.readLines().take(2).joinToString(" | ")
                crashFile.delete()
                main.postDelayed({ addLog("The app closed unexpectedly last time: $first") }, 800L)
            }
        }

        val context = object : ClientContext {
            override fun sendToClient(packet: BedrockPacket) { relayRef?.sendToClient(packet) }
            override fun sendToServer(packet: BedrockPacket) { relayRef?.sendToServer(packet) }
            override fun log(message: String) = addLog(message)
        }
        Module.canEnable = { m -> !Official.active || Official.allowed(m) }
        val mm = ModuleManager(context).apply { registerDefaults() }
        managerRef = mm
        mm.configDir = File(app.filesDir, "configs").also { it.mkdirs() }
        dev.myclient.core.StorageIndex.storeDir = File(app.filesDir, "storage").also { it.mkdirs() }
        // First start of a fresh install with storage access: bring back the settings kept in /sdcard/jcamptyz
        runCatching { ConfigStore.handshake(app, configFile, mm.configDir!!) }
        mm.load(configFile)
        // v68: old configs may have tracers enabled from the earlier radial-line bug.
        // Turn only those noisy line options off once; boxes and all other module settings stay intact.
        val migrationPrefs = app.getSharedPreferences("client_migrations", Context.MODE_PRIVATE)
        if (migrationPrefs.getInt("espTracerFix", 0) < 1) {
            for (moduleName in listOf("ESP", "StorageESP")) {
                mm.get(moduleName)?.settings?.firstOrNull { it.name.equals("tracers", ignoreCase = true) }?.load("false")
            }
            mm.get("ESP")?.settings?.firstOrNull { it.name.equals("blockTracers", ignoreCase = true) }?.load("false")
            mm.save(configFile)
            migrationPrefs.edit().putInt("espTracerFix", 1).apply()
        }
        // on-screen "ESP enabled" notifications (set after load, so start-up does not spam them)
        Module.toggleHook = { m, on -> Hud.toggled(m.name, on) }
        relayRef = RakRelay(mm, { addLog(it) }, { accountOrCached() }, { session -> SessionStore.save(app, accountFile, session) }, { License.minecraftDeviceId(app) })
        ready = true
        // load the saved sign-in right away (not only when the main screen opens), and say so when it cannot be read
        Thread {
            if (accountOrCached() == null && accountFile.exists()) {
                addLog("The saved sign-in could not be read (${dev.myclient.core.auth.Accounts.lastLoadError ?: "unknown"}). Sign in again.")
            }
        }.start()
    }

    /** The signed-in account; if the screen has not loaded it yet (or the relay starts without the screen), it is read from the saved file now. */
    @Synchronized
    fun accountOrCached(): FullBedrockSession? {
        account?.let { return it }
        val a = runCatching { SessionStore.load(appCtx ?: return null, accountFile) }.getOrNull() ?: return null
        main.post { if (account == null) account = a }
        return a
    }

    fun addLog(message: String) {
        main.post {
            logLines.add(0, message)
            while (logLines.size > 200) logLines.removeAt(logLines.size - 1)
        }
    }

    fun isReady() = ready

    fun configDir(): File = manager.configDir ?: File(appCtx!!.filesDir, "configs")

    /** Saves the current switches/settings and queues the copy in the backup folder. */
    fun save() {
        if (!ready || Official.active) return      // Official mode never overwrites your normal switches
        runCatching { manager.save(configFile) }
        appCtx?.let { runCatching { ConfigStore.schedule(it) } }
    }

    /** Switches Official mode on/off. Off brings your normal switches back from the saved config. */
    @JvmName("applyOfficial")
    fun setOfficial(on: Boolean) {
        if (!ready) return
        if (!on && keyless) return
        if (on == official) return
        official = on
        Official.active = on
        if (on) {
            manager.modules.filter { it.enabled && !Official.allowed(it) }.forEach { it.setEnabled(false) }
            Official.applyPreset(manager, officialPreset)
        } else {
            reloadFromDisk()
        }
    }

    fun pickPreset(level: Int) {
        officialPreset = level
        if (ready && Official.active) Official.applyPreset(manager, level)
    }

    /** Re-reads config.properties (after a restore from the backup folder). */
    fun reloadFromDisk() {
        if (!ready) return
        runCatching { manager.load(configFile) }
        UiTheme.bump()
    }
}
