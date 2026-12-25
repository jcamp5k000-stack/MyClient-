package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Inv
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.packet.AnimatePacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import kotlin.math.abs

/**
 * Hits players in range for you at a fixed clicks-per-second. Unlike the other modules this one SENDS packets to the
 * server (a swing and an attack), so servers with anti-cheat can see it and ban for it.
 * Does nothing while Freecam is on. Friends (the Friends module and the `friends` setting) are never hit.
 */
open class KillAura(title: String = "KillAura", cone: Int = 120) : Module(title, Category.COMBAT) {

    private val range = setting(Setting.Float("range", 3.5f, 1f..6f))
    private val cps = setting(Setting.Int("cps", 8, 1..20))
    private val jitter = setting(Setting.Int("jitter", 0, 0..60))             // % random change of the delay between hits (looks less robotic)
    private val fov = setting(Setting.Int("fov", cone, 5..360))               // only hit players inside this view cone
    private val priority = setting(Setting.Int("priority", 0, 0..1, listOf("Distance", "Angle")))
    private val weaponOnly = setting(Setting.Bool("weaponOnly", false))       // only hit while a sword / axe / mace is in your hand
    private val swing = setting(Setting.Bool("swing", true))
    private val friends = setting(Setting.Text("friends", ""))                // names to never hit, comma separated
    private val multi = setting(Setting.Bool("multi", false))                 // hit everyone in range, not just one

    @Volatile private var lastHit = 0L
    @Volatile private var nextDelay = 0L
    @Volatile private var hits = 0
    @Volatile private var lastTarget = ""
    private val rng = java.util.Random()

    override fun onEnable() { nextDelay = 0L }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket && enabled && !Freecam.isActive && PlayerState.hasPosition) tick(packet)
        return false
    }

    private fun rollDelay(): Long {
        val base = 1000.0 / cps.value
        val j = jitter.value / 100.0
        return if (j <= 0.0) base.toLong() else (base * (1.0 + (rng.nextDouble() * 2.0 - 1.0) * j)).toLong().coerceAtLeast(30L)
    }

    private fun tick(input: PlayerAuthInputPacket) {
        val now = System.currentTimeMillis()
        if (now - lastHit < nextDelay) return
        if (weaponOnly.value && Inv.seen && !Combat.isWeapon(Inv.item(Inv.heldSlot))) return
        val skip = friends.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()

        var best: PlayerState.Other? = null
        var bestId = 0L
        var bestScore = Double.MAX_VALUE
        for ((id, o) in PlayerState.others) {
            if (!Combat.valid(id, o) || o.name.lowercase() in skip) continue
            val d = PlayerState.dist(o.x, o.y, o.z)
            if (d > range.value) continue
            val turn = abs(Combat.yawDiff(PlayerState.yaw, PlayerState.x, PlayerState.z, o.x, o.z))
            if (fov.value < 360 && turn > fov.value / 2.0) continue
            if (multi.value) attack(input, id)
            val score = if (priority.value == 1) turn else d
            if (score < bestScore) { best = o; bestId = id; bestScore = score }
        }
        val target = best ?: return
        lastHit = now
        nextDelay = rollDelay()
        if (!multi.value) attack(input, bestId)
        lastTarget = target.name
    }

    private fun attack(input: PlayerAuthInputPacket, id: Long) {
        if (swing.value) {
            context.sendToServer(AnimatePacket().apply {
                action = AnimatePacket.Action.SWING_ARM
                runtimeEntityId = PlayerState.runtimeId
            })
        }
        val pos = input.position
        context.sendToServer(InventoryTransactionPacket().apply {
            transactionType = InventoryTransactionType.ITEM_USE_ON_ENTITY
            actionType = 1                                   // 0 = interact, 1 = attack
            runtimeEntityId = id
            hotbarSlot = Inv.heldSlot
            itemInHand = ItemData.AIR
            Reflect.set(this, "PlayerPosition", Reflect.vec3(pos, pos.x, pos.y, pos.z))
            Reflect.set(this, "ClickPosition", Reflect.vec3(pos, 0f, 0f, 0f))
        })
        Combat.mark()
        hits++
    }

    override fun status(): List<String> = listOf(
        "Hits sent: $hits" + if (lastTarget.isNotEmpty()) " (last: $lastTarget)" else "",
        "Sends real attack packets - anti-cheat can detect this.",
    )
}

/** KillAura with a narrow cone: only hits whoever you are aiming at. */
class TriggerBot : KillAura("TriggerBot", 15)
