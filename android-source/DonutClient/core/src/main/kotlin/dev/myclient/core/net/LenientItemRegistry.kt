package dev.myclient.core.net

import dev.myclient.core.modules.Reflect
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition
import org.cloudburstmc.protocol.bedrock.definition.DefinitionRegistry
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy
import java.util.concurrent.ConcurrentHashMap

/**
 * Item definitions of the current connection, shared by the game side and the server side of the relay.
 *
 * Two problems with the plain registry the relay used before:
 *  1. Every item list packet REPLACED the registry. Servers that send custom items (Geyser / DonutSMP) send a second list
 *     with only those items, which wiped every vanilla item: holding a stick then gave "cannot read this item".
 *     Here every list is MERGED into the same map.
 *  2. An item id that is not in the list made the item come out with no definition at all (null). Here such an id gets a
 *     stand-in definition that carries just the number, so the item can still be shown as `item#123` and is named properly
 *     as soon as its name is learned.
 *
 * Call [clear] when a new login starts.
 */
object LenientItemRegistry : DefinitionRegistry<ItemDefinition> {
    private val known = ConcurrentHashMap<Int, ItemDefinition>()
    private val stand = ConcurrentHashMap<Int, ItemDefinition>()
    @Volatile private var proxyFailed = false

    val size: Int get() = known.size

    fun clear() {
        known.clear()
        stand.clear()
    }

    /** Adds (or replaces) definitions by runtime id. Returns how many were added. */
    fun add(list: Collection<ItemDefinition>): Int {
        var n = 0
        for (d in list) {
            val rid = (Reflect.get(d, "RuntimeId") as? Number)?.toInt() ?: continue
            known[rid] = d
            stand.remove(rid)
            n++
        }
        return n
    }

    override fun getDefinition(runtimeId: Int): ItemDefinition? {
        known[runtimeId]?.let { return it }
        stand[runtimeId]?.let { return it }
        val made = standIn(runtimeId) ?: return null
        if (stand.size > 5000) stand.clear()
        stand[runtimeId] = made
        return made
    }

    override fun isRegistered(definition: ItemDefinition?) = definition != null

    private fun defaultFor(t: Class<*>): Any? = when (t) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        else -> null
    }

    /** A definition with only a number (empty name), built with a dynamic proxy so it does not depend on the library's exact method names. */
    private fun standIn(rid: Int): ItemDefinition? {
        if (proxyFailed) return null
        return try {
            Proxy.newProxyInstance(
                ItemDefinition::class.java.classLoader,
                arrayOf<Class<*>>(ItemDefinition::class.java),
                InvocationHandler { proxy, method, args ->
                    when (method.name) {
                        "getIdentifier", "identifier" -> ""
                        "getRuntimeId", "runtimeId" -> rid
                        "isComponentBased", "componentBased" -> false
                        "hashCode" -> rid
                        "equals" -> proxy === args?.firstOrNull()
                        "toString" -> "UnknownItem($rid)"
                        else -> defaultFor(method.returnType)
                    }
                },
            ) as ItemDefinition
        } catch (_: Throwable) {
            proxyFailed = true
            null
        }
    }
}
