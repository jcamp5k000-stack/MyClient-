package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerListPacket
import java.util.concurrent.ConcurrentHashMap

/** Who is online (from the tab list the server sends), with optional join/leave notices for you only. */
class PlayerList : Module("PlayerList", Category.PLAYER) {
    override val alwaysListen get() = true
    private val notify = setting(Setting.Bool("joinLeaveNotice", false))
    private val online = ConcurrentHashMap<String, String>() // uuid -> name

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerListPacket) return false
        for (e in packet.entries) {
            val id = e.uuid.toString()
            if (packet.action == PlayerListPacket.Action.ADD) {
                val name = e.name ?: continue
                Combat.tab += name
                if (online.put(id, name) == null && enabled && notify.value) context.sendToClient(clientMessage("+ $name"))
            } else {
                val name = online.remove(id)
                if (name != null) Combat.tab -= name
                if (name != null && enabled && notify.value) context.sendToClient(clientMessage("- $name"))
            }
        }
        return false
    }

    override fun status(): List<String> {
        val names = online.values.sorted()
        return listOf("${names.size} online") + names.take(40)
    }
}
