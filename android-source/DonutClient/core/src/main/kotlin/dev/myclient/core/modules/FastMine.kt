package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import dev.myclient.core.PlayerState
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.MobEffectPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Faster block breaking that the server cannot tell apart from normal play.
 *
 * How: your game is told (only your game, the server is never told) that you have Haste, so it breaks blocks faster and
 * sends its normal "block broken" packet earlier. A Java server (DonutSMP, through Geyser) accepts a break once 70% of the
 * break time has passed, so up to 1.4x is inside what the server already allows: nothing illegal is sent, no extra packets.
 * Higher levels break blocks before the server allows it - they can snap back (the block reappears) and may be flagged.
 */
class FastMine : Module("FastMine", Category.PLAYER) {

    override val alwaysListen get() = true

    // Haste amplifier 1 = +40%, 3 = +80%, 5 = +120%
    private val level = setting(Setting.Int("level", 1, 1..3, listOf("Safe 1.4x", "Faster 1.8x", "Max 2.2x")))

    private var sentLevel = 0
    private var lastSend = 0L

    private fun amplifier() = when (level.value) { 3 -> 5; 2 -> 3; else -> 1 }

    private fun send(event: MobEffectPacket.Event, amp: Int) {
        if (PlayerState.runtimeId < 0) return
        context.sendToClient(MobEffectPacket().apply {
            runtimeEntityId = PlayerState.runtimeId
            this.event = event
            effectId = 3          // haste
            amplifier = amp
            duration = 1_728_000
        })
    }

    private fun apply() {
        send(MobEffectPacket.Event.ADD, amplifier())
        sentLevel = level.value
        lastSend = System.currentTimeMillis()
    }

    override fun onEnable() = apply()

    override fun onDisable() {
        send(MobEffectPacket.Event.REMOVE, 0)
        sentLevel = 0
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (enabled && packet is PlayerAuthInputPacket) {
            val now = System.currentTimeMillis()
            // re-send when the level changed, and every few seconds in case the server cleared your effects (death, dimension change)
            if (sentLevel != level.value || now - lastSend > 4000L) apply()
        }
        return false
    }

    override fun status(): List<String> = listOf(
        if (level.value == 1) "Safe: breaks about 40% faster and stays inside what the server allows."
        else "Above Safe the server may undo the break (block comes back) or flag you.",
    )
}
