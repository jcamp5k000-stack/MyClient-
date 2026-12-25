package dev.myclient.core.modules

import dev.myclient.core.Inv
import dev.myclient.core.PlayerState
import org.cloudburstmc.protocol.bedrock.packet.ItemStackRequestPacket
import org.cloudburstmc.protocol.bedrock.packet.MobEquipmentPacket

/**
 * Builds inventory packets by reflection (class and constructor shapes change between protocol builds, and this project
 * can't pin them). Every function returns null/false on a mismatch instead of throwing, and the module logs why.
 */
internal object Hands {
    private const val REQ = "org.cloudburstmc.protocol.bedrock.data.inventory.itemstack.request."
    private const val CST = "org.cloudburstmc.protocol.bedrock.data.inventory.ContainerSlotType"
    @Volatile private var nextId = -100001

    /** Request ids we issued ourselves (so the answers to them can be told apart from your game's own). */
    private val ownIds: MutableSet<Int> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    fun isOwn(id: Int) = id in ownIds

    class Move(val error: String?, val id: Int)

    private fun cstEnum(name: String): Any? = runCatching {
        Class.forName(CST).enumConstants.first { (it as Enum<*>).name == name }
    }.getOrNull()

    /** A number in whatever integer type the parameter wants (int, long, byte, short, boxed or not). */
    private fun num(t: Class<*>, v: Long, boxedNull: Boolean = false): Any? = when (t) {
        Integer.TYPE -> v.toInt()
        java.lang.Long.TYPE -> v
        java.lang.Short.TYPE -> v.toShort()
        java.lang.Byte.TYPE -> v.toByte()
        Integer::class.java -> if (boxedNull) null else v.toInt()
        java.lang.Long::class.java -> if (boxedNull) null else v
        java.lang.Short::class.java -> if (boxedNull) null else v.toShort()
        java.lang.Byte::class.java -> if (boxedNull) null else v.toByte()
        else -> null
    }

    private fun isNum(t: Class<*>) = num(t, 0) != null || t == Integer::class.java || t == java.lang.Long::class.java ||
        t == java.lang.Short::class.java || t == java.lang.Byte::class.java

    private fun build(cls: Class<*>, args: (Class<*>) -> Any?): Any? {
        for (k in cls.constructors.sortedByDescending { it.parameterCount }) {
            try { return k.newInstance(*k.parameterTypes.map(args).toTypedArray()) } catch (_: Throwable) {}
        }
        return null
    }

    private fun slotData(type: String, slot: Int, stackId: Int): Any? {
        val cst = cstEnum(type) ?: return null
        val ints = ArrayDeque(listOf(slot.toLong(), stackId.toLong()))
        return build(Class.forName(REQ + "ItemStackRequestSlotData")) { t ->
            when {
                t.name == CST -> cst
                isNum(t) -> num(t, ints.removeFirstOrNull() ?: 0L)
                t.simpleName == "FullContainerName" -> build(t) { u ->
                    when {
                        u.name == CST -> cst
                        isNum(u) -> num(u, 0L, boxedNull = true)     // dynamic id: none
                        else -> null
                    }
                }
                else -> null
            }
        }
    }

    private fun typeOf(slot: Int) = if (slot < 9) "HOTBAR" else "INVENTORY"

