package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.data.entity.EntityEventType
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.EntityEventPacket

/** Tells you when a player near you pops a totem. Information only: it reads what the server already sent. */
class PopAlert : Module("PopAlert", Category.COMBAT) {

    private val range = setting(Setting.Int("range", 40, 5..120))
    private var pops = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is EntityEventPacket || packet.type != EntityEventType.CONSUME_TOTEM) return false
        val other = PlayerState.others[packet.runtimeEntityId]
        if (other != null) {
            val d = PlayerState.dist(other.x, other.y, other.z).toInt()
            if (d <= range.value) {
                pops++
                context.sendToClient(clientMessage("${other.name} popped a totem (${d}m away)"))
            }
        } else if (packet.runtimeEntityId == PlayerState.runtimeId) {
            pops++
            context.sendToClient(clientMessage("You popped a totem"))
        }
        return false
    }

    override fun status(): List<String> = listOf("Pops seen this session: $pops")
}
