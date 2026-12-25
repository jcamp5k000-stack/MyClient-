package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.AnimatePacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Counts how many hits in a row you land on players. The combo grows when a player near you takes damage right after
 * you swung, and drops to 0 when you get hurt or stop hitting. Local only: it reads what the server already sent.
 */
class ComboCounter : Module("ComboCounter", Category.COMBAT) {

    private val resetMs = setting(Setting.Int("resetMs", 2000, 500..5000))   // no hit for this long = combo over
    private val showFrom = setting(Setting.Int("showFrom", 2, 1..10))        // only show the number from this combo up
    private val reach = setting(Setting.Float("reach", 6f, 3f..10f))

    @Volatile private var lastSwing = 0L
    @Volatile private var lastHit = 0L
    @Volatile private var lastShown = 0L
    @Volatile private var combo = 0
    @Volatile private var best = 0

    override fun onServerBound(packet: BedrockPacket): Boolean {
        val now = System.currentTimeMillis()
        if (packet is AnimatePacket && packet.action == AnimatePacket.Action.SWING_ARM) lastSwing = now
        if (packet is PlayerAuthInputPacket) {
            if (combo > 0 && now - lastHit > resetMs.value) combo = 0
            if (combo >= showFrom.value && now - lastShown >= 250) {
                lastShown = now
                actionBar(context, "\u00a76Combo \u00a7f$combo", 10)
            }
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        val e = hurtEvent(packet) ?: return false
        val now = System.currentTimeMillis()
        if (e.runtimeEntityId == PlayerState.runtimeId) { combo = 0; return false }       // you got hit: combo broken
        val other = PlayerState.others[e.runtimeEntityId] ?: return false
        if (now - lastSwing > 500) return false                                           // not our swing
        if (PlayerState.dist(other.x, other.y, other.z) > reach.value) return false
        combo++
        lastHit = now
        if (combo > best) best = combo
        return false
    }

    override fun onDisable() { combo = 0 }

    override fun status(): List<String> = listOf("Combo now: $combo   best this session: $best")
}
