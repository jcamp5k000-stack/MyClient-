package dev.myclient.core

import org.cloudburstmc.protocol.bedrock.packet.AddPlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityDeltaPacket
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/**
 * Shared, always-on view of the game: where you are and which players the server has loaded for you.
 * [ModuleManager] feeds it before any module runs, so modules never have to track this themselves.
 */
object PlayerState {
    @Volatile var x = 0.0
    @Volatile var y = 0.0
    @Volatile var z = 0.0
    @Volatile var yaw = 0.0
    @Volatile var pitch = 0.0
    @Volatile var hasPosition = false
    @Volatile var runtimeId = -1L

    class Other(val name: String, val uniqueId: Long, @Volatile var x: Double, @Volatile var y: Double, @Volatile var z: Double)

    val others = ConcurrentHashMap<Long, Other>() // by runtime entity id

    fun dist(ox: Double, oy: Double, oz: Double): Double {
        val dx = ox - x; val dy = oy - y; val dz = oz - z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun flatDist(ox: Double, oz: Double): Double {
        val dx = ox - x; val dz = oz - z
        return sqrt(dx * dx + dz * dz)
    }

    fun onServerBound(packet: BedrockPacket) {
        if (packet is PlayerAuthInputPacket) {
            val p = packet.position
            val r = packet.rotation
            x = p.x.toDouble(); y = p.y.toDouble(); z = p.z.toDouble()
            yaw = r.y.toDouble(); pitch = r.x.toDouble()
            hasPosition = true
        }
    }

    fun onClientBound(packet: BedrockPacket) {
        when (packet) {
            is StartGamePacket -> { runtimeId = packet.runtimeEntityId; others.clear() }
            is ChangeDimensionPacket -> others.clear()
            is AddPlayerPacket -> {
                val p = packet.position
                others[packet.runtimeEntityId] = Other(
                    packet.username ?: "?", packet.uniqueEntityId, p.x.toDouble(), p.y.toDouble(), p.z.toDouble()
                )
            }
            is MovePlayerPacket -> others[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble(); it.z = p.z.toDouble()
            }
            is MoveEntityAbsolutePacket -> others[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble() + 1.62; it.z = p.z.toDouble()
            }
            is MoveEntityDeltaPacket -> others[packet.runtimeEntityId]?.let {
                val f = packet.flags
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_X)) it.x = packet.x.toDouble()
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_Y)) it.y = packet.y.toDouble() + 1.62
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_Z)) it.z = packet.z.toDouble()
            }
            is RemoveEntityPacket -> others.entries.removeIf { it.value.uniqueId == packet.uniqueEntityId }
            else -> {}
        }
    }
}
