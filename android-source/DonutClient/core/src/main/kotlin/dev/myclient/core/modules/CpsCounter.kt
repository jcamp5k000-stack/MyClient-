package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.AnimatePacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/** Clicks per second (arm swings) above the hotbar. Local only. */
class CpsCounter : Module("CpsCounter", Category.COMBAT) {

    private val every = setting(Setting.Int("updateMs", 250, 100..1000))
    private val swings = ArrayDeque<Long>()
    private var lastShown = 0L

    override fun onServerBound(packet: BedrockPacket): Boolean {
        val now = System.currentTimeMillis()
        if (packet is AnimatePacket && packet.action == AnimatePacket.Action.SWING_ARM) swings.addLast(now)
        if (packet is PlayerAuthInputPacket && now - lastShown >= every.value) {
            lastShown = now
            while (swings.isNotEmpty() && now - swings.first() > 1000L) swings.removeFirst()
            actionBar(context, "\u00a7bCPS \u00a7f${swings.size}", 10)
        }
        return false
    }

    override fun status(): List<String> = listOf("Counts your arm swings in the last second.")
}
