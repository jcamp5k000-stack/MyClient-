package dev.myclient.core

import dev.myclient.core.modules.BlockNames
import dev.myclient.core.modules.PacketNames
import dev.myclient.core.modules.Reflect
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket
import org.cloudburstmc.protocol.bedrock.packet.MobEquipmentPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket

/**
 * Always-on copy of your inventory (slots 0-8 hotbar, 9-35 backpack) and offhand, built from what the server sends.
 * All packet fields are read by name through [Reflect], so a renamed field in a newer protocol build can't break the compile;
 * it just shows up as "inventory not seen" in the module status.
 *
 * Besides the items it keeps the "stack network id" of every slot (the server checks it when you move items) and keeps it
 * fresh from ItemStackResponse packets, which is how the server announces new ids after a move.
 */
object Inv {
    const val TOTEM = "minecraft:totem_of_undying"

    private val slots = arrayOfNulls<Any>(36)
    private val nets = IntArray(36)
    @Volatile var offhand: Any? = null
    @Volatile var offhandNet = 0
    @Volatile var offhandKnown = false
    @Volatile var seen = false
    @Volatile var heldSlot = 0
    /** When your own totem last popped (0 = never). The slot is cleared on our copy right away, so AutoTotem reacts without waiting for the server. */
    @Volatile var poppedAt = 0L

    /** Last full-content packets the server sent: used as templates when we have to re-sync your game's inventory view. */
    @Volatile private var mainTemplate: InventoryContentPacket? = null
    @Volatile private var offTemplate: InventoryContentPacket? = null

    private val air: Any? by lazy {
        runCatching { Class.forName("org.cloudburstmc.protocol.bedrock.data.inventory.ItemData").getField("AIR").get(null) }.getOrNull()
    }

    /** Item runtime id -> name, from the server's item list in StartGame (used when an item's own definition has no name). */
    private val itemNames = java.util.concurrent.ConcurrentHashMap<Int, String>()

    private val idRegex = Regex("[a-z0-9_.-]+:[a-z0-9_./-]+")

    fun idOf(item: Any?): String {
        if (item == null) return ""
        val def = Reflect.get(item, "Definition")
        if (def != null) {
            val id = (Reflect.get(def, "Identifier") as? String) ?: ""
            if (id.isNotEmpty()) return id
            val rt = (Reflect.get(def, "RuntimeId") as? Number)?.toInt()
            if (rt != null) itemNames[rt]?.let { return it }
            // the definition has no readable name: pull "namespace:name" out of its text form
            runCatching { idRegex.find(def.toString())?.value }.getOrNull()?.let { return it }
        }
        // no readable definition at all: last resort is the item's own text form (e.g. "ItemData(definition=...minecraft:stick...)")
        val txt = runCatching { item.toString() }.getOrNull() ?: return ""
        if (txt.contains("AIR") && !txt.contains(":")) return ""
        return idRegex.find(txt)?.value ?: ""
    }

    /**
     * Like [idOf], but an item the server never named still gets a label. Tries, in order: the name learned for its
     * runtime id, the name of the block it places (block items), and finally "item#123".
     */
    fun describe(item: Any?): String {
        val id = idOf(item)
        if (id.isNotEmpty()) return id
        if (item == null) return ""
        val def = Reflect.get(item, "Definition")
        val rt = (def?.let { Reflect.get(it, "RuntimeId") } as? Number)?.toInt()
        if (rt != null && rt != 0) itemNames[rt]?.let { return it }
        val brt = BlockNames.rid(Reflect.get(item, "BlockDefinition"))
        if (brt != null && brt != 0) BlockNames.nameOf(brt)?.let { return it }
        return if (rt == null || rt == 0) "" else "item#$rt"
    }

    /** Custom display name of an item (renamed or server-made items), colour codes removed; empty when it has none. */
    fun customName(item: Any?): String {
        if (item == null) return ""
        val tag = Reflect.get(item, "Tag") as? Map<*, *> ?: return ""
        val display = tag["display"] as? Map<*, *> ?: return ""
        val name = display["Name"] as? String ?: return ""
        return name.replace(Regex("\u00A7."), "").trim()
    }

    fun countOf(item: Any?): Int = if (item == null) 0 else (Reflect.get(item, "Count") as? Number)?.toInt() ?: 1

