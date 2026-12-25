package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelEventPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelSoundEventPacket

/**
 * Listens for other players digging or building near you. The server sends the break / place sounds of
 * everyone close by, so three or more within a few seconds tells you somebody is tunnelling or building
 * (toward your base, or away from theirs) and which way it is. Local only.
 */
class DigRadar : Module("DigRadar", Category.DONUT) {
    override val alwaysListen get() = true

    private val range = setting(Setting.Int("range", 64, 16..128))
    private val needed = setting(Setting.Int("events", 3, 2..10))
    private val windowSec = setting(Setting.Int("windowSec", 6, 2..30))
    private val cooldownSec = setting(Setting.Int("cooldownSec", 8, 2..60))

    private class Ev(val at: Long, val x: Double, val y: Double, val z: Double)
    private val events = ArrayList<Ev>()
    private var lastAlert = 0L
    private var lastSpot: Ev? = null
    private var lastAt = 0L

    private fun record(x: Double, y: Double, z: Double) {
        if (PlayerState.dist(x, y, z) > range.value || PlayerState.dist(x, y, z) < 6.0) return   // too far, or you
        val now = System.currentTimeMillis()
        synchronized(events) {
            events += Ev(now, x, y, z)
            events.removeAll { now - it.at > windowSec.value * 1000L }
            if (events.size >= needed.value && enabled && now - lastAlert > cooldownSec.value * 1000L) {
                lastAlert = now
                val cx = events.map { it.x }.average(); val cy = events.map { it.y }.average(); val cz = events.map { it.z }.average()
                lastSpot = Ev(now, cx, cy, cz); lastAt = now
                val d = PlayerState.dist(cx, cy, cz).toInt()
                val up = if (cy - PlayerState.y > 4) " \u00a77above" else if (PlayerState.y - cy > 4) " \u00a77below" else ""
                actionBar(context, "\u00a76Digging \u00a7f${arrowTo(PlayerState.x, PlayerState.z, PlayerState.yaw, cx, cz)} ${d}m$up \u00a77(${cx.toInt()} ${cy.toInt()} ${cz.toInt()})", 70)
            }
        }
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (!enabled) return false
        when (packet) {
            is LevelSoundEventPacket -> {
                val n = (packet.sound as? Enum<*>)?.name ?: packet.sound?.toString() ?: ""
                if (n == "BREAK" || n == "PLACE" || n.startsWith("BREAK_BLOCK") || n.startsWith("PLACE_BLOCK")) {
                    val p = packet.position
                    record(p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
                }
            }
            is LevelEventPacket -> {
                val n = (packet.type as? Enum<*>)?.name ?: return false
                if (n.contains("DESTROY_BLOCK")) {
                    val p = packet.position
                    record(p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
                }
            }
            else -> {}
        }
        return false
    }

    override fun status(): List<String> {
        val s = lastSpot ?: return listOf("Quiet. Alerts when ${needed.value}+ dig/place sounds come from within ${range.value}m.")
        val ago = (System.currentTimeMillis() - lastAt) / 1000
        return listOf("Last: ${PlayerState.dist(s.x, s.y, s.z).toInt()}m away, ${mmss(ago)} ago", "at ${s.x.toInt()} ${s.y.toInt()} ${s.z.toInt()}")
    }
}
