package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket

/** Shows the closest non-friend player (name + distance) above your hotbar. Local only. */
class TargetHud : Module("TargetHud", Category.RENDER) {
    private val range = setting(Setting.Int("range", 40, 5..128))
    private var last = 0L

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - last < 250) return false
        last = now
        val t = PlayerState.others.values
            .filter { !Friends.isFriend(it.name) }
            .minByOrNull { PlayerState.dist(it.x, it.y, it.z) } ?: return false
        val d = PlayerState.dist(t.x, t.y, t.z)
        if (d > range.value) return false
        context.sendToClient(SetTitlePacket().apply {
            type = SetTitlePacket.Type.ACTIONBAR
            setText("\u00a7c${t.name} \u00a77- \u00a7f${d.toInt()}m")
            fadeInTime = 0; stayTime = 12; fadeOutTime = 6
            xuid = ""; platformOnlineId = ""
        })
        return false
    }
}
