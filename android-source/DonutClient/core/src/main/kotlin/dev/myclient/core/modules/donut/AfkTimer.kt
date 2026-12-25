package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import kotlin.math.abs

/** Shows how long you have been standing still, and warns once when it passes your limit. */
class AfkTimer : Module("AfkTimer", Category.DONUT) {
    override val alwaysListen get() = true

    private val warnAfter = setting(Setting.Int("warnAfterSec", 120, 10..900))
    private var lx = 0.0; private var ly = 0.0; private var lz = 0.0; private var lyaw = 0.0
    @Volatile private var since = System.currentTimeMillis()
    private var warned = false
    private var lastBar = 0L

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val moved = abs(PlayerState.x - lx) > 0.05 || abs(PlayerState.y - ly) > 0.05 ||
            abs(PlayerState.z - lz) > 0.05 || abs(PlayerState.yaw - lyaw) > 1.0
        lx = PlayerState.x; ly = PlayerState.y; lz = PlayerState.z; lyaw = PlayerState.yaw
        val now = System.currentTimeMillis()
        if (moved) { since = now; warned = false; return false }
        if (!enabled) return false
        val idle = (now - since) / 1000
        if (idle >= 5 && now - lastBar > 1000) {
            lastBar = now
            actionBar(context, "\u00a77AFK \u00a7f${mmss(idle)}", 30)
        }
        if (idle >= warnAfter.value && !warned) {
            warned = true
            bigTitle(context, "\u00a7cStill AFK ${mmss(idle)}")
        }
        return false
    }

    override fun status(): List<String> = listOf("Standing still for ${mmss((System.currentTimeMillis() - since) / 1000)}")
}
