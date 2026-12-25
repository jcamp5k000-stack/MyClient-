package dev.myclient.core.modules.donut

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Warns when the same player keeps staying close to you while you travel (someone tailing you to your base).
 * Standing next to somebody does not count: you must have moved `moved` blocks since they first showed up.
 */
class FollowDetector : Module("FollowDetector", Category.DONUT) {
    override val alwaysListen get() = true

    private val radius = setting(Setting.Int("radius", 48, 16..128))
    private val seconds = setting(Setting.Int("seconds", 20, 5..120))
    private val moved = setting(Setting.Int("moved", 60, 20..400))

    private class Track(val name: String, val since: Long, val startX: Double, val startZ: Double) {
        var lastNear = since
        var warnedAt = 0L
    }

    private val tracks = HashMap<String, Track>()
    private var lastTick = 0L
    private var lastWarn: String = ""

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket || !enabled) return false
        val now = System.currentTimeMillis()
        if (now - lastTick < 500) return false
        lastTick = now
        for (o in PlayerState.others.values) {
            if (o.name.isEmpty() || o.name == "?") continue
            if (PlayerState.dist(o.x, o.y, o.z) > radius.value) continue
            val t = tracks.getOrPut(o.name) { Track(o.name, now, PlayerState.x, PlayerState.z) }
            t.lastNear = now
            val travelled = PlayerState.flatDist(t.startX, t.startZ)
            if (enabled && now - t.since >= seconds.value * 1000L && travelled >= moved.value && now - t.warnedAt > 60_000L) {
                t.warnedAt = now
                lastWarn = "${t.name} (${mmss((now - t.since) / 1000)})"
                actionBar(context, "\u00a7c${t.name} \u00a7ffollowed you for ${mmss((now - t.since) / 1000)} and ${travelled.toInt()} blocks", 100)
            }
        }
        // forget people who have been gone for a while
        tracks.entries.removeIf { now - it.value.lastNear > 15_000L }
        return false
    }

    override fun status(): List<String> {
        val near = tracks.values.sortedBy { it.since }
        val lines = ArrayList<String>()
        if (lastWarn.isNotEmpty()) lines += "Last warning: $lastWarn"
        if (near.isEmpty()) lines += "Nobody close right now."
        else near.take(6).forEach { lines += "${it.name}  near for ${mmss((System.currentTimeMillis() - it.since) / 1000)}" }
        return lines
    }
}
