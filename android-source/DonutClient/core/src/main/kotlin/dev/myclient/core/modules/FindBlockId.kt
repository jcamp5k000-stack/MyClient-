package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Inv
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import kotlin.math.abs
import org.cloudburstmc.protocol.bedrock.packet.UpdateBlockPacket

/**
 * Switch on, then place, break or tap a block: its id is shown in chat and in the menu.
 * Type the ones you want into blockIds, e.g. "diamond_ore=123, tnt=45".
 */
class FindBlockId : Module("FindBlockId", Category.DONUT) {
    override val alwaysListen get() = true

    private val blockIds = setting(Setting.Text("blockIds", ""))
    private val found = LinkedHashMap<String, Int>()

    private class Tap(val x: Int, val y: Int, val z: Int, val at: Long, val name: String)
    @Volatile private var placing: Tap? = null
    @Volatile private var broken: Tap? = null
    private var brokenId = 0
    private var lastText = ""
    private var lastAt = 0L

    @Volatile private var seen = ""
    private fun sync() {
        val text = blockIds.value
        if (text != seen) { seen = text; BlockNames.setManual(text) }
    }

    private fun num(o: Any, name: String) = (Reflect.get(o, name) as? Number)?.toInt()

    /** Every place/break is shown; only the same message within 1.5 s is skipped (the game repeats packets). */
    private fun report(name: String, id: Int, how: String) {
        val short = name.removePrefix("minecraft:").ifEmpty { "block" }
        val text = "$short=$id ($how)"
        synchronized(found) {
            val now = System.currentTimeMillis()
            if (text == lastText && now - lastAt < 1500) return
            lastText = text; lastAt = now
            found.remove(short)
            found[short] = id
            while (found.size > 40) found.remove(found.keys.first())
        }
        context.log("FindBlockId: $text")
        context.sendToClient(clientMessage(text))
    }

    /** A "use item on block" action, sent either on its own or inside the movement packet. */
    private fun onUse(use: Any) {
        val action = num(use, "ActionType") ?: return
        if (action != 0 && action != 2) return          // 0 = use / place on a block, 2 = break
        val pos = Reflect.get(use, "BlockPosition") ?: return
        var x = num(pos, "X") ?: return
        var y = num(pos, "Y") ?: return
        var z = num(pos, "Z") ?: return
        val target = BlockNames.rid(Reflect.get(use, "BlockDefinition"))   // the block you touched
        val now = System.currentTimeMillis()
        if (action == 2) {
            if (target == null || target == 0) return
            broken = Tap(x, y, z, now, "")
            brokenId = target
            report("broken_block", target, "broke")
            return
        }
        val item = Reflect.get(use, "ItemInHand")
        val name = Inv.idOf(item)
        val own = item?.let { BlockNames.rid(Reflect.get(it, "BlockDefinition")) }
        if (own == null || own == 0) {                  // not holding a block: show what you tapped
            if (target != null && target != 0) report("tapped_block", target, "tapped")
            return
        }
        val face = num(use, "BlockFace") ?: return
        if (face !in 0..5) return
        x += intArrayOf(0, 0, 0, 0, -1, 1)[face]
        y += intArrayOf(-1, 1, 0, 0, 0, 0)[face]
        z += intArrayOf(0, 0, -1, 1, 0, 0)[face]
        placing = Tap(x, y, z, now, name)
        report(name, own, "holding, placed")
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        sync()
        if (!enabled) return false
        if (packet is InventoryTransactionPacket) {
            if ((Reflect.get(packet, "TransactionType") as? Enum<*>)?.name == "ITEM_USE") onUse(packet)
        } else if (packet is PlayerAuthInputPacket) {
            Reflect.get(packet, "ItemUseTransaction")?.let { onUse(it) }
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        sync()
        if (packet is StartGamePacket) {
            synchronized(found) { found.clear() }
            placing = null; broken = null
        }
        if (!enabled) return false
        val now = System.currentTimeMillis()
        if (packet is UpdateBlockPacket) {
            val t = placing ?: return false
            if (now - t.at > 3000 || (num(packet, "DataLayer") ?: 0) != 0) return false
            val p = packet.blockPosition
            if (p.x != t.x || p.y != t.y || p.z != t.z) return false
            val id = BlockNames.rid(Reflect.get(packet, "Definition")) ?: return false
            placing = null
            report(t.name, id, "server placed")
        } else if (PacketNames.of(packet) == "AddItemEntityPacket") {
            // name a broken block by what drops out of it
            val t = broken ?: return false
            if (now - t.at > 2000) return false
            val p = Reflect.get(packet, "Position") ?: return false
            fun f(n: String) = (Reflect.get(p, n) as? Number)?.toDouble() ?: 0.0
            if (abs(f("X") - t.x - 0.5) > 1.5 || abs(f("Y") - t.y - 0.5) > 1.5 || abs(f("Z") - t.z - 0.5) > 1.5) return false
            val drop = Inv.idOf(Reflect.get(packet, "ItemInHand"))
            if (drop.isEmpty()) return false
            broken = null
            report("drop:" + drop.removePrefix("minecraft:"), brokenId, "broke")
        }
        return false
    }

    override fun status(): List<String> {
        sync()
        val lines = ArrayList<String>()
        lines += "${BlockNames.size} ids typed in. Switch on, then place, break or tap a block."
        // read straight from the always-on inventory copy, so no relog or timing is needed
        if (!Inv.seen) lines += "Inventory not seen yet."
        else {
            val inv = (0..35).mapNotNull { Inv.item(it) }.filter { !Inv.isEmpty(it) }
            val blocks = inv.mapNotNull { item ->
                val id = BlockNames.rid(Reflect.get(item, "BlockDefinition"))
                if (id == null || id == 0) null else "${Inv.idOf(item).removePrefix("minecraft:")}=$id"
            }.distinct()
            lines += "Inventory: ${inv.size} items, ${blocks.size} with a block id."
            lines += blocks
        }
        lines += "Recently seen:"
        synchronized(found) { found.entries.toList().asReversed().forEach { lines += "${it.key}=${it.value}" } }
        return lines
    }
}
