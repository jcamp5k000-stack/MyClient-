package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Inv
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * When you hit someone while holding something that is not a weapon, the server is told you hold your best sword / axe /
 * mace for that hit, and (with `switchBack`) the old slot a moment after the fight. Your own screen keeps showing what
 * you hold. Needs the inventory to have been seen (open and close your inventory once after joining).
 */
class AutoWeapon : Module("AutoWeapon", Category.COMBAT) {
    private val switchBack = setting(Setting.Bool("switchBack", true))
    private val holdMs = setting(Setting.Int("holdMs", 700, 200..3000))
    @Volatile private var returnSlot = -1
    @Volatile private var restoreAt = 0L
    private var lastSeenAttack = 0L
    private var info = "Waiting for a hit."

    override fun onDisable() { restore() }

    private fun restore() {
        val r = returnSlot
        returnSlot = -1
        if (r >= 0) Hands.select(r)
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (Freecam.isActive || packet !is PlayerAuthInputPacket) return false
        Hands.Sender.ctx = context
        val now = System.currentTimeMillis()
        val la = Combat.lastAttack
        if (la != lastSeenAttack) {
            lastSeenAttack = la
            if (returnSlot >= 0) { restoreAt = now + holdMs.value }
            else if (Inv.seen && !Combat.isWeapon(Inv.item(Inv.heldSlot))) {
                val best = Combat.bestWeaponSlot()
                if (best >= 0 && best != Inv.heldSlot && Hands.select(best)) {
                    returnSlot = Inv.heldSlot
                    restoreAt = now + holdMs.value
                    info = "Holding slot ${best + 1} for the fight."
                }
            }
        }
        if (returnSlot >= 0 && now >= restoreAt) {
            if (switchBack.value) restore() else returnSlot = -1
        }
        return false
    }

    override fun status() = listOf(if (Inv.seen) info else "Inventory not seen yet (open and close it once).")
}
