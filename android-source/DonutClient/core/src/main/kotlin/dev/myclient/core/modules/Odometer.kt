package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import kotlin.math.sqrt

/** Counts how far you have walked since you switched it on. Shows in its card only (no on-screen text, no cost). */
class Odometer : Module("Odometer", Category.PLAYER) {
    private var lx = 0.0; private var lz = 0.0; private var have = false
    @Volatile private var meters = 0.0
    private var since = 0L

    override fun onEnable() { meters = 0.0; have = false; since = System.currentTimeMillis() }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val p = packet.position
        val x = p.x.toDouble(); val z = p.z.toDouble()
        if (have) {
            val d = sqrt((x - lx) * (x - lx) + (z - lz) * (z - lz))
            if (d < 20.0) meters += d    // bigger jumps are teleports
        }
        lx = x; lz = z; have = true
        return false
    }

    override fun status(): List<String> {
        val mins = ((System.currentTimeMillis() - since) / 60000).coerceAtLeast(0)
        return listOf("Walked ${meters.toInt()} blocks in $mins min", "Switch off and on to reset.")
    }
}
