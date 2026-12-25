package dev.myclient.core.modules

import dev.myclient.core.*
import org.cloudburstmc.protocol.bedrock.packet.*

/**
 * Moves a totem into your offhand whenever it is empty.
 *
 * DonutSMP uses its own item ids, so this no longer needs the exact vanilla name: by default ANY item whose id contains
 * "totem" counts (type the exact id into `totemId` if yours is called something else, e.g. `.set AutoTotem totemId donut:totem`).
 * The move is only counted once the server answers OK; if it refuses, the other way of writing the request is tried.
 * The status lines list what the module sees in your inventory so a wrong id is easy to spot.
 */
class AutoTotem : Module("AutoTotem", Category.COMBAT) {
    private val delayMs = setting(Setting.Int("moveDelayMs", 40, 0..2000))
    private val totemId = setting(Setting.Text("totemId", "", pick = 1))        // empty = any id containing "totem"

    private var last = 0L
    private var info = "Waiting."
    @Volatile private var zero = false          // which flavour of the request the server accepts
    @Volatile private var pendId = 0
    @Volatile private var pendSlot = -1
    @Volatile private var pendAt = 0L
    @Volatile private var done = 0
    @Volatile private var refused = 0
    @Volatile private var fails = 0             // refusals / timeouts in a row; after a few, wait a bit so the server is not spammed
    @Volatile private var coolUntil = 0L

    private fun isTotem(item: Any?): Boolean {
        val id = Inv.idOf(item).lowercase()
        if (id.isEmpty()) return false
        val want = totemId.value.trim().lowercase()
        return if (want.isEmpty()) id.contains("totem")
        else id == want || id == "minecraft:" + want.removePrefix("minecraft:")
    }

    private fun findTotem(): Int {
        for (i in 0..35) if (isTotem(Inv.item(i))) return i
        return -1
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (PacketNames.of(packet) != "ItemStackResponsePacket" || pendId == 0) return false
        val entries = Reflect.get(packet, "Entries") as? List<*> ?: return false
        for (e in entries) {
            if (e == null) continue
            val id = (Reflect.get(e, "RequestId") as? Number)?.toInt() ?: continue
            if (id != pendId) continue
            val ok = (Reflect.get(e, "Result") as? Enum<*>)?.name == "OK"
            val slot = pendSlot
            pendId = 0; pendSlot = -1
            if (ok) {
                done++; fails = 0
                info = "Totem moved from slot $slot."
                Inv.applyMoveToOffhand(slot)
                Inv.syncToClient(context)
            } else {
                refused++; fails++
                zero = !zero
                last = 0L                                   // try the other style on the very next tick
                if (fails >= 6) { coolUntil = System.currentTimeMillis() + 2000L; fails = 0 }
                info = "Server refused the move; trying the other request style."
            }
        }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (!enabled || packet !is PlayerAuthInputPacket || Freecam.isActive) return false
        val now = System.currentTimeMillis()
        if (now < coolUntil) return false
        if (pendId != 0) {                                   // an answer is still expected; give up after 0.6 s
            if (now - pendAt < 600L) return false
            pendId = 0; pendSlot = -1; zero = !zero; last = 0L; fails++
            if (fails >= 6) { coolUntil = now + 2000L; fails = 0 }
            info = "No answer from the server; trying the other request style."
        }
        // right after a pop there is no delay at all: this is the moment that matters
        val justPopped = now - Inv.poppedAt < 3000L
        if (!justPopped && now - last < delayMs.value) return false
        if (!Inv.seen) { info = "Inventory not seen yet (open and close it once)."; return false }
        if (isTotem(Inv.offhand)) return false
        if (!Inv.isEmpty(Inv.offhand)) { info = "Offhand holds another item."; return false }
        val slot = findTotem()
        if (slot < 0) { info = "No totem found. " + Inv.summary(); return false }
        last = now
        Hands.Sender.ctx = context
        val move = Hands.toOffhand(slot, false, zero)
        if (move.error != null) { info = "Could not build the move: ${move.error}"; return false }
        pendId = move.id; pendSlot = slot; pendAt = now
        info = "Move sent from slot $slot, waiting for the server..."
        return false
    }

    override fun status() = listOf(info, "Moved $done, refused $refused.", Inv.summary())
}
