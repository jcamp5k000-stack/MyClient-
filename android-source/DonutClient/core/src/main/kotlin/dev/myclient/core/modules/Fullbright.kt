package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.MobEffectPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket

/** Night vision shown only on your screen (the server is not told about it). */
class Fullbright : Module("Fullbright", Category.RENDER) {

    override val alwaysListen get() = true

    @Volatile private var runtimeId = 0L
    @Volatile private var haveId = false

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) {
            runtimeId = packet.runtimeEntityId
            haveId = true
            if (enabled) apply()
        }
        return false
    }

    override fun onEnable() = apply()
    override fun onDisable() = remove()

    private fun apply() = send(MobEffectPacket.Event.ADD)
    private fun remove() = send(MobEffectPacket.Event.REMOVE)

    private fun send(event: MobEffectPacket.Event) {
        if (!haveId) return
        context.sendToClient(MobEffectPacket().apply {
            this.runtimeEntityId = runtimeId
            this.event = event
            effectId = 16 // night vision
            amplifier = 0
            duration = 1_728_000
        })
    }
}
