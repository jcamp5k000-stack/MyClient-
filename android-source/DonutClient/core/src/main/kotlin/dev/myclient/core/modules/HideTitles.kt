package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket

/** Hides big server titles/subtitles/action-bar spam. (Messages this client sends itself still show.) */
class HideTitles : Module("HideTitles", Category.CHAT) {
    private var count = 0
    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is SetTitlePacket) { count++; return true }
        return false
    }
    override fun status(): List<String> = listOf("Hidden $count titles.")
}
