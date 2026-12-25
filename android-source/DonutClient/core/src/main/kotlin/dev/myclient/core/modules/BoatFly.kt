package dev.myclient.core.modules

import dev.myclient.core.*
import org.cloudburstmc.protocol.bedrock.packet.*
import kotlin.math.cos
import kotlin.math.sin

/** While you ride a boat: walk forward to fly the way you face; look up to climb, down to descend. */
class BoatFly : Module("BoatFly", Category.PLAYER) {
    override val alwaysListen get() = true
    private val speed = setting(Setting.Float("speed", 0.6f, 0.1f..2f))
    private var self = 0L
    private val ids = java.util.concurrent.ConcurrentHashMap<Long, Long>()   // boat unique id -> runtime id
    @Volatile private var riding: Long? = null
    @Volatile private var current: Long? = null

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket -> { self = packet.uniqueEntityId; ids.clear(); riding = null; current = null }
            is ChangeDimensionPacket -> { ids.clear(); riding = null; current = null }
            is AddEntityPacket -> if (packet.identifier.contains("boat")) ids[packet.uniqueEntityId] = packet.runtimeEntityId
            is SetEntityLinkPacket -> {
                val link = Reflect.get(packet, "EntityLink") ?: return false
                if ((Reflect.get(link, "To") as? Number)?.toLong() != self) return false
                val from = (Reflect.get(link, "From") as? Number)?.toLong() ?: return false
                riding = if ((Reflect.get(link, "Type") as? Enum<*>)?.name == "REMOVE") null else ids[from]
            }
            else -> {}
        }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        // newer game versions drive the boat themselves and name it in every movement packet
        val inVehicle = (Reflect.get(packet, "InputData") as? Set<*>)?.any { (it as? Enum<*>)?.name?.contains("PREDICTED") == true } == true
        val predicted = if (inVehicle) (Reflect.get(packet, "PredictedVehicle") as? Number)?.toLong()?.let { ids[it] } else null
        current = predicted ?: riding
        val boat = current ?: return false
        if (!enabled) return false
        val stick = Reflect.get(packet, "Motion")
        val forward = stick != null && ((Reflect.get(stick, "Y") as? Number)?.toFloat() ?: 0f) > 0.1f
        val yaw = Math.toRadians(PlayerState.yaw)
        val s = if (forward) speed.value.toDouble() else 0.0
        val up = when {
            PlayerState.pitch < -20 -> speed.value * 0.6
            PlayerState.pitch > 35 -> -speed.value * 0.6
            else -> 0.04          // cancels gravity: hover
        }
        context.sendToClient(SetEntityMotionPacket().apply {
            runtimeEntityId = boat
            Reflect.set(this, "Motion", Reflect.vec3(packet.position, (-sin(yaw) * s).toFloat(), up.toFloat(), (cos(yaw) * s).toFloat()))
        })
        return false
    }

    override fun status() = listOf(if (current != null) "In a boat." else "Not detected in a boat (boats seen: ${ids.size}).")
}
