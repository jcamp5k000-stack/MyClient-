package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateAttributesPacket

/** Marks the spot where you died on screen, until you walk back to it. */
class DeathMarker : Module("DeathMarker", Category.DONUT), EspSource {
    override val alwaysListen get() = true

    @Volatile private var dx = 0.0
    @Volatile private var dy = 0.0
    @Volatile private var dz = 0.0
    @Volatile private var has = false
    private var dead = false

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is UpdateAttributesPacket && packet.runtimeEntityId == PlayerState.runtimeId) {
            val hp = packet.attributes.firstOrNull { it.name == "minecraft:health" }?.value ?: return false
            if (hp <= 0f) {
                if (!dead) {
                    dead = true
                    dx = PlayerState.x; dy = PlayerState.y; dz = PlayerState.z; has = true
                    if (enabled) context.sendToClient(dev.myclient.core.modules.clientMessage("Death point saved: ${dx.toInt()} ${dy.toInt()} ${dz.toInt()}"))
                }
            } else dead = false
        }
        return false
    }

    override fun espTargets(): List<EspTarget> {
        if (!enabled || !has) return emptyList()
        val d = PlayerState.dist(dx, dy, dz)
        if (d < 3.0) { has = false; return emptyList() }
        return listOf(EspTarget("Death ${d.toInt()}m", EspKind.WAYPOINT, dx - 0.5, dy - 1.0, dz - 0.5, dx + 0.5, dy + 1.0, dz + 0.5))
    }

    override fun status(): List<String> =
        if (has) listOf("Died at ${dx.toInt()} ${dy.toInt()} ${dz.toInt()}  (${PlayerState.dist(dx, dy, dz).toInt()}m)") else listOf("No death point.")
}
