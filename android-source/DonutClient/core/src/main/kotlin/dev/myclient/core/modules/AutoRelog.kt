package dev.myclient.core.modules

import dev.myclient.core.*
import org.cloudburstmc.protocol.bedrock.packet.*

/** Logs you out when you dig down to a set height. It never joins again for you. */
class AutoRelog : Module("AutoRelog", Category.DONUT) {
    private val relogY = setting(Setting.Int("relogY", -2, -60..100))
    private var above = false          // only fires when you cross the height from above, so it can't loop

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) above = false
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (!enabled || packet !is PlayerAuthInputPacket || !PlayerState.hasPosition) return false
        val feet = PlayerState.y - 1.62
        if (feet > relogY.value + 1) above = true
        else if (above && feet <= relogY.value + 0.1) {
            above = false
            context.disconnectClient("Logged out at Y ${relogY.value}. Join again when you're ready.")
        }
        return false
    }

    override fun status() = listOf("Logs out at Y ${relogY.value}. You rejoin yourself.")
}
