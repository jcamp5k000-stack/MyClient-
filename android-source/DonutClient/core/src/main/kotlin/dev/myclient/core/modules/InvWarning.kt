package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Inv
import dev.myclient.core.Module
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket

/** Warns when your inventory is nearly full (handy when farming or looting). Reads the inventory packets the server sends. */
class InvWarning : Module("InvWarning", Category.PLAYER) {

    private val warnAt = setting(Setting.Int("warnAt", 2, 0..10))         // warn when this many slots (or fewer) are free
    private val everySec = setting(Setting.Int("everySec", 20, 5..120))
    private var last = 0L
    private var free = -1

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is InventoryContentPacket && packet !is InventorySlotPacket) return false
        if (!Inv.seen) return false
        var f = 0
        for (i in 0 until 36) if (Inv.isEmpty(Inv.item(i))) f++
        free = f
        val now = System.currentTimeMillis()
        if (f <= warnAt.value && now - last > everySec.value * 1000L) {
            last = now
            actionBar(context, if (f == 0) "\u00a7cInventory FULL" else "\u00a7eInventory almost full \u00a7f($f free)", 60)
        }
        return false
    }

    override fun status(): List<String> =
        listOf(if (free < 0) "Inventory not seen yet." else "$free of 36 slots free. Warns at ${warnAt.value} or fewer.")
}
