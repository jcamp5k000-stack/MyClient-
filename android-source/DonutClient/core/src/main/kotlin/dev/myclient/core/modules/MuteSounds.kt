package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlaySoundPacket

/** Blocks named server sounds whose id contains one of your keywords (comma separated, edit in the app). */
class MuteSounds : Module("MuteSounds", Category.CHAT) {
    private val keywords = setting(Setting.Text("keywords", "ambient"))
    private var count = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is PlaySoundPacket) return false
        val id = (packet.sound ?: return false).lowercase()
        val hit = keywords.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.any { it in id }
        if (hit) count++
        return hit
    }
    override fun status(): List<String> = listOf("Muted $count sounds.")
}
