package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket

/**
 * Tells you when the server keeps pulling you back (rubber-banding): bad connection or the server's anti-cheat
 * disagreeing with where you are. Counts the server's position corrections. Local only.
 */
class RubberbandAlert : Module("RubberbandAlert", Category.PLAYER) {
    private val threshold = setting(Setting.Int("corrections", 4, 2..20))
    private val windowSec = setting(Setting.Int("windowSec", 5, 2..30))

    private val hits = ArrayList<Long>()
    @Volatile private var total = 0
    private var lastAlert = 0L

    override fun onClientBound(packet: BedrockPacket): Boolean {
        // matched by name so this still compiles if the library renames the class
        if (PacketNames.of(packet) != "CorrectPlayerMovePredictionPacket") return false
        val now = System.currentTimeMillis()
        total++
        synchronized(hits) {
            hits += now
            hits.removeAll { now - it > windowSec.value * 1000L }
            if (hits.size >= threshold.value && now - lastAlert > 4000) {
                lastAlert = now
                actionBar(context, "\u00a7cRubber-banding \u00a7f${hits.size}x in ${windowSec.value}s \u00a77(lag or anti-cheat)", 50)
            }
        }
        return false
    }

    override fun status(): List<String> = listOf("$total server corrections this session.")
}
