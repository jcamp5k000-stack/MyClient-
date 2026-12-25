package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import org.cloudburstmc.protocol.bedrock.packet.AddEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.AddItemEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import java.util.concurrent.ConcurrentHashMap

/**
 * How many players, mobs and dropped items your game has loaded. A big number is the usual cause of low FPS
 * (mob farms, item piles): move away or turn on FpsBoost. Shows in its card only.
 */
class EntityStats : Module("EntityStats", Category.PERF) {
    override val alwaysListen get() = true

    private val mobs: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    private val items: MutableSet<Long> = ConcurrentHashMap.newKeySet()

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket, is ChangeDimensionPacket -> { mobs.clear(); items.clear() }
            is AddEntityPacket -> mobs += packet.uniqueEntityId
            is AddItemEntityPacket -> items += packet.uniqueEntityId
            is RemoveEntityPacket -> { mobs -= packet.uniqueEntityId; items -= packet.uniqueEntityId }
            else -> {}
        }
        return false
    }

    override fun status(): List<String> {
        val total = PlayerState.others.size + mobs.size + items.size
        return listOf(
            "${PlayerState.others.size} players, ${mobs.size} mobs/entities, ${items.size} dropped items",
            if (total > 250) "That is a lot - expect low FPS here. Try FpsBoost." else "Looks fine."
        )
    }
}