    /** Full text for a chat message: id, custom name and stack size, e.g. `minecraft:diamond_sword "Bob's blade" x1`. */
    fun label(item: Any?, withCount: Boolean = true): String {
        val id = describe(item)
        if (id.isEmpty()) return ""
        val sb = StringBuilder(id)
        val name = customName(item)
        if (name.isNotEmpty()) sb.append(" \"").append(name).append('"')
        if (withCount) { val c = countOf(item); if (c > 1) sb.append(" x").append(c) }
        return sb.toString()
    }

    /** The item in your hand right now (null until the server has sent your inventory). */
    fun held(): Any? = item(heldSlot)

    /** What is in your backpack, for module status lines ("Items: totem_of_undying, diamond_sword (+2 unnamed)"). */
    fun summary(): String {
        if (!seen) return "Inventory not seen yet (open and close it once)."
        val names = LinkedHashSet<String>()
        var unnamed = 0
        for (i in 0 until 36) {
            val it = slots[i] ?: continue
            val id = idOf(it)
            if (id == "minecraft:air") continue
            if (id.isEmpty()) {
                val rt = (Reflect.get(Reflect.get(it, "Definition") ?: continue, "RuntimeId") as? Number)?.toInt() ?: continue
                if (rt != 0) unnamed++
            } else names += id.removePrefix("minecraft:")
        }
        return "Items: " + names.take(8).joinToString(", ") + (if (names.size > 8) ", ..." else "") + (if (unnamed > 0) " (+$unnamed unnamed)" else "")
    }

    fun isEmpty(item: Any?): Boolean { val id = idOf(item); return id.isEmpty() || id == "minecraft:air" }

    fun item(slot: Int): Any? = if (slot in 0..35) slots[slot] else null

    /** Like [item] but never null: an empty/unknown slot gives the "air" item, so it is always safe to put in a packet. */
    fun itemOrAir(slot: Int): Any? = item(slot) ?: air

    fun airItem(): Any? = air

    fun netIdOf(slot: Int): Int = if (slot in 0..35) nets[slot] else 0

    /** First slot (hotbarOnly = 0..8) holding [id], or -1. */
    fun find(id: String, hotbarOnly: Boolean = false): Int {
        val max = if (hotbarOnly) 9 else 36
        for (i in 0 until max) if (idOf(slots[i]) == id) return i
        return -1
    }

    fun stackId(item: Any?): Int {
        if (item == null) return 0
        return (Reflect.get(item, "NetId") as? Number)?.toInt() ?: (Reflect.get(item, "StackNetworkId") as? Number)?.toInt() ?: 0
    }

    // ---------------------------------------------------------------- reading the server's packets

    private fun enumName(v: Any?): String? = (v as? Enum<*>)?.name

    /** Container kind of an inventory packet: by window id (0 = backpack, 119 = offhand) or by its container name. */
    private fun kindOf(p: Any): Int {   // 0 = main, 1 = offhand, -1 = something else (chest window etc.)
        val id = (Reflect.get(p, "ContainerId") as? Number)?.toInt()
        if (id == 0) return 0
        if (id == 119) return 1
        val data = Reflect.get(p, "ContainerNameData")
        return when (enumName(data?.let { Reflect.get(it, "Container") })) {
            "OFFHAND" -> 1
            "HOTBAR_AND_INVENTORY", "INVENTORY", "HOTBAR" -> 0
            else -> -1
        }
    }

