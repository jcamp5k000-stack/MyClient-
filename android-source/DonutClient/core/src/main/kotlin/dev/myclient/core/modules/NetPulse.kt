package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.ModuleManager
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.actionBar
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Connection health meter. Counts how many packets the server sends per second and how long the longest
 * silent gap was. When the server goes quiet for more than `gapMs` it tells you (lag spike / rubber-band
 * warning) so you know a fight or a TPA is not your fault. Local only.
 *
 * Also a lag finder: while it is switched on it measures how long the client itself needs per packet and
 * which modules use the most time (see the lines in its card). If "client time" is high, switch off the
 * modules listed there.
 */
class NetPulse(private val manager: ModuleManager) : Module("NetPulse", Category.PERF) {
    override val alwaysListen get() = true

    private val gapMs = setting(Setting.Int("gapMs", 1200, 300..5000))
    private val showAlways = setting(Setting.Bool("showAlways", false))

    @Volatile private var count = 0
    @Volatile private var lastPacket = 0L
    @Volatile private var pps = 0
    @Volatile private var worstGap = 0L
    @Volatile private var worstAt = 0L
    private var windowStart = 0L
    private var lastShown = 0L

    override fun onEnable() { manager.resetProfile(); manager.profiling = true }
    override fun onDisable() { manager.profiling = false }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        val now = System.currentTimeMillis()
        val gap = if (lastPacket == 0L) 0L else now - lastPacket
        lastPacket = now
        count++
        if (gap > worstGap || now - worstAt > 60_000L) { worstGap = gap; worstAt = now }
        if (enabled && gap >= gapMs.value) {
            actionBar(context, "\u00a7eLag spike \u00a7f${"%.1f".format(gap / 1000.0)}s \u00a77(server went quiet)", 40)
        }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (windowStart == 0L) windowStart = now
        if (now - windowStart >= 1000L) {
            pps = (count * 1000L / (now - windowStart)).toInt()
            count = 0; windowStart = now
            if (enabled && showAlways.value && now - lastShown > 1000L) {
                lastShown = now
                actionBar(context, "\u00a77net \u00a7f$pps pkt/s \u00a77worst gap ${worstGap}ms \u00a77client ${"%.2f".format(manager.avgUs / 1000.0)}ms", 25)
            }
        }
        return false
    }

    override fun status(): List<String> {
        val lines = ArrayList<String>()
        lines += "$pps packets/s from the server"
        lines += "Worst silent gap (last minute): $worstGap ms"
        lines += "Client time per packet: ${"%.2f".format(manager.avgUs / 1000.0)} ms avg, ${manager.worstUs / 1000.0} ms worst"
        val busy = manager.busiest(3)
        if (busy.isNotEmpty()) lines += "Busiest: " + busy.joinToString(", ")
        return lines
    }
}
