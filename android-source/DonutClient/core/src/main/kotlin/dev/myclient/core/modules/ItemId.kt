package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Inv
import dev.myclient.core.ItemSeen
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.MobEquipmentPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Says the id of an item. It now notices every way an item shows up:
 *  - the item in your hand (checked every movement packet, so it works the moment you switch on, no slot change needed),
 *  - hotbar changes, item use, and every inventory move (including moves that start in a chest, the cursor or a slot
 *    the app does not track),
 *  - items inside a chest / shulker / furnace you open (their names are remembered for the menu pickers),
 *  - the new-style packets where item use and inventory moves ride inside the movement packet.
 * Every id is also remembered for the menu's id pickers, even while this module is off (it just stays quiet then).
 */
class ItemId : Module("ItemId", Category.DONUT) {
    override val alwaysListen get() = true

    private val showHeld = setting(Setting.Bool("announceHeld", true))     // say the id of whatever you hold when it changes
    private val showMoves = setting(Setting.Bool("announceMoves", true))   // say the id of items you move / use

    private var lastId = ""
    private var lastAt = 0L
    private var heldSeen = ""
    private var pollAt = 0L

    private fun report(item: Any?, source: String) {
        val id = Inv.describe(item)
        if (id.isEmpty() || id == "minecraft:air") return
        ItemSeen.add(id)
        if (!enabled) return
        val now = System.currentTimeMillis()
        if (id == lastId && now - lastAt < 1500L) return
        lastId = id; lastAt = now
        say("Item id: ${Inv.label(item)}" + (if (source.isEmpty()) "" else " ($source)"))
    }

    /** Remembers the names in a list of items without announcing them (chest contents, creative list...). */
    private fun remember(list: List<*>?) {
        if (list == null) return
        for (it in list) {
            if (it == null) continue
            val id = Inv.describe(it)
            if (id.isNotEmpty() && id != "minecraft:air") ItemSeen.add(id)
        }
    }

    private fun readRequests(requests: Any?) {
        for (request in Inv.listOfAny(requests)) {
            if (request == null) continue
            for (action in Inv.listOfAny(Reflect.get(request, "Actions"))) {
                if (action == null) continue
                // the slot the move starts from if we track it, otherwise the item on the cursor (chest slots, crafting...)
                val item = Inv.sourceItem(action) ?: Inv.cursor
                report(item, "moved")
            }
        }
    }

    private var diagAt = 0L

    private fun say(text: String) { runCatching { context.sendToClient(clientMessage(text)) } }

    override fun onEnable() {
        // say what you are holding right now, so switching the module on already shows something
        heldSeen = ""
        say("ItemId ON. Hold, move or use an item and its id is shown here.")
        runCatching { pollHeld(true) }
        if (!Inv.seen) say("Your inventory has not reached the client yet: open your inventory once, then hold an item.")
    }

    private fun pollHeld(force: Boolean) {
        val now = System.currentTimeMillis()
        if (!force && now - pollAt < 150L) return
        pollAt = now
        val item = Inv.held()
        val id = Inv.describe(item)
        if (id.isEmpty()) {
            // something is in the slot but we cannot read a name from it: show what it looks like so it can be fixed
            if (item != null && enabled && now - diagAt > 5000L) {
                diagAt = now
                say("Cannot read this item (slot ${Inv.heldSlot}): " + Reflect.dump(item))
            }
            heldSeen = ""
            return
        }
        if (id == "minecraft:air") { heldSeen = ""; return }
        ItemSeen.add(id)
        val shown = Inv.label(item, withCount = false)      // id + custom name; a changing stack size is not a new item
        if (shown == heldSeen) return
        heldSeen = shown
        if (enabled && showHeld.value) {
            lastId = id; lastAt = now
            say("Item id: $shown (holding)")
        }
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        try {
            when {
                packet is MobEquipmentPacket -> report(Reflect.get(packet, "Item"), "holding")
                packet is InventoryTransactionPacket -> if (showMoves.value || !enabled) report(Reflect.get(packet, "ItemInHand"), "used")
                packet is PlayerAuthInputPacket -> {
                    // 1.21.x sends item use and inventory moves inside the movement packet
                    Reflect.get(packet, "ItemUseTransaction")?.let { report(Reflect.get(it, "ItemInHand"), "used") }
                    Reflect.get(packet, "ItemStackRequest")?.let { readRequests(listOf(it)) }
                    pollHeld(false)
                }
                PacketNames.of(packet) == "ItemStackRequestPacket" -> readRequests(Reflect.get(packet, "Requests"))
            }
        } catch (_: Throwable) {
            // never let a read problem switch the module off (the manager disables a module that throws)
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        try {
            when (packet) {
                is InventoryContentPacket -> remember(Reflect.get(packet, "Contents") as? List<*>)
                is InventorySlotPacket -> remember(listOf(Reflect.get(packet, "Item")))
                else -> if (PacketNames.of(packet) == "CreativeContentPacket") remember(Reflect.get(packet, "Contents") as? List<*>)
            }
        } catch (_: Throwable) { }
        return false
    }

    override fun status(): List<String> {
        val lines = ArrayList<String>()
        if (!Inv.seen) lines += "Inventory not seen yet - open and close it once."
        else {
            val held = Inv.describe(Inv.held())
            lines += "Holding (slot ${Inv.heldSlot}): " + (if (held.isEmpty() || held == "minecraft:air") "nothing" else held.removePrefix("minecraft:"))
            if (held.isEmpty()) Inv.held()?.let { lines += "Unreadable: " + Reflect.dump(it) }
        }
        lines += "Switch on, then hold, move or use an item. Ids are also shown in the id pickers."
        lines += ItemSeen.recent().take(10).map { it.removePrefix("minecraft:") }
        return lines
    }
}
