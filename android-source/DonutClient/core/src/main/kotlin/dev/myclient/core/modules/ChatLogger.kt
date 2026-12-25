package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket

/** Example module: logs chat messages the server sends you. Copy this file to make your own. */
class ChatLogger : Module("ChatLogger", Category.CHAT) {

    private val includeSender = setting(Setting.Bool("includeSender", true))

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is TextPacket) {
            val who = if (includeSender.value && !packet.sourceName.isNullOrEmpty()) "${packet.sourceName}: " else ""
            context.log("[chat] $who${packet.message}")
        }
        return false // false = let the packet through
    }
}
