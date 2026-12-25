package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.AddPlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityDeltaPacket
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/** Lists players the server has loaded for you, with coordinates and distance (works through walls). */
class PlayerTracker : Module("PlayerTracker", Category.RENDER), EspSource {

    override val alwaysListen get() = true

    private val chatAlerts = setting(Setting.Bool("chatAlerts", true))

    private class Info(val name: String, val uniqueId: Long, var x: Double, var y: Double, var z: Double) {
        // smoothed position used for drawing
        var rx = x; var ry = y; var rz = z
    }

    private val players = ConcurrentHashMap<Long, Info>() // by runtime entity id
    @Volatile private var px = 0.0
    @Volatile private var py = 0.0
    @Volatile private var pz = 0.0

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket) {
            val p = packet.position
            px = p.x.toDouble(); py = p.y.toDouble(); pz = p.z.toDouble()
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is AddPlayerPacket -> {
                val p = packet.position
                players[packet.runtimeEntityId] = Info(
                    packet.username, packet.uniqueEntityId, p.x.toDouble(), p.y.toDouble(), p.z.toDouble()
                )
                if (enabled && chatAlerts.value) {
                    context.sendToClient(
                        clientMessage("${packet.username} nearby at ${p.x.toInt()} ${p.y.toInt()} ${p.z.toInt()}")
                    )
                }
            }
            is MovePlayerPacket -> players[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble(); it.z = p.z.toDouble()
            }
            is MoveEntityAbsolutePacket -> players[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble() + 1.62; it.z = p.z.toDouble()
            }
            is MoveEntityDeltaPacket -> players[packet.runtimeEntityId]?.let {
                val f = packet.flags
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_X)) it.x = packet.x.toDouble()
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_Y)) it.y = packet.y.toDouble() + 1.62
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_Z)) it.z = packet.z.toDouble()
            }
            is RemoveEntityPacket -> players.entries.removeIf { it.value.uniqueId == packet.uniqueEntityId }
            else -> {}
        }
        return false
    }

    override fun espTargets(): List<EspTarget> =
        players.values.map {
            // glide the drawn box toward the latest server position (updates arrive only ~20x/second)
            it.rx += (it.x - it.rx) * 0.4; it.ry += (it.y - it.ry) * 0.4; it.rz += (it.z - it.rz) * 0.4
            EspTarget("${it.name} ${dist(it).toInt()}m", 1,
                it.rx - 0.3, it.ry - 1.62, it.rz - 0.3,
                it.rx + 0.3, it.ry + 0.18, it.rz + 0.3)
        }

    override fun status(): List<String> {
        val all = players.values.toList()
        if (all.isEmpty()) return listOf("No players loaded nearby.")
        return all.sortedBy { dist(it) }.map {
            "${it.name}  ${dist(it).toInt()}m  (${it.x.toInt()}, ${it.y.toInt()}, ${it.z.toInt()})"
        }
    }

    private fun dist(i: Info): Double {
        val dx = i.x - px; val dy = i.y - py; val dz = i.z - pz
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
