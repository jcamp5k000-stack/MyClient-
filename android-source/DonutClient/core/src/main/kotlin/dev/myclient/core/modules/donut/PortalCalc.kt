package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/** Action bar with your coordinates converted for the other dimension (overworld / 8 = nether, nether * 8 = overworld). */
class PortalCalc : Module("PortalCalc", Category.DONUT) {
    private var last = 0L

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - last < 1000) return false
        last = now
        val x = PlayerState.x.toInt(); val z = PlayerState.z.toInt()
        actionBar(context, "\u00a7dNether \u00a7f${Math.floorDiv(x, 8)} ${Math.floorDiv(z, 8)}  \u00a78|  \u00a7aOverworld \u00a7f${x * 8} ${z * 8}", 30)
        return false
    }

    override fun status(): List<String> {
        val x = PlayerState.x.toInt(); val z = PlayerState.z.toInt()
        return listOf("If you are in the overworld, build the portal at: ${Math.floorDiv(x, 8)} ${Math.floorDiv(z, 8)}",
            "If you are in the nether, the overworld spot is: ${x * 8} ${z * 8}")
    }
}
