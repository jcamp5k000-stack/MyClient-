package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.AnimatePacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * A countdown that starts when you fight a player (you swing with a player close by, or you get hurt with one close by)
 * and restarts on every new hit. Handy to know when it is safe to log out or eat. Local only.
 */
class CombatTimer : Module("CombatTimer", Category.COMBAT) {

    private val seconds = setting(Setting.Int("seconds", 15, 3..60))
    private val range = setting(Setting.Int("range", 8, 3..20))

    @Volatile private var until = 0L
    @Volatile private var lastShown = 0L
    @Volatile private var fights = 0
    @Volatile private var active = false

    private fun tag() {
        if (!active) { active = true; fights++ }
        until = System.currentTimeMillis() + seconds.value * 1000L
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        val now = System.currentTimeMillis()
        if (packet is AnimatePacket && packet.action == AnimatePacket.Action.SWING_ARM && nearestPlayer(range.value.toDouble()) != null) tag()
        if (packet is PlayerAuthInputPacket && active) {
            if (now >= until) {
                active = false
                context.sendToClient(clientMessage("You are out of combat"))
            } else if (now - lastShown >= 500) {
                lastShown = now
                actionBar(context, "\u00a7cIn combat \u00a7f${(until - now + 999) / 1000}s", 14)
            }
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        val e = hurtEvent(packet) ?: return false
        if (e.runtimeEntityId == PlayerState.runtimeId && nearestPlayer(range.value.toDouble()) != null) tag()
        return false
    }

    override fun onDisable() { active = false }

    override fun status(): List<String> = listOf(
        if (active) "In combat: ${((until - System.currentTimeMillis()) / 1000).coerceAtLeast(0)}s left" else "Not in combat.",
        "Fights this session: $fights",
    )
}