    fun onClientBound(p: BedrockPacket) {
        when (p) {
            is StartGamePacket -> {
                itemNames.clear()
                learnNames(Reflect.get(p, "ItemDefinitions") as? List<*>)
                for (i in slots.indices) { slots[i] = null; nets[i] = 0 }
                offhand = null; offhandNet = 0; offhandKnown = false; seen = false
                cursor = null; moves.clear()
            }
            is InventoryContentPacket -> {
                val list = Reflect.get(p, "Contents") as? List<*> ?: return
                when (kindOf(p)) {
                    0 -> {
                        for (i in 0 until minOf(36, list.size)) { slots[i] = list[i]; nets[i] = stackId(list[i]) }
                        seen = true
                        mainTemplate = p
                    }
                    1 -> { offhand = list.firstOrNull(); offhandNet = stackId(offhand); offhandKnown = true; offTemplate = p }
                }
            }
            is InventorySlotPacket -> {
                val slot = (Reflect.get(p, "Slot") as? Number)?.toInt() ?: return
                val item = Reflect.get(p, "Item")
                when (kindOf(p)) {
                    0 -> if (slot in 0..35) { slots[slot] = item; nets[slot] = stackId(item); seen = true }
                    1 -> { offhand = item; offhandNet = stackId(item); offhandKnown = true }
                }
            }
            else -> when (PacketNames.of(p)) {
                "ItemStackResponsePacket" -> readResponse(p)
                "EntityEventPacket" -> selfPop(p)
                "ItemComponentPacket", "ItemRegistryPacket" ->
                    learnNames((Reflect.get(p, "Items") ?: Reflect.get(p, "Definitions") ?: Reflect.get(p, "ItemDefinitions")) as? List<*>)
                // the server can move your selected hotbar slot itself (login, death, plugins)
                "PlayerHotbarPacket" -> if ((Reflect.get(p, "ContainerId") as? Number)?.toInt() == 0 || Reflect.get(p, "ContainerId") == null)
                    (Reflect.get(p, "SelectedHotbarSlot") as? Number)?.toInt()?.let { if (it in 0..8) heldSlot = it }
            }
        }
    }

    /** A totem pop of yours: the totem is gone from the offhand (or from your hand if it was held there), but the server may not say so. */
    private fun selfPop(p: Any) {
        if ((Reflect.get(p, "Type") as? Enum<*>)?.name != "CONSUME_TOTEM") return
        if ((Reflect.get(p, "RuntimeEntityId") as? Number)?.toLong() != PlayerState.runtimeId) return
        poppedAt = System.currentTimeMillis()
        if (idOf(offhand).lowercase().contains("totem")) { offhand = air; offhandNet = 0; offhandKnown = true }
        else if (heldSlot in 0..35 && idOf(slots[heldSlot]).lowercase().contains("totem")) { slots[heldSlot] = air; nets[heldSlot] = 0 }
    }

    /** Remembers item names from a list of item definitions (called by the relay for every item list the server sends). */
    fun learnItemNames(list: List<*>?) = learnNames(list)

    private fun learnNames(list: List<*>?) {
        for (d in list ?: return) {
            if (d == null) continue
            val n = Reflect.get(d, "Identifier") as? String ?: continue
            val r = (Reflect.get(d, "RuntimeId") as? Number)?.toInt() ?: continue
            itemNames[r] = n
        }
    }

    // ---------------------------------------------------------------- following your own inventory moves
    // The server only answers "OK" to a move, it does not resend the items, so the move is replayed on our copy.

    @Volatile var cursor: Any? = null
    private class Ref(val kind: String, val slot: Int)
    private class Step(val swap: Boolean, val count: Int, val from: Ref, val to: Ref)
    private val moves = java.util.concurrent.ConcurrentHashMap<Int, List<Step>>()

    fun listOfAny(v: Any?): List<Any?> = when (v) {
        is Array<*> -> v.toList()
        is Iterable<*> -> v.toList()
        else -> emptyList()
    }

    private fun refOf(data: Any?): Ref? {
        if (data == null) return null
        val type = Reflect.get(data, "Container")
            ?: Reflect.get(data, "ContainerName")?.let { Reflect.get(it, "Container") }
        val slot = (Reflect.get(data, "Slot") as? Number)?.toInt() ?: return null
        return Ref((type as? Enum<*>)?.name ?: return null, slot)
    }

    private fun at(r: Ref): Any? = when (r.kind) {
        "HOTBAR", "INVENTORY", "HOTBAR_AND_INVENTORY" -> item(r.slot)
        "OFFHAND" -> offhand
        "CURSOR" -> cursor
        else -> null
    }

    private fun put(r: Ref, v: Any?) {
        when (r.kind) {
            "HOTBAR", "INVENTORY", "HOTBAR_AND_INVENTORY" -> if (r.slot in 0..35) slots[r.slot] = v
            "OFFHAND" -> offhand = v
            "CURSOR" -> cursor = v
        }
    }

