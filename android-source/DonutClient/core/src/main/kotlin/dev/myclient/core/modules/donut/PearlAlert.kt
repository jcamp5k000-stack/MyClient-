package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.AddEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket

/**
 * Tells you when somebody throws an ender pearl near you (or another throwable you list), with an arrow to where it came from.
 * Local only: it reads the "entity appeared" packets the server already sent.
 */
class PearlAlert : Module("PearlAlert", Category.DONUT) {

    private val range = setting(Setting.Int("range", 80, 10..200))
    private val things = setting(Setting.Text("things", "ender_pearl", pick = 2))        // e.g.  ender_pearl, wind_charge, splash_potion
    private val ignoreOwn = setting(Setting.Bool("ignoreOwn", true))           // your own throw starts right at you
    private var seen = 0
    private var lastAt = 0L
    private var lastText = ""

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is AddEntityPacket) return false
        val id = (packet.identifier ?: return false).removePrefix("minecraft:")
        val wanted = things.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        if (wanted.none { id == it }) return false
        val p = packet.position
        val dist = PlayerState.dist(p.x.toDouble(), p.y.toDouble(), p.z.toDouble())
        if (ignoreOwn.value && dist < 4.0) return false
        if (dist > range.value) return false
        seen++
        val now = System.currentTimeMillis()
        if (now - lastAt < 700) return false
        lastAt = now
        val arrow = arrowTo(PlayerState.x, PlayerState.z, PlayerState.yaw, p.x.toDouble(), p.z.toDouble())
        lastText = "${id.replace('_', ' ')} ${dist.toInt()}m"
        actionBar(context, "\u00a7b${id.replace('_', ' ').replaceFirstChar { it.uppercase() }} \u00a7f$arrow ${dist.toInt()}m", 50)
        return false
    }

    override fun status(): List<String> =
        listOf("Seen $seen this session.", if (lastText.isEmpty()) "Nothing thrown near you yet." else "Last: $lastText",
            "Add more with: .set PearlAlert things ender_pearl, wind_charge")
}
