package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetTimePacket

/** Locks the time of day on YOUR screen only (0 = sunrise, 6000 = noon, 12000 = sunset, 18000 = midnight). */
class TimeChanger : Module("TimeChanger", Category.RENDER) {

    private val time = setting(Setting.Int("time", 6000, 0..24000))
    private var lastSent = 0L

    override fun onClientBound(packet: BedrockPacket): Boolean = packet is SetTimePacket

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket) {
            val now = System.currentTimeMillis()
            if (now - lastSent > 2000) send()
        }
        return false
    }

    override fun onEnable() = send()

    private fun send() {
        lastSent = System.currentTimeMillis()
        context.sendToClient(SetTimePacket().apply { time = this@TimeChanger.time.value })
    }
}
