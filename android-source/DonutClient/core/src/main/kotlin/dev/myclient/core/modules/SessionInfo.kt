package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket

/** Session stats in the menu: time on the server, packets seen, your position. */
class SessionInfo : Module("SessionInfo", Category.PLAYER) {
    override val alwaysListen get() = true
    @Volatile private var start = 0L
    @Volatile private var packets = 0L
    @Volatile private var pos = "?"

    override fun onClientBound(packet: BedrockPacket): Boolean {
        packets++
        if (packet is StartGamePacket) { start = System.currentTimeMillis(); packets = 0 }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket) {
            val p = packet.position
            pos = "${p.x.toInt()} ${p.y.toInt()} ${p.z.toInt()}"
        }
        return false
    }

    override fun status(): List<String> {
        if (start == 0L) return listOf("Not in a world yet.")
        val sec = (System.currentTimeMillis() - start) / 1000
        return listOf("Online %d:%02d:%02d".format(sec / 3600, sec / 60 % 60, sec % 60), "Packets from server: $packets", "Position: $pos")
    }
}
