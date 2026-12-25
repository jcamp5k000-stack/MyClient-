package dev.myclient.core.modules

import dev.myclient.core.*
import org.cloudburstmc.protocol.bedrock.data.inventory.ItemData
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.packet.*

/**
 * Hold an end crystal and hold down on obsidian: crystals are placed and broken over and over until you let go.
 *
 * On touch screens "holding down" reaches the server as block-breaking actions, so those start and stop the loop.
 * A plain "use on block" (controller / mouse repeat) keeps it going for a short moment each time.
 */
class FastCrystal : Module("FastCrystal", Category.COMBAT) {
    override val alwaysListen get() = true

    private val delayMs = setting(Setting.Int("delayMs", 0, 0..500))
    private val range = setting(Setting.Float("range", 6f, 3f..7f))
    // A crystal that was already hit is not hit again for this long (it is gone as soon as the server answers).
    // Before, every movement packet re-sent a break for the same crystal until it disappeared.
    private val rehitMs = setting(Setting.Int("rehitMs", 250, 50..1000))

    private class Target(val x: Int, val y: Int, val z: Int, val pos: Any)
    private class C(val unique: Long, val x: Double, val y: Double, val z: Double)

    private val crystals = java.util.concurrent.ConcurrentHashMap<Long, C>()
    private val hitAt = java.util.concurrent.ConcurrentHashMap<Long, Long>()   // crystal runtime id -> when its break was last sent
    @Volatile private var target: Target? = null
    @Volatile private var until = 0L
    @Volatile private var playerPos: Any? = null
    @Volatile private var template: InventoryTransactionPacket? = null   // your last real tap with a crystal
    @Volatile private var lastPlace = 0L
    @Volatile private var placed = 0
    @Volatile private var popped = 0
    @Volatile private var info = "Hold a crystal, then hold down on obsidian."

    private fun holdingCrystal() = Inv.idOf(Inv.held()) == "minecraft:end_crystal"

    private fun stop() { target = null; until = 0L }

    override fun onDisable() = stop()

    private fun num(o: Any, prop: String) = (Reflect.get(o, prop) as? Number)?.toInt()

    private fun targetAt(pos: Any): Target? {
        val x = num(pos, "X") ?: return null
        val y = num(pos, "Y") ?: return null
        val z = num(pos, "Z") ?: return null
        return Target(x, y, z, pos)
    }

    /** One block-breaking action of yours (finger down / still down / lifted). */
    private fun onBlockAction(a: Any) {
        when ((Reflect.get(a, "Action") as? Enum<*>)?.name) {
            "START_BREAK", "BLOCK_CONTINUE_DESTROY", "CONTINUE_BREAK" -> {
                if (!holdingCrystal()) return
                target = Reflect.get(a, "BlockPosition")?.let { targetAt(it) } ?: return
                until = System.currentTimeMillis() + 10_000L      // safety stop if the "lifted" action never comes
            }
            "ABORT_BREAK", "STOP_BREAK", "BLOCK_PREDICT_DESTROY" -> stop()
        }
    }

