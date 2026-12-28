package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import java.util.Calendar

/** Puts [HH:mm] in front of every player chat line (your screen only). */
class ChatTimestamps : Module("ChatTimestamps", Category.CHAT) {
    private val seconds = setting(Setting.Bool("seconds", false))
    private val h24 = setting(Setting.Bool("24hour", true))

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is TextPacket || packet.type != TextPacket.Type.CHAT) return false
        val msg = packet.message ?: return false
        val c = Calendar.getInstance()
        val hour = if (h24.value) c.get(Calendar.HOUR_OF_DAY) else (c.get(Calendar.HOUR).let { if (it == 0) 12 else it })
        val stamp = "%02d:%02d".format(hour, c.get(Calendar.MINUTE)) +
            (if (seconds.value) ":%02d".format(c.get(Calendar.SECOND)) else "") +
            (if (h24.value) "" else if (c.get(Calendar.AM_PM) == Calendar.AM) "a" else "p")
        context.sendToClient(TextPacket().apply {
            type = TextPacket.Type.CHAT
            sourceName = packet.sourceName
            setMessage("\u00a78[$stamp]\u00a7r $msg")
            xuid = packet.xuid ?: ""
        })
        return true   // the original line is replaced by the stamped one
    }
}
