package dev.myclient.core

import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket

enum class Category { RENDER, STORAGE, COMBAT, DONUT, PLAYER, CHAT, PERF }

/**
 * Base class for every feature. Override the packet hooks you need.
 * Hooks return true to CANCEL the packet (it will not be forwarded).
 */
abstract class Module(val name: String, val category: Category = Category.PLAYER) {

    var enabled: Boolean = false
        private set

    val settings: MutableList<Setting<*>> = mutableListOf()

    /** False = this module always starts switched off when the app launches (e.g. Freecam). */
    open val persistEnabled: Boolean get() = true

    /** True = receives packets even while switched off (to collect data). Gate actions on [enabled]. */
    open val alwaysListen: Boolean get() = false

    /**
     * True = this module changes your movement packets (see [editInput]). The manager builds ONE edited copy per tick and
     * lets every such module edit it in registration order, so two modules never send two competing copies.
     */
    open val editsInput: Boolean get() = false

    /** Change [packet] (an edited COPY of your movement packet) in place. Only called while enabled and [editsInput] is true. */
    open fun editInput(packet: org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket) {}

    /** Lines shown under the module in the overlay menu. */
    open fun status(): List<String> = emptyList()

    /** Set by [ModuleManager] when registered. Use it to send packets or log. */
    lateinit var context: ClientContext
        internal set

    protected fun <S : Setting<*>> setting(s: S): S = s.also { settings += it }

    fun setEnabled(value: Boolean) {
        if (value == enabled) return
        if (value && canEnable?.invoke(this) == false) return      // e.g. Official mode: cheat modules cannot be switched on
        enabled = value
        if (value) onEnable() else onDisable()
        try { toggleHook?.invoke(this, value) } catch (_: Throwable) {}
    }

    /** Flips the switch without the on-screen toast or onEnable/onDisable (used by modules that embed another module as an engine). */
    internal fun setEnabledQuiet(value: Boolean) { if (value && canEnable?.invoke(this) == false) return; enabled = value }

    /** Puts every setting back to its default (the on/off switch is not touched). */
    fun resetSettings() { settings.forEach { it.reset() } }

    fun toggle() = setEnabled(!enabled)

    open fun onEnable() {}
    open fun onDisable() {}

    /** Packet travelling server -> game client. Return true to cancel. */
    open fun onClientBound(packet: BedrockPacket): Boolean = false

    /** Packet travelling game client -> server. Return true to cancel. */
    open fun onServerBound(packet: BedrockPacket): Boolean = false

    companion object {
        /** Called after any module is switched on or off (the app uses it for the on-screen toggle notifications). */
        @Volatile var toggleHook: ((Module, Boolean) -> Unit)? = null
        /** Return false to refuse switching a module on (set by the app for Official mode). */
        @Volatile var canEnable: ((Module) -> Boolean)? = null
    }
}
