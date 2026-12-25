package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket

/**
 * Shrinks (or removes) the knockback the server tells your game about. Local only: it just changes what the
 * server sends to you. Servers that check your movement may still pull you back.
 */
class Velocity : Module("Velocity", Category.COMBAT) {

    private val horizontal = setting(Setting.Int("horizontal", 0, 0..100))   // % of sideways knockback you keep
    private val vertical = setting(Setting.Int("vertical", 0, 0..100))       // % of upward knockback you keep
    @Volatile private var count = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is SetEntityMotionPacket || packet.runtimeEntityId != PlayerState.runtimeId) return false
        val h = horizontal.value
        val v = vertical.value
        if (h == 100 && v == 100) return false
        count++
        if (h == 0 && v == 0) return true                  // drop the push completely
        val m = packet.motion
        val scaled = SetEntityMotionPacket()
        Reflect.copyBean(packet, scaled)
        Reflect.set(scaled, "Motion", Reflect.vec3(m, m.x * h / 100f, m.y * v / 100f, m.z * h / 100f))
        context.sendToClient(scaled)                       // changes to the original would not be forwarded
        return true
    }

    override fun status(): List<String> = listOf("Knockback reduced $count times.")
}