    /** The item in the slot a move starts from (null when it is somewhere we don't track, e.g. a chest). */
    fun sourceItem(action: Any): Any? = refOf(Reflect.get(action, "Source"))?.let { at(it) }

    private fun readRequests(p: Any) {
        for (req in listOfAny(Reflect.get(p, "Requests"))) {
            if (req == null) continue
            val id = (Reflect.get(req, "RequestId") as? Number)?.toInt() ?: continue
            val steps = listOfAny(Reflect.get(req, "Actions")).mapNotNull { a ->
                if (a == null) return@mapNotNull null
                val from = refOf(Reflect.get(a, "Source")) ?: return@mapNotNull null
                val to = refOf(Reflect.get(a, "Destination")) ?: return@mapNotNull null
                Step(a.javaClass.simpleName.startsWith("Swap"), (Reflect.get(a, "Count") as? Number)?.toInt() ?: 0, from, to)
            }
            if (moves.size > 100) moves.clear()
            if (steps.isNotEmpty()) moves[id] = steps
        }
    }

    private fun replay(steps: List<Step>) {
        for (st in steps) {
            val src = at(st.from)
            if (st.swap) {
                val dst = at(st.to); put(st.to, src); put(st.from, dst)
            } else if (src != null) {
                put(st.to, src)
                val have = (Reflect.get(src, "Count") as? Number)?.toInt() ?: 0
                if (st.count >= have) put(st.from, air)
            }
        }
    }

    /** Successful item-stack responses carry the new stack ids of the slots they touched. */
    private fun readResponse(p: Any) {
        val entries = Reflect.get(p, "Entries") as? List<*> ?: return
        for (e in entries) {
            if (e == null) continue
            val steps = (Reflect.get(e, "RequestId") as? Number)?.toInt()?.let { moves.remove(it) }
            if (enumName(Reflect.get(e, "Result")) != "OK") continue
            steps?.let { replay(it) }
            for (c in (Reflect.get(e, "Containers") as? List<*>) ?: continue) {
                if (c == null) continue
                val kind = enumName(Reflect.get(c, "Container"))
                    ?: enumName(Reflect.get(Reflect.get(c, "ContainerName") ?: continue, "Container"))
                for (it in (Reflect.get(c, "Items") as? List<*>) ?: continue) {
                    if (it == null) continue
                    val slot = (Reflect.get(it, "Slot") as? Number)?.toInt() ?: continue
                    val net = (Reflect.get(it, "StackNetworkId") as? Number)?.toInt() ?: continue
                    when (kind) {
                        "OFFHAND" -> offhandNet = net
                        "HOTBAR", "INVENTORY", "HOTBAR_AND_INVENTORY" -> if (slot in 0..35) nets[slot] = net
                    }
                }
            }
        }
    }

    fun onServerBound(p: BedrockPacket) {
        if (PacketNames.of(p) == "ItemStackRequestPacket") readRequests(p)
        if (p is MobEquipmentPacket) (Reflect.get(p, "HotbarSlot") as? Number)?.let { heldSlot = it.toInt() }
    }

    // ---------------------------------------------------------------- keeping your game's own view in step

    /** Records that the item in [slot] now sits in the offhand and whatever was there went back into [slot]. */
    fun applyMoveToOffhand(slot: Int) {
        if (slot !in 0..35) return
        val moved = slots[slot]
        slots[slot] = offhand
        offhand = moved
    }

    /**
     * Your game didn't perform our inventory move itself, so its inventory screen would show the old state.
     * This re-sends the backpack and offhand contents (built from the last packets the server sent) to the game.
     */
    fun syncToClient(ctx: ClientContext) {
        mainTemplate?.let { t ->
            runCatching {
                val base = ArrayList<Any?>((Reflect.get(t, "Contents") as? List<*>) ?: emptyList<Any?>())
                for (i in 0 until minOf(36, base.size)) slots[i]?.let { base[i] = it }
                val c = InventoryContentPacket()
                Reflect.copyBean(t, c)
                Reflect.set(c, "Contents", base)
                ctx.sendToClient(c)
            }
        }
        offTemplate?.let { t ->
            runCatching {
                val c = InventoryContentPacket()
                Reflect.copyBean(t, c)
                Reflect.set(c, "Contents", arrayListOf(offhand ?: air))
                ctx.sendToClient(c)
            }
        }
    }
}
