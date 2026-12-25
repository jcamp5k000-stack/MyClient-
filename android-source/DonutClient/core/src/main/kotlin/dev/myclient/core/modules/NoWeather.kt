package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.data.LevelEvent
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelEventPacket

/** Blocks rain/thunder events so the weather never shows on your screen (better visibility + FPS). */
class NoWeather : Module("NoWeather", Category.PERF) {

    private val weatherEvents = setOf<Any>(LevelEvent.START_RAINING, LevelEvent.START_THUNDERSTORM)

    override fun onClientBound(packet: BedrockPacket): Boolean =
        packet is LevelEventPacket && packet.type in weatherEvents

    override fun onEnable() {
        context.sendToClient(LevelEventPacket().apply { type = LevelEvent.STOP_RAINING })
        context.sendToClient(LevelEventPacket().apply { type = LevelEvent.STOP_THUNDERSTORM })
    }
}
