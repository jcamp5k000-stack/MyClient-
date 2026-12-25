package dev.myclient.core

import dev.myclient.core.modules.BlockNames
import dev.myclient.core.modules.Combat
import dev.myclient.core.modules.Reflect
import dev.myclient.core.modules.clientMessage
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import java.io.File
import java.util.Properties

class ModuleManager(private val context: ClientContext) {

    private val _modules = mutableListOf<Module>()
    val modules: List<Module> get() = _modules

    fun register(module: Module) {
        module.context = context
        _modules += module
    }

    /** Folder holding named configs (set by the app). */
    var configDir: File? = null

    fun configNames(): List<String> =
        configDir?.listFiles { f -> f.extension == "properties" }?.map { it.nameWithoutExtension }?.sorted() ?: emptyList()

    private fun cfgFile(name: String): File? {
        val safe = name.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(32)
        if (safe.isEmpty()) return null
        return configDir?.let { File(it, "$safe.properties") }
    }

    fun saveNamed(name: String): Boolean { val f = cfgFile(name) ?: return false; save(f); return true }
    fun loadNamed(name: String): Boolean { val f = cfgFile(name) ?: return false; if (!f.exists()) return false; load(f); return true }
    fun deleteNamed(name: String): Boolean { val f = cfgFile(name) ?: return false; return f.delete() }

    fun get(name: String): Module? = _modules.firstOrNull { it.name.equals(name, ignoreCase = true) }

    /** Runs every enabled module. Returns true if any module cancelled the packet. */
    fun dispatchClientBound(packet: BedrockPacket): Boolean {
        runCatching { PlayerState.onClientBound(packet) }
        runCatching { Inv.onClientBound(packet) }
        runCatching { BlockNames.onClientBound(packet) }
        return dispatch { it.onClientBound(packet) }
    }

    fun dispatchServerBound(packet: BedrockPacket): Boolean {
        runCatching { PlayerState.onServerBound(packet) }
        runCatching { Inv.onServerBound(packet) }
        runCatching { Combat.onServerBound(packet) }
        runCatching { BlockNames.onServerBound(packet) }
        if (packet is TextPacket && handleCommand(packet)) return true   // chat commands never reach the server
        if (packet is PlayerAuthInputPacket) return dispatchInput(packet)
        return dispatch { it.onServerBound(packet) }
    }

    /**
     * Movement packets. The relay forwards the ORIGINAL bytes, so a module that wants to change one has to send an edited
     * copy and drop the original. Doing that per module sent several competing copies per tick, so now every module that
     * [Module.editsInput] edits the SAME single copy (in registration order); the rest of the modules then see that copy.
     */
    private fun dispatchInput(packet: PlayerAuthInputPacket): Boolean {
        var editors = false
        for (m in _modules) if (m.enabled && m.editsInput) { editors = true; break }
        if (!editors) return dispatch { it.onServerBound(packet) }

        val copy = PlayerAuthInputPacket()
        Reflect.copyBean(packet, copy)
        Reflect.copyCollections(packet, copy)
        for (m in _modules) {
            if (!m.enabled || !m.editsInput) continue
            try { m.editInput(copy) } catch (t: Throwable) {
                context.log("Module ${m.name} crashed: ${t.message}")
                m.setEnabled(false)
            }
        }
        val cancelled = dispatch { it.onServerBound(copy) }
        if (!cancelled) context.sendToServer(copy)
        return true
    }

    // ---------------------------------------------------------------- chat commands (typed in Minecraft chat)

    private fun say(text: String) = context.sendToClient(clientMessage(text))

    /**
     * .mods                          list modules
     * .toggle <module>               switch a module on/off
     * .set <module> <setting> <val>  change a setting (this is how you edit text settings, e.g. keywords)
     * .set <module>                  show a module's settings
     * .config save|load|delete <name>   named configs (all module switches + settings);  .config list
     */
    private fun handleCommand(packet: TextPacket): Boolean {
        val msg = packet.message?.trim() ?: return false
        if (!(msg.startsWith(".set") || msg.startsWith(".toggle") || msg.startsWith(".mods") || msg.startsWith(".config") || msg.startsWith(".panic"))) return false
        val parts = msg.split(' ').filter { it.isNotEmpty() }
        try {
            when (parts[0].lowercase()) {
                ".panic" -> say("Panic: switched ${panic()} module(s) off")
                ".mods" -> say(_modules.joinToString(", ") { (if (it.enabled) "\u00a7a" else "\u00a77") + it.name + "\u00a7r" })
                ".toggle" -> {
                    val m = parts.getOrNull(1)?.let { get(it) } ?: return say("Usage: .toggle <module>").let { true }
                    m.toggle()
                    say("${m.name} is now ${if (m.enabled) "ON" else "OFF"}")
                }
                ".set" -> {
                    val m = parts.getOrNull(1)?.let { get(it) } ?: return say("Usage: .set <module> <setting> <value>").let { true }
                    val sName = parts.getOrNull(2)
                    if (sName == null) {
                        if (m.settings.isEmpty()) say("${m.name} has no settings.")
                        m.settings.forEach { say("${m.name}.${it.name} = ${it.value}") }
                        return true
                    }
                    val s = m.settings.firstOrNull { it.name.equals(sName, ignoreCase = true) }
                        ?: return say("No setting '$sName' on ${m.name}. Try .set ${m.name}").let { true }
                    val value = parts.drop(3).joinToString(" ")
                    s.load(value)
                    say("${m.name}.${s.name} = ${s.value}")
                }
                ".config" -> {
                    val name = parts.getOrNull(2) ?: ""
                    when (parts.getOrNull(1)?.lowercase()) {
                        "list" -> say(configNames().ifEmpty { listOf("(none saved)") }.joinToString(", "))
                        "save" -> say(if (saveNamed(name)) "Saved config '$name'" else "Usage: .config save <name>")
                        "load" -> say(if (loadNamed(name)) "Loaded config '$name'" else "No config '$name'. Try .config list")
                        "delete" -> say(if (deleteNamed(name)) "Deleted '$name'" else "No config '$name'")
                        else -> say("Usage: .config save|load|delete <name>  or  .config list")
                    }
                }
                else -> return false
            }
        } catch (t: Throwable) {
            say("Command failed: ${t.message}")
        }
        return true
    }

