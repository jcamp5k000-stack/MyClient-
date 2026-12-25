package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import dev.myclient.core.modules.donut.mmss
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.MobEffectPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import java.util.concurrent.ConcurrentHashMap

/**
 * Your active potion effects with the time left, above the hotbar (green = good, red = bad).
 * Reads the effect packets the server already sends you. Nothing is sent.
 */
class PotionHud : Module("PotionHud", Category.PLAYER) {
    override val alwaysListen get() = true      // keeps the timers right even if you switch it on later

    private val everyMs = setting(Setting.Int("everyMs", 1000, 500..3000))     // how often the line is refreshed

    private class Fx(val amp: Int, val endsAt: Long)

    private val fx = ConcurrentHashMap<Int, Fx>()
    @Volatile private var last = 0L

    private val names = mapOf(
        1 to "Speed", 2 to "Slowness", 3 to "Haste", 4 to "Mining fatigue", 5 to "Strength", 6 to "Instant health",
        7 to "Instant damage", 8 to "Jump boost", 9 to "Nausea", 10 to "Regeneration", 11 to "Resistance",
        12 to "Fire resistance", 13 to "Water breathing", 14 to "Invisibility", 15 to "Blindness", 16 to "Night vision",
        17 to "Hunger", 18 to "Weakness", 19 to "Poison", 20 to "Wither", 21 to "Health boost", 22 to "Absorption",
        23 to "Saturation", 24 to "Levitation", 25 to "Fatal poison", 26 to "Conduit power", 27 to "Slow falling",
        28 to "Bad omen", 29 to "Village hero", 30 to "Darkness",
    )
    private val bad = setOf(2, 4, 7, 9, 15, 17, 18, 19, 20, 24, 25, 28, 30)
    private val roman = listOf("I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X")

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) { fx.clear(); return false }
        if (packet !is MobEffectPacket) return false
        val who = (Reflect.get(packet, "RuntimeEntityId") as? Number)?.toLong() ?: return false
        if (who != PlayerState.runtimeId) return false
        val id = (Reflect.get(packet, "EffectId") as? Number)?.toInt() ?: return false
        when ((Reflect.get(packet, "Event") as? Enum<*>)?.name) {
            "REMOVE" -> fx.remove(id)
            else -> {
                val amp = (Reflect.get(packet, "Amplifier") as? Number)?.toInt() ?: 0
                val ticks = (Reflect.get(packet, "Duration") as? Number)?.toInt() ?: 0
                fx[id] = Fx(amp, System.currentTimeMillis() + ticks * 50L)
            }
        }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket || !enabled) return false
        val now = System.currentTimeMillis()
        if (now - last < everyMs.value) return false
        last = now
        fx.entries.removeIf { it.value.endsAt <= now }
        if (fx.isEmpty()) return false
        val text = fx.entries.sortedBy { it.value.endsAt }.joinToString("  ") { (id, e) ->
            val level = roman.getOrNull(e.amp) ?: (e.amp + 1).toString()
            (if (id in bad) "\u00a7c" else "\u00a7a") + (names[id] ?: "Effect $id") + " $level \u00a7f" + mmss(((e.endsAt - now) / 1000).coerceAtLeast(0))
        }
        actionBar(context, text, 30)
        return false
    }

    override fun status(): List<String> {
        val now = System.currentTimeMillis()
        if (fx.isEmpty()) return listOf("No active effects.")
        return fx.entries.map { (id, e) -> "${names[id] ?: "Effect $id"} ${e.amp + 1}  ${mmss(((e.endsAt - now) / 1000).coerceAtLeast(0))}" }
    }
}
