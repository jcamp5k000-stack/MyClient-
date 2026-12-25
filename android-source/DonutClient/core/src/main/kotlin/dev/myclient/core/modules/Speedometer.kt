package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import kotlin.math.sqrt

/** Your speed in blocks per second, shown above the hotbar. Local only. */
class Speedometer : Module("Speedometer", Category.PLAYER) {
    private val every = setting(Setting.Int("updateMs", 500, 200..2000))
    private val vertical = setting(Setting.Bool("includeVertical", false))

    private var lx = 0.0; private var ly = 0.0; private var lz = 0.0
    private var lt = 0L
    @Volatile private var speed = 0.0
    @Volatile private var top = 0.0

    override fun onEnable() { lt = 0L; top = 0.0 }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (lt != 0L && now - lt < every.value) return false
        val p = packet.position
        val x = p.x.toDouble(); val y = p.y.toDouble(); val z = p.z.toDouble()
        if (lt != 0L) {
            val dt = (now - lt) / 1000.0
            val dx = x - lx; val dz = z - lz; val dy = if (vertical.value) y - ly else 0.0
            val d = sqrt(dx * dx + dy * dy + dz * dz)
            // a teleport is not speed
            speed = if (d > 40.0) 0.0 else d / dt
            if (speed > top) top = speed
            actionBar(context, "\u00a7bSpeed \u00a7f${"%.1f".format(speed)} \u00a77b/s  (top ${"%.1f".format(top)})", 20)
        }
        lx = x; ly = y; lz = z; lt = now
        return false
    }

    override fun status(): List<String> = listOf("Now ${"%.1f".format(speed)} b/s, top ${"%.1f".format(top)} b/s", "Walking is about 4.3, sprinting 5.6.")
}
