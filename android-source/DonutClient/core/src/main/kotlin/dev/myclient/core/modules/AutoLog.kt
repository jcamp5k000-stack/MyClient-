package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.DisconnectPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateAttributesPacket

/** Leaves the server when your health drops too low or a non-friend player gets too close. 0 turns a trigger off. */
class AutoLog : Module("AutoLog", Category.PLAYER) {
    override val alwaysListen get() = true

    private val health = setting(Setting.Int("health", 5, 0..19))
    private val playerRange = setting(Setting.Int("playerRange", 0, 0..64))
    @Volatile private var myId = -1L
    private var last = 0L

    private fun leave(why: String) {
        context.log("AutoLog: $why")
        setEnabled(false)
        val d = DisconnectPacket()
        Reflect.set(d, "KickMessage", "AutoLog: $why")
        Reflect.set(d, "MessageSkipped", false)
        context.sendToClient(d)
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) myId = packet.runtimeEntityId
        if (enabled && health.value > 0 && packet is UpdateAttributesPacket && packet.runtimeEntityId == myId) {
            val hp = packet.attributes.firstOrNull { it.name == "minecraft:health" }?.value ?: return false
            if (hp > 0f && hp <= health.value) leave("health ${hp.toInt()}")
        }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (!enabled || playerRange.value <= 0 || packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - last < 300) return false
        last = now
        val near = PlayerState.others.values.firstOrNull {
            !Friends.isFriend(it.name) && PlayerState.dist(it.x, it.y, it.z) <= playerRange.value
        }
        if (near != null) leave("${near.name} came within ${playerRange.value} blocks")
        return false
    }

    override fun status(): List<String> = listOf("Leaves when health <= ${health.value} or a player is within ${playerRange.value} blocks (0 = off).")
}
