package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket

/** Tells you in chat when you take damage and who was closest to you at that moment. Information only. */
class DamageLog : Module("DamageLog", Category.COMBAT) {

    private val range = setting(Setting.Int("range", 10, 3..30))     // a player this close counts as "the one who hit you"
    private val chat = setting(Setting.Bool("chat", true))

    private val tally = LinkedHashMap<String, Int>()
    @Volatile private var taken = 0
    @Volatile private var last = 0L

    override fun onClientBound(packet: BedrockPacket): Boolean {
        val e = hurtEvent(packet) ?: return false
        if (e.runtimeEntityId != PlayerState.runtimeId) return false
        val now = System.currentTimeMillis()
        if (now - last < 300) return false                          // one line per hit burst
        last = now
        taken++
        val who = nearestPlayer(range.value.toDouble())
        val text = if (who != null) {
            synchronized(tally) { tally[who.name] = (tally[who.name] ?: 0) + 1 }
            "Hit by ${who.name} (${PlayerState.dist(who.x, who.y, who.z).toInt()}m away)"
        } else "You took damage (nobody close)"
        if (chat.value) context.sendToClient(clientMessage(text))
        return false
    }

    override fun onDisable() { synchronized(tally) { tally.clear() }; taken = 0 }

    override fun status(): List<String> {
        val top = synchronized(tally) { tally.entries.sortedByDescending { it.value }.take(3).joinToString { "${it.key} x${it.value}" } }
        return listOf("Hits taken: $taken", if (top.isEmpty()) "No attackers logged yet." else "Most hits from: $top")
    }
}
