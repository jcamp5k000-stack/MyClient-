package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.AnimatePacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import java.util.concurrent.ConcurrentHashMap

/**
 * Counts your kills and deaths. A player counts as your kill when they die within a few seconds of you hitting them.
 * Local only: it reads what the server already sent.
 */
class KillCounter : Module("KillCounter", Category.COMBAT) {

    private val window = setting(Setting.Int("windowSec", 6, 2..20))   // death this soon after your hit = your kill
    private val announce = setting(Setting.Bool("announce", true))

    private class Hit(val at: Long, val name: String)
    private val hits = ConcurrentHashMap<Long, Hit>()                  // by runtime entity id
    @Volatile private var lastSwing = 0L
    @Volatile private var kills = 0
    @Volatile private var deaths = 0

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is AnimatePacket && packet.action == AnimatePacket.Action.SWING_ARM) lastSwing = System.currentTimeMillis()
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        val now = System.currentTimeMillis()
        hurtEvent(packet)?.let { e ->
            val other = PlayerState.others[e.runtimeEntityId]
            if (other != null && now - lastSwing <= 500) hits[e.runtimeEntityId] = Hit(now, other.name)
        }
        deathEvent(packet)?.let { e ->
            if (e.runtimeEntityId == PlayerState.runtimeId) {
                deaths++
            } else {
                val h = hits.remove(e.runtimeEntityId)
                if (h != null && now - h.at <= window.value * 1000L) {
                    kills++
                    if (announce.value) context.sendToClient(clientMessage("Kill: ${h.name}  (total $kills)"))
                }
            }
        }
        if (hits.size > 64) hits.entries.removeIf { now - it.value.at > 30_000L }
        return false
    }

    override fun onDisable() { hits.clear() }

    override fun status(): List<String> = listOf(
        "Kills: $kills   Deaths: $deaths",
        "K/D: " + if (deaths == 0) "$kills" else "%.2f".format(kills.toFloat() / deaths),
    )
}
