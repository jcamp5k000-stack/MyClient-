package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.AddPlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket

/** Remembers every player who came near you: who, how long ago and where. Open the card to read it. */
class PlayerLog : Module("PlayerLog", Category.DONUT) {
    override val alwaysListen get() = true

    private val keep = setting(Setting.Int("keep", 15, 5..50))
    private class Seen(val name: String, val at: Long, val x: Int, val y: Int, val z: Int)
    private val log = ArrayList<Seen>()

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is AddPlayerPacket) return false
        val name = packet.username ?: return false
        val p = packet.position
        val now = System.currentTimeMillis()
        synchronized(log) {
            // the same player re-loading within a minute is one sighting
            if (log.any { it.name == name && now - it.at < 60_000 }) return false
            log.add(0, Seen(name, now, p.x.toInt(), p.y.toInt(), p.z.toInt()))
            while (log.size > keep.value) log.removeAt(log.size - 1)
        }
        return false
    }

    override fun status(): List<String> {
        val now = System.currentTimeMillis()
        synchronized(log) {
            if (log.isEmpty()) return listOf("Nobody seen yet.")
            return log.map { "${it.name}  ${mmss((now - it.at) / 1000)} ago  (${it.x}, ${it.y}, ${it.z})" }
        }
    }
}
