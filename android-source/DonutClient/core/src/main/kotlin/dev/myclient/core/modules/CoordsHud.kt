package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket

/** Shows your coordinates and facing direction in the action bar (works even when the server hides coordinates). */
class CoordsHud : Module("CoordsHud", Category.PLAYER) {
    private var last = 0L

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - last < 500) return false
        last = now
        val p = packet.position
        val yaw = ((packet.rotation.y.toDouble() % 360) + 360) % 360
        val dir = listOf("S", "W", "N", "E")[(((yaw + 45) / 90).toInt()) % 4]
        context.sendToClient(SetTitlePacket().apply {
            type = SetTitlePacket.Type.ACTIONBAR
            setText("\u00a7fXYZ \u00a7a${p.x.toInt()} ${p.y.toInt()} ${p.z.toInt()} \u00a77| \u00a7e$dir")
            fadeInTime = 0; stayTime = 20; fadeOutTime = 5
            xuid = ""; platformOnlineId = ""
        })
        return false
    }
}
