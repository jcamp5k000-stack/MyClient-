package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/**
 * Waypoints drawn by the ESP overlay. Type in Minecraft chat (never sent to the server):
 *   .wp add <name>   .wp del <name>   .wp list   .wp clear
 */
class Waypoints : Module("Waypoints", Category.RENDER), EspSource {

    private class Wp(val x: Double, val y: Double, val z: Double)
    private val points = ConcurrentHashMap<String, Wp>()
    @Volatile private var px = 0.0
    @Volatile private var py = 0.0
    @Volatile private var pz = 0.0

    override val alwaysListen get() = true

    companion object { @Volatile var instance: Waypoints? = null }
    init { instance = this }

    /** Used by other modules (ChunkFinder). The point is drawn while the Waypoints module is switched on. */
    fun add(name: String, x: Double, y: Double, z: Double) {
        if (points.size < 60 || points.containsKey(name)) points[name] = Wp(x, y, z)
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket) {
            val p = packet.position
            px = p.x.toDouble(); py = p.y.toDouble(); pz = p.z.toDouble()
            return false
        }
        if (!enabled || packet !is TextPacket) return false
        val msg = packet.message?.trim() ?: return false
        if (!msg.startsWith(".wp")) return false
        val args = msg.split(' ').filter { it.isNotEmpty() }.drop(1)
        reply(args)
        return true // never forward the command to the server
    }

    private fun reply(args: List<String>) {
        when (args.firstOrNull()?.lowercase()) {
            "add" -> {
                val name = args.getOrNull(1) ?: return say("Usage: .wp add <name>")
                points[name] = Wp(px, py, pz)
                say("Saved '$name' at ${px.toInt()} ${py.toInt()} ${pz.toInt()}")
            }
            "del" -> {
                val name = args.getOrNull(1) ?: return say("Usage: .wp del <name>")
                say(if (points.remove(name) != null) "Removed '$name'" else "No waypoint '$name'")
            }
            "list" -> if (points.isEmpty()) say("No waypoints.") else
                points.forEach { (n, w) -> say("$n: ${w.x.toInt()} ${w.y.toInt()} ${w.z.toInt()} (${dist(w).toInt()}m)") }
            "clear" -> { points.clear(); say("Cleared.") }
            else -> say("Commands: .wp add <name> | del <name> | list | clear")
        }
    }

    private fun say(text: String) = context.sendToClient(clientMessage(text))

    override fun espTargets(): List<EspTarget> =
        if (!enabled) emptyList() else points.map { (n, w) ->
            EspTarget("$n ${dist(w).toInt()}m", 2, w.x - 0.5, w.y, w.z - 0.5, w.x + 0.5, w.y + 2.0, w.z + 0.5)
        }

    override fun status(): List<String> =
        listOf("Chat: .wp add <name> / del / list / clear") + points.map { (n, w) -> "$n  ${dist(w).toInt()}m" }

    private fun dist(w: Wp): Double {
        val dx = w.x - px; val dy = w.y - py; val dz = w.z - pz
        return sqrt(dx * dx + dy * dy + dz * dz)
    }
}
