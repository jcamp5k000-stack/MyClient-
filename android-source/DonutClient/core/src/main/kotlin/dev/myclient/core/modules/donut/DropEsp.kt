package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.AddItemEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import java.util.concurrent.ConcurrentHashMap

/** Highlights items lying on the ground (loot from fights, dropped stacks). Junk blocks are hidden by default. */
class DropEsp : Module("DropEsp", Category.DONUT), EspSource {
    override val alwaysListen get() = true

    private val range = setting(Setting.Int("range", 48, 8..256))
    private val hideJunk = setting(Setting.Bool("hideJunk", true))

    private val onlyItems = setting(Setting.Text("onlyItems", "", pick = 2))   // empty = show everything

    private class Drop(val uid: Long, val name: String, val count: Int, var x: Double, var y: Double, var z: Double, val at: Long)

    private val drops = ConcurrentHashMap<Long, Drop>()   // by runtime entity id
    private val junk = setOf(
        "cobblestone", "dirt", "netherrack", "gravel", "cobbled_deepslate", "rotten_flesh", "bone",
        "andesite", "diorite", "granite", "sand", "cobblestone_wall", "stone", "deepslate", "tuff"
    )

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket, is ChangeDimensionPacket -> drops.clear()
            is AddItemEntityPacket -> {
                val item = packet.itemInHand
                val id = runCatching { item.definition.getIdentifier() }.getOrNull()?.removePrefix("minecraft:") ?: "item"
                val p = packet.position
                drops[packet.runtimeEntityId] = Drop(
                    packet.uniqueEntityId, id, runCatching { item.count }.getOrDefault(1),
                    p.x.toDouble(), p.y.toDouble(), p.z.toDouble(), System.currentTimeMillis()
                )
            }
            is MoveEntityAbsolutePacket -> drops[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble(); it.z = p.z.toDouble()
            }
            is RemoveEntityPacket -> drops.entries.removeIf { it.value.uid == packet.uniqueEntityId }
            else -> {}
        }
        return false
    }

    private fun visible(): List<Drop> {
        val now = System.currentTimeMillis()
        drops.entries.removeIf { now - it.value.at > 5 * 60_000L }   // items despawn after 5 minutes
        val only = onlyItems.value.split(',').map { it.trim().lowercase().removePrefix("minecraft:") }.filter { it.isNotEmpty() }.toSet()
        return drops.values.filter {
            (if (only.isEmpty()) !(hideJunk.value && it.name in junk) else it.name.removePrefix("minecraft:") in only) &&
                PlayerState.dist(it.x, it.y, it.z) <= range.value
        }
    }

    override fun espTargets(): List<EspTarget> {
        if (!enabled) return emptyList()
        return visible().sortedBy { PlayerState.dist(it.x, it.y, it.z) }.take(60).map {
            val label = (if (it.count > 1) "${it.name.replace('_', ' ')} x${it.count}" else it.name.replace('_', ' ')) +
                " ${PlayerState.dist(it.x, it.y, it.z).toInt()}m"
            EspTarget(label, EspKind.DROP, it.x - 0.25, it.y, it.z - 0.25, it.x + 0.25, it.y + 0.5, it.z + 0.25)
        }
    }

    override fun status(): List<String> {
        val v = visible().sortedBy { PlayerState.dist(it.x, it.y, it.z) }.take(8)
        if (v.isEmpty()) return listOf("No dropped items nearby.")
        return v.map { "${it.name} x${it.count}  ${PlayerState.dist(it.x, it.y, it.z).toInt()}m" }
    }
}
