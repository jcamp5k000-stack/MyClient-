package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/** Action bar line with the closest players: name, distance and an arrow showing where to look. */
class PlayerRadar : Module("PlayerRadar", Category.DONUT) {
    private val names = setting(Setting.Int("players", 2, 1..4))
    private var last = 0L

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - last < 400) return false
        last = now
        val near = PlayerState.others.values
            .sortedBy { PlayerState.flatDist(it.x, it.z) }
            .take(names.value)
        if (near.isEmpty()) return false
        val line = near.joinToString("  \u00a78|  ") {
            val d = PlayerState.flatDist(it.x, it.z).toInt()
            val a = arrowTo(PlayerState.x, PlayerState.z, PlayerState.yaw, it.x, it.z)
            "\u00a7c${it.name} \u00a7f${d}m \u00a7e$a"
        }
        actionBar(context, line, 15)
        return false
    }

    override fun status(): List<String> {
        val all = PlayerState.others.values.sortedBy { PlayerState.flatDist(it.x, it.z) }
        if (all.isEmpty()) return listOf("Nobody loaded near you.")
        return all.map { "${it.name}  ${PlayerState.flatDist(it.x, it.z).toInt()}m  ${arrowTo(PlayerState.x, PlayerState.z, PlayerState.yaw, it.x, it.z)}" }
    }
}
