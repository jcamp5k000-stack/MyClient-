package dev.myclient.core.modules

import dev.myclient.core.Inv
import org.cloudburstmc.protocol.bedrock.data.definitions.BlockDefinition
import org.cloudburstmc.protocol.bedrock.data.inventory.transaction.InventoryTransactionType
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryContentPacket
import org.cloudburstmc.protocol.bedrock.packet.InventorySlotPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.MobEquipmentPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateBlockPacket

/**
 * Block runtime ids by block name, learned from the server itself.
 *
 * DonutSMP numbers its blocks (0, 1, 2...) instead of hashing them, so there is no id table that could be shipped in the
 * app. The server's own item lists name every block item and carry its block id: the creative-item list (sent on join,
 * it holds every block), your inventory and any item slot update. [learnAll] reads those lists, so BlockEsp, AnchorEsp,
 * X-ray, Freecam's see-through and third person all know every block id of the server without typing anything.
 * Ids typed into FindBlockId ([setManual]) are still honoured and win over learned ones.
 */
internal object BlockNames {
    private val lock = Any()
    private val defs = java.util.concurrent.ConcurrentHashMap<String, Any>()   // name -> block definition object
    @Volatile private var learned: Map<String, Int> = emptyMap()
    @Volatile private var manual: Map<String, Int> = emptyMap()
    @Volatile private var ids: Map<String, Int> = emptyMap()      // learned + manual (manual wins)
    @Volatile private var idSet: Set<Int> = emptySet()
    @Volatile private var byId: Map<Int, String> = emptyMap()      // block id -> name (reverse of [ids])

    /** Called whenever new ids were learned or typed in. */
    val onLearned: MutableList<() -> Unit> = java.util.concurrent.CopyOnWriteArrayList()

    /** Goes up on every change, so modules know to rebuild. */
    @Volatile var version = 0
        private set

    // diagnostics, shown in the status of BlockEsp / Xray / ThirdPersonEsp so a failure can be told apart
    @Volatile var examined = 0          // item entries looked at
    @Volatile var withBlockId = 0       // ...of which carried a block id
    @Volatile var placedLearned = 0     // names learned by placing a block (fallback)
    @Volatile var creativeSize = -1     // entries in the server's creative list (-1 = never seen)

    fun diag(): String =
        "Item entries seen $examined, with a block id $withBlockId" +
            (if (creativeSize >= 0) ", creative list $creativeSize entries" else ", no creative list seen") +
            (if (placedLearned > 0) ", learned by placing $placedLearned" else "") + "."

    /** A new connection: forget what the old server told us (typed ids stay). */
    fun reset() {
        examined = 0; withBlockId = 0; placedLearned = 0; creativeSize = -1
        defs.clear()
        synchronized(lock) {
            if (learned.isEmpty()) return
            learned = emptyMap()
            merge()
            version++
        }
    }

    fun idOf(name: String): Int? = ids[name]
    /** The server's own definition object for a block, needed to put that block in a packet we build. */
    fun defOf(name: String): Any? = defs[name]
    /** The name this block id was learned for (e.g. to name a block item the server sent without an item name). */
    fun nameOf(rid: Int): String? = byId[rid]
    val size: Int get() = ids.size
    fun allIds(): Set<Int> = idSet
    fun names(): Set<String> = ids.keys

    private fun merge() {
        val m = HashMap<String, Int>(learned)
        m.putAll(manual)
        ids = m
        idSet = m.values.toHashSet()
        val rev = HashMap<Int, String>()
        for ((k, v) in m) rev.putIfAbsent(v, k)
        byId = rev
    }

    private fun fire() { for (cb in onLearned) try { cb() } catch (_: Throwable) { } }

    /** Reads "diamond_ore=123, tnt=45" (commas, semicolons or new lines). */
    fun setManual(text: String) {
        val m = HashMap<String, Int>()
        for (part in text.split(',', ';', '\n')) {
            val name = part.substringBefore('=', "").trim().lowercase()
            val id = part.substringAfter('=', "").trim().toIntOrNull() ?: continue
            if (name.isNotEmpty()) m[if (':' in name) name else "minecraft:$name"] = id
        }
        synchronized(lock) {
            if (m == manual) return
            manual = m
            merge()
            version++
        }
        fire()
    }

    /**
     * Learns block ids from a list of items (the server's creative list, your inventory...). Each block item carries its
     * block definition; the item's identifier is the block's name. Returns how many names were new.
     * The first id seen for a name wins (a later stack of the same block with another state must not replace it), and an
     * id that would end up shared by many names is a placeholder, not a real block id, so it is ignored.
     */
    fun learnAll(list: List<*>?): Int {
        if (list == null || list.isEmpty()) return 0
        var add: HashMap<String, Int>? = null
        val air = AirId.get()
        for (e in list) {
            if (e == null) continue
            // newer protocol builds wrap each creative entry; older ones list the items directly
            val item = if (Reflect.get(e, "Definition") != null || Reflect.get(e, "BlockDefinition") != null) e else (Reflect.get(e, "Item") ?: e)
            val name = Inv.idOf(item)
            if (name.isEmpty() || name == "minecraft:air") continue
            examined++
            Reflect.get(item, "BlockDefinition")?.let { d -> if ((rid(d) ?: 0) != 0) defs.putIfAbsent(name, d) }
            if (learned.containsKey(name) || add?.containsKey(name) == true) continue
            val rid = rid(Reflect.get(item, "BlockDefinition")) ?: continue
            withBlockId++
            if (rid == 0 || rid == BlockHash.AIR || rid == air) continue
            (add ?: HashMap<String, Int>().also { add = it })[name] = rid
        }
        val fresh = add ?: return 0
        synchronized(lock) {
            val m = HashMap<String, Int>(learned)
            val uses = HashMap<Int, Int>()
            for (v in m.values) uses.merge(v, 1) { a, b -> a + b }
            var n = 0
            for ((k, v) in fresh) {
                if ((uses[v] ?: 0) >= 3) continue          // same id for 3+ names: a placeholder
                m[k] = v; uses.merge(v, 1) { a, b -> a + b }; n++
            }
            if (n == 0) return 0
            learned = m
            merge()
            version++
        }
        fire()
        return fresh.size
    }