    // ---------------------------------------------------------------- speed meter / profiler

    /** Average and worst time (microseconds) all modules together needed for one packet. */
    @Volatile var avgUs = 0.0
        private set
    @Volatile var worstUs = 0L
        private set
    private var worstAt = 0L

    /** When true, the time every module uses is recorded (NetPulse turns this on while it is enabled). */
    @Volatile var profiling = false
    private val spentNs = LongArray(128)

    /** The busiest modules since profiling started: "name 1.2 ms/s". */
    fun busiest(top: Int = 3): List<String> {
        val secs = ((System.currentTimeMillis() - profileSince).coerceAtLeast(1000L)) / 1000.0
        return _modules.indices.filter { it < spentNs.size && spentNs[it] > 0 }
            .sortedByDescending { spentNs[it] }.take(top)
            .map { "${_modules[it].name} ${"%.1f".format(spentNs[it] / 1e6 / secs)} ms/s" }
    }
    private var profileSince = System.currentTimeMillis()

    fun resetProfile() { java.util.Arrays.fill(spentNs, 0L); profileSince = System.currentTimeMillis() }

    private inline fun dispatch(call: (Module) -> Boolean): Boolean {
        var cancelled = false
        val list = _modules
        val prof = profiling
        val t0 = System.nanoTime()
        for (i in list.indices) {
            val m = list[i]
            if (!m.enabled && !m.alwaysListen) continue
            val a = if (prof) System.nanoTime() else 0L
            try {
                if (call(m)) cancelled = true
            } catch (t: Throwable) {
                // One broken module must never kill the connection.
                context.log("Module ${m.name} crashed: ${t.message}")
                m.setEnabled(false)
            }
            if (prof && i < spentNs.size) spentNs[i] += System.nanoTime() - a
        }
        val us = (System.nanoTime() - t0) / 1000L
        avgUs = avgUs * 0.98 + us * 0.02
        val now = System.currentTimeMillis()
        if (us > worstUs || now - worstAt > 10_000L) { worstUs = us; worstAt = now }
        return cancelled
    }

    // ---------------------------------------------------------------- saving / loading

    /** Every module switch + setting as properties. */
    fun toProperties(): Properties {
        val p = Properties()
        for (m in _modules) {
            if (m.persistEnabled) p.setProperty("${m.name}.enabled", m.enabled.toString())
            for (s in m.settings) p.setProperty("${m.name}.${s.name}", s.value.toString())
        }
        return p
    }

    fun applyProperties(p: Properties) {
        for (m in _modules) {
            if (m.persistEnabled) p.getProperty("${m.name}.enabled")?.toBooleanStrictOrNull()?.let { m.setEnabled(it) }
            for (s in m.settings) p.getProperty("${m.name}.${s.name}")?.let { s.load(it) }
        }
    }

    fun save(file: File) {
        file.parentFile?.mkdirs()
        // write to a temp file first so a crash in the middle can never leave a half-written config behind
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.outputStream().use { toProperties().store(it, "MyClient config") }
        if (!tmp.renameTo(file)) { file.outputStream().use { toProperties().store(it, "MyClient config") }; tmp.delete() }
    }

    fun load(file: File) {
        if (!file.exists()) return
        val p = Properties().apply { file.inputStream().use { load(it) } }
        applyProperties(p)
    }

    /** Named configs as properties (for backups). */
    fun namedProperties(): Map<String, Properties> {
        val dir = configDir ?: return emptyMap()
        val out = LinkedHashMap<String, Properties>()
        for (n in configNames()) {
            val f = File(dir, "$n.properties")
            runCatching { out[n] = Properties().apply { f.inputStream().use { load(it) } } }
        }
        return out
    }

    /** Writes a named config straight from properties (used when restoring a backup). Existing ones are kept unless [overwrite]. */
    fun putNamed(name: String, p: Properties, overwrite: Boolean): Boolean {
        val f = cfgFile(name) ?: return false
        if (f.exists() && !overwrite) return false
        f.parentFile?.mkdirs()
        f.outputStream().use { p.store(it, "MyClient config") }
        return true
    }

    /** Switches every module off in one go (panic button). Returns how many were on. */
    fun panic(): Int {
        var n = 0
        for (m in _modules) if (m.enabled) { m.setEnabled(false); n++ }
        return n
    }

    /** Puts every module's settings back to their defaults (switches are not touched). */
    fun resetAllSettings() { _modules.forEach { it.resetSettings() } }
}
