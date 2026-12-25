package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.MobEffectPacket

/** Blindness and darkness are not shown on your screen (the server still applies them). */
class AntiBlindness : Module("AntiBlindness", Category.RENDER) {
    private var blocked = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is MobEffectPacket || packet.runtimeEntityId != PlayerState.runtimeId) return false
        if (packet.effectId != 15 && packet.effectId != 30) return false      // 15 = blindness, 30 = darkness
        if (packet.event == MobEffectPacket.Event.REMOVE) return false
        blocked++
        return true
    }

    override fun status() = listOf("Blocked $blocked blindness / darkness effects.")
}