    /** A "use item on block" of yours. Only counts on obsidian / bedrock (when their ids are known). */
    private fun onUse(use: Any) {
        if (num(use, "ActionType") != 0 || !holdingCrystal()) return
        val rid = BlockNames.rid(Reflect.get(use, "BlockDefinition"))
        val obsidian = BlockNames.idOf("minecraft:obsidian")
        if (obsidian != null && rid != null && rid != obsidian && rid != BlockNames.idOf("minecraft:bedrock")) return
        val t = Reflect.get(use, "BlockPosition")?.let { targetAt(it) } ?: return
        target = t
        until = maxOf(until, System.currentTimeMillis() + 300L)
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (!enabled || Freecam.isActive) return false
        if (packet is InventoryTransactionPacket) {
            if (packet.transactionType == InventoryTransactionType.ITEM_USE && packet.actionType == 0 && holdingCrystal()) {
                template = packet
                onUse(packet)
            }
        } else if (packet is PlayerAuthInputPacket) {
            playerPos = packet.position
            Reflect.get(packet, "ItemUseTransaction")?.let { onUse(it) }
            (Reflect.get(packet, "PlayerActions") as? List<*>)?.forEach { a -> if (a != null) onBlockAction(a) }
            tick()
        } else if (PacketNames.of(packet) == "PlayerActionPacket") {
            onBlockAction(packet)
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket, is ChangeDimensionPacket -> { crystals.clear(); hitAt.clear(); template = null; stop() }
            is AddEntityPacket -> if (packet.identifier == "minecraft:ender_crystal") {
                val p = packet.position
                val c = C(packet.uniqueEntityId, p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
                crystals[packet.runtimeEntityId] = c
                // break it the moment it appears, then place the next one
                val t = target
                if (enabled && t != null && active(t) && onTop(c, t)) {
                    if (attack(packet.runtimeEntityId) && delayMs.value == 0) place(t)
                }
            }
            is RemoveEntityPacket -> {
                crystals.entries.removeIf { e -> (e.value.unique == packet.uniqueEntityId).also { if (it) hitAt.remove(e.key) } }
            }
            else -> {}
        }
        return false
    }

    private fun active(t: Target) = System.currentTimeMillis() < until && holdingCrystal() && !Freecam.isActive &&
        PlayerState.dist(t.x + 0.5, t.y + 0.5, t.z + 0.5) <= range.value

    private fun onTop(c: C, t: Target) = Math.floor(c.x).toInt() == t.x && Math.floor(c.z).toInt() == t.z &&
        Math.abs(c.y - (t.y + 1)) < 1.5

    private fun tick() {
        val t = target ?: return
        if (!active(t)) { stop(); return }
        if (System.currentTimeMillis() - lastPlace < delayMs.value) return
        val c = crystals.entries.firstOrNull { onTop(it.value, t) }
        if (c != null) {
            // break it, and place the next one in the same tick - but only when a break really went out.
            // If it was hit a moment ago we are just waiting for the server, so send nothing at all.
            if (attack(c.key)) place(t)
            return
        }
        // no crystal there: place one, but do not repeat the place every tick while the server is still answering
        if (System.currentTimeMillis() - lastPlace < maxOf(delayMs.value, 100)) return
        place(t)
    }

    private fun swing() = context.sendToServer(AnimatePacket().apply {
        action = AnimatePacket.Action.SWING_ARM
        runtimeEntityId = PlayerState.runtimeId
    })

    /** Sends one break for crystal [id]. Returns false (and sends nothing) when it was hit less than [rehitMs] ago. */
    private fun attack(id: Long): Boolean {
        val pos = playerPos ?: return false
        val now = System.currentTimeMillis()
        val last = hitAt[id]
        if (last != null && now - last < rehitMs.value) return false
        if (hitAt.size > 256) hitAt.entries.removeIf { now - it.value > 2000L }
        hitAt[id] = now
        swing()
        context.sendToServer(InventoryTransactionPacket().apply {
            transactionType = InventoryTransactionType.ITEM_USE_ON_ENTITY
            actionType = 1
            runtimeEntityId = id
            hotbarSlot = Inv.heldSlot
            itemInHand = ItemData.AIR
            Reflect.set(this, "PlayerPosition", Reflect.vec3(pos, PlayerState.x.toFloat(), PlayerState.y.toFloat(), PlayerState.z.toFloat()))
            Reflect.set(this, "ClickPosition", Reflect.vec3(pos, 0f, 0f, 0f))
        })
        popped++
        return true
    }

    /** Right-click the top of the obsidian with the crystal. */
    private fun place(t: Target) {
        val pos = playerPos ?: return
        val held = Inv.held() ?: return
        val base = template
        val def = BlockNames.defOf("minecraft:obsidian") ?: base?.let { Reflect.get(it, "BlockDefinition") }
        if (def == null) { info = "Obsidian not learned yet: tap obsidian once with the crystal."; return }

        val p = InventoryTransactionPacket()
        if (base != null) Reflect.copyBean(base, p)       // keeps any extra fields your game version sends
        else {
            for ((prop, value) in listOf("TriggerType" to "PLAYER_INPUT", "ClientInteractPrediction" to "SUCCESS", "ClientCooldownState" to "OFF")) {
                Hands.enumFor(p, prop, value)?.let { Reflect.set(p, prop, it) }
            }
        }
        p.transactionType = InventoryTransactionType.ITEM_USE
        p.actionType = 0
        p.hotbarSlot = Inv.heldSlot
        Reflect.set(p, "ItemInHand", held)
        Reflect.set(p, "BlockPosition", t.pos)
        Reflect.set(p, "BlockFace", 1)                    // top face
        Reflect.set(p, "BlockDefinition", def)
        Reflect.set(p, "PlayerPosition", Reflect.vec3(pos, PlayerState.x.toFloat(), PlayerState.y.toFloat(), PlayerState.z.toFloat()))
        Reflect.set(p, "ClickPosition", Reflect.vec3(pos, 0.5f, 1f, 0.5f))
        lastPlace = System.currentTimeMillis()
        swing()
        context.sendToServer(p)
        placed++
        info = "Crystalling at ${t.x} ${t.y} ${t.z}."
    }

    override fun status() = listOf(info, "Place attempts $placed, breaks sent $popped.",
        "Sends real place/attack packets - anti-cheat can detect this.")
}
