package dev.myclient.core.modules

import dev.myclient.core.PlayerState
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.EntityEventPacket

/** The server says an entity took damage. (Compared by name so a renamed enum constant can't break the build.) */
internal fun hurtEvent(packet: BedrockPacket): EntityEventPacket? =
    if (packet is EntityEventPacket && packet.type?.name == "HURT") packet else null

/** The server says an entity died. */
internal fun deathEvent(packet: BedrockPacket): EntityEventPacket? =
    if (packet is EntityEventPacket && packet.type?.name == "DEATH") packet else null

/** Closest player (not you, not a friend) within [maxDist] blocks, or null. */
internal fun nearestPlayer(maxDist: Double): PlayerState.Other? {
    var best: PlayerState.Other? = null
    var bestD = maxDist
    for ((id, o) in PlayerState.others) {
        if (id == PlayerState.runtimeId || Friends.isFriend(o.name)) continue
        val d = PlayerState.dist(o.x, o.y, o.z)
        if (d <= bestD) { best = o; bestD = d }
    }
    return best
}

/**
 * Shared combat facts. [lastAttack] is the time of the last hit that left your phone, whether you tapped it yourself
 * (seen in [onServerBound]) or a module sent it ([mark]). SilentAim, WTap and AutoWeapon key off it.
 */
internal object Combat {
    @Volatile var lastAttack = 0L

    /** Names in the server's tab list (filled by PlayerList). AntiBot uses it: real players are in the tab list, fakes are not. */
    val tab: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    @Volatile var antiBot = false

    fun mark() { lastAttack = System.currentTimeMillis() }

    fun onServerBound(p: BedrockPacket) {
        if (p is org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket &&
            p.transactionType == org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType.ITEM_USE_ON_ENTITY &&
            p.actionType == 1) mark()
    }

    /** Players worth hitting: not you, not a friend, and with a real name (skips nameless helper entities). */
    fun valid(id: Long, o: PlayerState.Other): Boolean =
        id != PlayerState.runtimeId && o.name.isNotBlank() && !Friends.isFriend(o.name) &&
            !(antiBot && tab.isNotEmpty() && o.name !in tab)

    /** Smallest turn (degrees, signed) from [fromYaw] to face the point (x, z). */
    fun yawDiff(fromYaw: Double, fromX: Double, fromZ: Double, x: Double, z: Double): Double {
        val yawTo = Math.toDegrees(Math.atan2(-(x - fromX), z - fromZ))
        return wrap(yawTo - fromYaw)
    }

    fun wrap(a: Double): Double = ((a % 360.0) + 540.0) % 360.0 - 180.0

    private val tiers = listOf("netherite" to 6, "diamond" to 5, "iron" to 4, "stone" to 3, "golden" to 2, "wooden" to 1)

    /** 0 = not a weapon, otherwise higher is better (sword > axe > mace > trident, then by material). */
    fun weaponScore(id: String): Int {
        val kind = when {
            id.endsWith("_sword") -> 40
            id.endsWith("_axe") -> 30
            id == "minecraft:mace" -> 35
            id == "minecraft:trident" -> 20
            else -> return 0
        }
        return kind + (tiers.firstOrNull { id.contains(it.first) }?.second ?: 0)
    }

    fun isWeapon(item: Any?): Boolean = weaponScore(dev.myclient.core.Inv.idOf(item)) > 0

    /** Hotbar slot of the best weapon, or -1. */
    fun bestWeaponSlot(): Int {
        var best = -1; var score = 0
        for (i in 0..8) {
            val s = weaponScore(dev.myclient.core.Inv.idOf(dev.myclient.core.Inv.item(i)))
            if (s > score) { score = s; best = i }
        }
        return best
    }
}
