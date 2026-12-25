package dev.myclient.core.modules

import dev.myclient.core.*
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/** Shows your phone's time above the hotbar. */
class Clock : Module("Clock", Category.PLAYER) {
    private val h24 = setting(Setting.Bool("24hour", false))
    private var last = 0L

    override fun onServerBound(packet: BedrockPacket): Boolean {
        val now = System.currentTimeMillis()
        if (!enabled || packet !is PlayerAuthInputPacket || now - last < 1000) return false
        last = now
        val pattern = if (h24.value) "HH:mm" else "h:mm a"
        actionBar(context, java.text.SimpleDateFormat(pattern, java.util.Locale.US).format(java.util.Date(now)), 25)
        return false
    }
}

/** Reminds you to take a break every so often. */
class BreakReminder : Module("BreakReminder", Category.PLAYER) {
    private val minutes = setting(Setting.Int("minutes", 60, 10..180))
    private var since = 0L

    override fun onEnable() { since = System.currentTimeMillis() }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        val now = System.currentTimeMillis()
        if (!enabled || packet !is PlayerAuthInputPacket || now - since < minutes.value * 60_000L) return false
        since = now
        actionBar(context, "You've played ${minutes.value} min. Time for a short break?", 100)
        return false
    }
}
