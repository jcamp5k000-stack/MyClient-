package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.AddEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityDeltaPacket
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import java.util.concurrent.ConcurrentHashMap

/** Boxes for mobs and animals the server has loaded for you (not players, not dropped items). */
class MobEsp : Module("MobEsp", Category.RENDER), EspSource {
    override val alwaysListen get() = true

    private val range = setting(Setting.Int("range", 96, 16..512))
    private val maxBoxes = setting(Setting.Int("maxBoxes", 40, 5..150))
    private val only = setting(Setting.Text("only", ""))   // e.g.  .set MobEsp only zombie, creeper   (empty = all)

    private class Mob(val uid: Long, val name: String, var x: Double, var y: Double, var z: Double)

    private val mobs = ConcurrentHashMap<Long, Mob>()   // by runtime entity id
    private val ignore = setOf("item", "xp_orb", "arrow", "falling_block", "painting", "armor_stand", "fishing_hook",
        "thrown_trident", "snowball", "egg", "ender_pearl", "xp_bottle", "tnt", "area_effect_cloud", "lightning_bolt", "npc")

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket, is ChangeDimensionPacket -> mobs.clear()
            is AddEntityPacket -> {
                val id = (packet.identifier ?: return false).removePrefix("minecraft:")
                if (id in ignore) return false
                val p = packet.position
                mobs[packet.runtimeEntityId] = Mob(packet.uniqueEntityId, id, p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
            }
            is MoveEntityAbsolutePacket -> mobs[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble(); it.z = p.z.toDouble()
            }
            is MoveEntityDeltaPacket -> mobs[packet.runtimeEntityId]?.let {
                val f = packet.flags
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_X)) it.x = packet.x.toDouble()
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_Y)) it.y = packet.y.toDouble()
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_Z)) it.z = packet.z.toDouble()
            }
            is RemoveEntityPacket -> mobs.entries.removeIf { it.value.uid == packet.uniqueEntityId }
            else -> {}
        }
        return false
    }

    private fun visible(): List<Mob> {
        val names = only.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        return mobs.values
            .filter { names.isEmpty() || names.any { n -> n in it.name } }
            .filter { PlayerState.dist(it.x, it.y, it.z) <= range.value }
            .sortedBy { PlayerState.dist(it.x, it.y, it.z) }
    }

    override fun espTargets(): List<EspTarget> {
        if (!enabled) return emptyList()
        return visible().take(maxBoxes.value).map {
            val label = it.name.replace('_', ' ') + " " + PlayerState.dist(it.x, it.y, it.z).toInt() + "m"
            EspTarget(label, EspKind.MOB, it.x - 0.4, it.y, it.z - 0.4, it.x + 0.4, it.y + 1.6, it.z + 0.4)
        }
    }

    override fun status(): List<String> =
        listOf("${mobs.size} mobs loaded", "Filter: .set MobEsp only zombie, creeper") +
            visible().take(6).map { "${it.name}  ${PlayerState.dist(it.x, it.y, it.z).toInt()}m" }
}
