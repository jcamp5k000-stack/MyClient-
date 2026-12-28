package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateAttributesPacket

/** Warns on low health and prints your coordinates in chat when you die, so you can find your stuff. */
class HealthWarning : Module("HealthWarning", Category.PLAYER) {

    override val alwaysListen get() = true

    private val threshold = setting(Setting.Int("lowHealth", 6, 1..19))
    @Volatile private var myId = -1L
    @Volatile private var px = 0; @Volatile private var py = 0; @Volatile private var pz = 0
    private var lastWarn = 0L
    private var dead = false

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket) {
            val p = packet.position
            px = p.x.toInt(); py = p.y.toInt(); pz = p.z.toInt()
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) { myId = packet.runtimeEntityId; dead = false }
        if (packet is UpdateAttributesPacket && packet.runtimeEntityId == myId && enabled) {
            val hp = packet.attributes.firstOrNull { it.name == "minecraft:health" }?.value ?: return false
            if (hp <= 0f) {
                if (!dead) { dead = true; context.sendToClient(clientMessage("You died at $px $py $pz")) }
            } else {
                dead = false
                val now = System.currentTimeMillis()
                if (hp <= threshold.value && now - lastWarn > 2000) {
                    lastWarn = now
                    context.sendToClient(SetTitlePacket().apply {
                        type = SetTitlePacket.Type.ACTIONBAR
                        setText("\u00a7cLow health: ${hp.toInt()}")
                        fadeInTime = 0; stayTime = 40; fadeOutTime = 10
                        xuid = ""; platformOnlineId = ""
                    })
                }
            }
        }
        return false
    }
}
