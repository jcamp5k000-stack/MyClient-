package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.AddPlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket
import kotlin.math.sqrt

/**
 * Shows a big on-screen title when a player comes into view range (base-defence / AFK safety).
 * Optionally only for names you list. Purely local: the server is never told.
 */
class PlayerAlert : Module("PlayerAlert", Category.CHAT) {

    override val alwaysListen get() = true

    private val watch = setting(Setting.Text("onlyNames", ""))
    private val cooldownSec = setting(Setting.Int("cooldownSec", 10, 1..120))

    private val last = HashMap<String, Long>()
    @Volatile private var px = 0.0
    @Volatile private var py = 0.0
    @Volatile private var pz = 0.0

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket) {
            val p = packet.position
            px = p.x.toDouble(); py = p.y.toDouble(); pz = p.z.toDouble()
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (!enabled || packet !is AddPlayerPacket) return false
        val name = packet.username ?: return false
        val names = watch.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (names.isNotEmpty() && name.lowercase() !in names) return false
        val now = System.currentTimeMillis()
        synchronized(last) {
            if (now - (last[name] ?: 0L) < cooldownSec.value * 1000L) return false
            last[name] = now
        }
        val p = packet.position
        val dx = p.x - px; val dy = p.y - py; val dz = p.z - pz
        val dist = sqrt(dx * dx + dy * dy + dz * dz).toInt()
        context.sendToClient(SetTitlePacket().apply {
            type = SetTitlePacket.Type.ACTIONBAR
            setText("\u00a7c$name \u00a77is ${dist}m away")
            fadeInTime = 0; stayTime = 60; fadeOutTime = 10
            xuid = ""; platformOnlineId = ""
        })
        return false
    }

    override fun status(): List<String> = listOf("Leave onlyNames empty to alert on every player.")
}