    /**
     * Moves the item in backpack/hotbar [slot] into the offhand (place when empty, swap when not).
     * [zeroNet] sends 0 as the stack ids instead of the tracked ones (some servers only accept one of the two).
     */
    fun toOffhand(slot: Int, swap: Boolean, zeroNet: Boolean = false): Move {
        try {
            val src = slotData(typeOf(slot), slot, if (zeroNet) 0 else Inv.netIdOf(slot)) ?: return Move("slot data", 0)
            val dst = slotData("OFFHAND", 1, if (zeroNet) 0 else Inv.offhandNet) ?: return Move("offhand slot data", 0)
            val slotCls = "ItemStackRequestSlotData"
            val action = (if (swap) {
                val q = ArrayDeque(listOf(src, dst))
                build(Class.forName(REQ + "action.SwapAction")) { t -> if (t.simpleName == slotCls) q.removeFirstOrNull() else null }
            } else {
                val q = ArrayDeque(listOf(src, dst))
                build(Class.forName(REQ + "action.PlaceAction")) { t ->
                    if (isNum(t)) num(t, 1L) else if (t.simpleName == slotCls) q.removeFirstOrNull() else null
                }
            }) ?: return Move("action", 0)
            val base = Class.forName(REQ + "action.ItemStackRequestAction")
            var firstList = true
            val id = nextId
            nextId -= 2
            val request = build(Class.forName(REQ + "ItemStackRequest")) { t ->
                when {
                    isNum(t) -> num(t, id.toLong())
                    t.isArray && firstList -> { firstList = false; java.lang.reflect.Array.newInstance(base, 1).also { java.lang.reflect.Array.set(it, 0, action) } }
                    t.isArray -> java.lang.reflect.Array.newInstance(t.componentType, 0)
                    List::class.java.isAssignableFrom(t) && firstList -> { firstList = false; arrayListOf(action) }
                    List::class.java.isAssignableFrom(t) -> arrayListOf<Any?>()
                    else -> null
                }
            } ?: return Move("request", 0)
            val pkt = ItemStackRequestPacket()
            @Suppress("UNCHECKED_CAST")
            val list = Reflect.get(pkt, "Requests") as? MutableList<Any?> ?: return Move("requests list", 0)
            list.add(request)
            ownIds += id
            if (ownIds.size > 200) ownIds.clear()
            Sender.send(pkt)
            return Move(null, id)
        } catch (t: Throwable) {
            return Move(t.javaClass.simpleName, 0)
        }
    }

    /** Puts hotbar [slot] in your hand (server side). */
    fun select(slot: Int): Boolean {
        val p = MobEquipmentPacket()
        val ok = setNum(p, "RuntimeEntityId", PlayerState.runtimeId) &&
            Reflect.set(p, "Item", Inv.itemOrAir(slot)) &&
            setNum(p, "InventorySlot", slot.toLong()) && setNum(p, "HotbarSlot", slot.toLong()) && setNum(p, "ContainerId", 0L)
        if (ok) Sender.send(p)
        return ok
    }

    /** Sets a number property whatever its Java type (int, long, byte...). */
    fun setNum(target: Any, prop: String, v: Long): Boolean {
        val m = target.javaClass.methods.firstOrNull { it.name == "set$prop" && it.parameterCount == 1 } ?: return false
        val value = num(m.parameterTypes[0], v) ?: return false
        return try { m.invoke(target, value); true } catch (_: Throwable) { false }
    }

    /** Reads a whole-number property (int/long/short/byte), or null. */
    fun getNum(target: Any, prop: String): Long? = (Reflect.get(target, prop) as? Number)?.toLong()

    /** Copies every property that has a getter on [from] and a setter on [to] (the two may be different classes). */
    fun copyProps(from: Any, to: Any) {
        for (m in to.javaClass.methods) {
            if (!m.name.startsWith("set") || m.parameterCount != 1) continue
            val base = m.name.substring(3)
            val g = runCatching { from.javaClass.getMethod("get$base") }.getOrNull()
                ?: runCatching { from.javaClass.getMethod("is$base") }.getOrNull() ?: continue
            val v = try { g.invoke(from) } catch (_: Throwable) { continue }
            val pt = m.parameterTypes[0]
            val arg: Any? = when {
                v == null -> if (pt.isPrimitive) continue else null
                pt.isInstance(v) -> v
                v is Number -> num(pt, v.toLong()) ?: continue
                v is Boolean && pt == java.lang.Boolean.TYPE -> v
                else -> continue
            }
            try { m.invoke(to, arg) } catch (_: Throwable) {}
        }
    }

    /** The enum constant called [name] of the type [target]'s setter for [prop] takes, or null. */
    fun enumFor(target: Any, prop: String, name: String): Any? {
        val m = target.javaClass.methods.firstOrNull { it.name == "set$prop" && it.parameterCount == 1 } ?: return null
        return m.parameterTypes[0].enumConstants?.firstOrNull { (it as Enum<*>).name == name }
    }

    fun vec3i(sample: Any, x: Int, y: Int, z: Int): Any? = runCatching {
        val c = sample.javaClass
        val i = Integer.TYPE
        try { c.getMethod("from", i, i, i).invoke(null, x, y, z) } catch (_: Throwable) { c.getConstructor(i, i, i).newInstance(x, y, z) }
    }.getOrNull()

    /** Set by the module that owns the context (sending needs it). */
    object Sender {
        @Volatile var ctx: dev.myclient.core.ClientContext? = null
        fun send(p: org.cloudburstmc.protocol.bedrock.packet.BedrockPacket) { ctx?.sendToServer(p) }
    }
}