    /** Runtime id of a block definition (the library's own accessor first, a by-name read as a fallback). */
    fun rid(def: Any?): Int? = when (def) {
        null -> null
        is BlockDefinition -> def.getRuntimeId()
        else -> (Reflect.get(def, "RuntimeId") as? Number)?.toInt()
    }

    /** The block id inside one item (a block item holds it), or the id learned for [name]. */
    fun findIn(item: Any?, name: String): Int? {
        if (item != null && Inv.idOf(item) == name) {
            val r = rid(Reflect.get(item, "BlockDefinition"))
            if (r != null && r != 0) learnAll(listOf(item))
        }
        return idOf(name)
    }

    // ---------------------------------------------------------------- always-on learning (called by ModuleManager for EVERY packet)

    private class Pend(val x: Int, val y: Int, val z: Int, val name: String, val at: Long)
    @Volatile private var pend: Pend? = null

    private fun num(o: Any?, prop: String): Int? =
        o?.let { (Reflect.get(it, prop) as? Number)?.toInt() }

    /** Learns one name directly (used when you place a block and the server confirms which block appeared). */
    fun learnOne(name: String, rid: Int): Boolean {
        synchronized(lock) {
            if (learned.containsKey(name)) return false
            var uses = 0
            for (v in learned.values) if (v == rid) uses++
            if (uses >= 3) return false
            val m = HashMap<String, Int>(learned)
            m[name] = rid
            learned = m
            merge()
            version++
            placedLearned++
        }
        fire()
        return true
    }

    fun onClientBound(p: BedrockPacket) {
        when (p) {
            is StartGamePacket -> { reset(); pend = null }
            is InventoryContentPacket -> learnAll(Reflect.get(p, "Contents") as? List<*>)
            is InventorySlotPacket -> learnAll(listOf(Reflect.get(p, "Item")))
            is UpdateBlockPacket -> confirmPlaced(p)
            else -> when (PacketNames.of(p)) {
                "CreativeContentPacket" -> {
                    val list = Reflect.get(p, "Contents") as? List<*>
                    creativeSize = list?.size ?: 0
                    learnAll(list)
                }
                "AddItemEntityPacket" -> learnAll(listOf(Reflect.get(p, "ItemInHand") ?: Reflect.get(p, "Item")))
            }
        }
    }

    fun onServerBound(p: BedrockPacket) {
        when (p) {
            is MobEquipmentPacket -> learnAll(listOf(Reflect.get(p, "Item")))
            is InventoryTransactionPacket -> {
                val item = Reflect.get(p, "ItemInHand")
                if (item != null) learnAll(listOf(item))
                if (p.transactionType != InventoryTransactionType.ITEM_USE || p.actionType != 0) return
                val name = Inv.idOf(item)
                if (name.isEmpty() || name == "minecraft:air" || idOf(name) != null) return
                val pos = Reflect.get(p, "BlockPosition") ?: return
                val x = num(pos, "X") ?: return
                val y = num(pos, "Y") ?: return
                val z = num(pos, "Z") ?: return
                val face = num(p, "BlockFace") ?: return
                val dx = when (face) { 4 -> -1; 5 -> 1; else -> 0 }
                val dy = when (face) { 0 -> -1; 1 -> 1; else -> 0 }
                val dz = when (face) { 2 -> -1; 3 -> 1; else -> 0 }
                pend = Pend(x + dx, y + dy, z + dz, name, System.currentTimeMillis())
            }
            else -> {}
        }
    }

    /** The block you just tried to place showed up: the id the server used for it belongs to the item's name. */
    private fun confirmPlaced(p: UpdateBlockPacket) {
        val pd = pend ?: return
        if (System.currentTimeMillis() - pd.at > 3000L) { pend = null; return }
        if ((num(p, "DataLayer") ?: 0) != 0) return
        val pos = Reflect.get(p, "BlockPosition") ?: return
        if (num(pos, "X") != pd.x || num(pos, "Y") != pd.y || num(pos, "Z") != pd.z) return
        val rid = rid(Reflect.get(p, "Definition")) ?: return
        val air = AirId.get() ?: return                 // numbered ids and air not known yet: can't tell a placement from an undo
        pend = null
        if (rid == 0 || rid == air || rid == BlockHash.AIR) return
        learnOne(pd.name, rid)
    }
}
