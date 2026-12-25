package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket

/**
 * Big on-screen alert when a chat line looks like a teleport request, so you notice it even while busy.
 * Edit the trigger phrases in Minecraft chat:  .set TpaAlert keywords phrase one, phrase two
 */
class TpaAlert : Module("TpaAlert", Category.DONUT) {
    private val keywords = setting(Setting.Text("keywords", "teleport request,wants to teleport,requested to teleport,/tpaccept"))
    private var last = 0L
    private var count = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is TextPacket) return false
        val msg = stripColors(packet.message ?: return false)
        val low = msg.lowercase()
        val words = keywords.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (words.none { it in low }) return false
        val now = System.currentTimeMillis()
        if (now - last < 3000) return false
        last = now
        count++
        bigTitle(context, "\u00a7eTeleport request!")
        actionBar(context, "\u00a77" + msg.take(60), 60)
        return false
    }

    override fun status(): List<String> = listOf("Alerts this session: $count", "Phrases: ${keywords.value}", "Edit: .set TpaAlert keywords a, b, c")
}
