package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket

/**
 * Hides chat spam (server ads, join/leave lines, your own custom words) from YOUR screen only.
 * Nothing is sent to the server, so it is invisible to anti-cheat.
 */
class ChatFilter : Module("ChatFilter", Category.CHAT) {

    private val hideJoinLeave = setting(Setting.Bool("hideJoinLeave", true))
    private val hideAds = setting(Setting.Bool("hideAds", true))
    private val custom = setting(Setting.Text("customWords", ""))

    private val joinLeave = listOf("joined the game", "left the game", "joined the server", "left the server")
    private val ads = listOf("discord.gg", "/store", "buy at", "store.", "vote for", "/vote", "use code", "sale ends")

    private var blocked = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is TextPacket) return false
        val msg = (packet.message ?: return false).lowercase()
        val hit = (hideJoinLeave.value && joinLeave.any { it in msg }) ||
            (hideAds.value && ads.any { it in msg }) ||
            custom.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.any { it in msg }
        if (hit) blocked++
        return hit
    }

    override fun status(): List<String> = listOf("Hidden $blocked messages this session.")
}
