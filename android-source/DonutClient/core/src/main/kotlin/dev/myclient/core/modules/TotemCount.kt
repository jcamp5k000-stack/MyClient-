package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Inv
import dev.myclient.core.Module
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/** Shows how many totems you carry and warns when you are running low. Local only. */
class TotemCount : Module("TotemCount", Category.COMBAT) {

    private val warnAt = setting(Setting.Int("warnAt", 3, 0..36))            // red warning at or below this many
    private val alwaysShow = setting(Setting.Bool("alwaysShow", false))      // false = only show when low (keeps the hotbar text free)

    @Volatile private var last = 0L
    @Volatile private var count = 0
    @Volatile private var warned = false

    private fun total(): Int {
        var n = (0 until 36).count { Inv.idOf(Inv.item(it)) == Inv.TOTEM }
        if (Inv.offhandKnown && Inv.idOf(Inv.offhand) == Inv.TOTEM) n++
        return n
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket || !Inv.seen) return false
        val now = System.currentTimeMillis()
        if (now - last < 500) return false
        last = now
        count = total()
        val low = count <= warnAt.value
        if (low) {
            actionBar(context, "\u00a7c\u00a7lTotems: $count", 14)
            if (!warned) { warned = true; context.sendToClient(clientMessage("Low on totems: $count left")) }
        } else {
            warned = false
            if (alwaysShow.value) actionBar(context, "\u00a7aTotems: \u00a7f$count", 14)
        }
        return false
    }

    override fun onDisable() { warned = false }

    override fun status(): List<String> =
        listOf(if (!Inv.seen) "Inventory not seen yet - open your inventory once or rejoin." else "Totems carried: $count")
}
