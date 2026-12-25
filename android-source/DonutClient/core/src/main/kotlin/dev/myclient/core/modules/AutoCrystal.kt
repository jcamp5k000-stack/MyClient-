package dev.myclient.core.modules

import dev.myclient.core.*
import org.cloudburstmc.protocol.bedrock.packet.*
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType

/** Breaks end crystals in reach as soon as they appear. You place them, it pops them. */
class AutoCrystal : Module("AutoCrystal", Category.COMBAT) {
    override val alwaysListen get() = true
    private val range = setting(Setting.Float("range", 4.5f, 1f..6f))
    private val delayMs = setting(Setting.Int("delayMs", 60, 0..500))
    private val minSelf = setting(Setting.Float("minSelfDistance", 0f, 0f..4f))   // skip crystals this close to you

    private class C(val unique: Long, val x: Double, val y: Double, val z: Double)
    private val crystals = java.util.concurrent.ConcurrentHashMap<Long, C>()
    private var last = 0L

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket, is ChangeDimensionPacket -> crystals.clear()
            is AddEntityPacket -> if (packet.identifier == "minecraft:ender_crystal") {
                val p = packet.position
                crystals[packet.runtimeEntityId] = C(packet.uniqueEntityId, p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
            }
            is RemoveEntityPacket -> crystals.entries.removeIf { it.value.unique == packet.uniqueEntityId }
            else -> {}
        }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (!enabled || packet !is PlayerAuthInputPacket || Freecam.isActive) return false
        val now = System.currentTimeMillis()
        if (now - last < delayMs.value) return false
        val target = crystals.entries.firstOrNull {
            val d = PlayerState.dist(it.value.x, it.value.y, it.value.z)
            d <= range.value && d >= minSelf.value
        } ?: return false
        last = now
        val pos = packet.position
        context.sendToServer(AnimatePacket().apply {
            action = AnimatePacket.Action.SWING_ARM
            runtimeEntityId = PlayerState.runtimeId
        })
        context.sendToServer(InventoryTransactionPacket().apply {
            transactionType = InventoryTransactionType.ITEM_USE_ON_ENTITY
            actionType = 1
            runtimeEntityId = target.key
            hotbarSlot = Inv.heldSlot
            itemInHand = ItemData.AIR
            Reflect.set(this, "PlayerPosition", Reflect.vec3(pos, pos.x, pos.y, pos.z))
            Reflect.set(this, "ClickPosition", Reflect.vec3(pos, 0f, 0f, 0f))
        })
        return false
    }
}
