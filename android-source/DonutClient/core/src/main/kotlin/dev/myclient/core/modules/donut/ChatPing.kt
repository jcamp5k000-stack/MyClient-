package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket

/**
 * Pings you (action bar) when chat contains one of your words: your name, "sold", an item you are waiting for...
 * Edit the words in Minecraft chat:  .set ChatPing words myname, diamond, spawner
 */
class ChatPing : Module("ChatPing", Category.DONUT) {
    private val words = setting(Setting.Text("words", ""))
    private var last = 0L
    private var hits = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is TextPacket) return false
        val list = words.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (list.isEmpty()) return false
        val msg = stripColors(packet.message ?: return false)
        val hit = list.firstOrNull { it in msg.lowercase() } ?: return false
        val now = System.currentTimeMillis()
        if (now - last < 1500) return false
        last = now
        hits++
        actionBar(context, "\u00a7b\u2605 \u00a7f$hit\u00a77: ${msg.take(50)}", 60)
        return false
    }

    override fun status(): List<String> =
        if (words.value.isBlank()) listOf("No words yet. In chat type:", ".set ChatPing words myname, sold")
        else listOf("Pings this session: $hits", "Words: ${words.value}")
}
