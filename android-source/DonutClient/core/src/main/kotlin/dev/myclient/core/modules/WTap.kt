package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Sprint reset ("W-tap"): right after every hit the server is told you stopped sprinting for a tick or two and then
 * started again. A fresh sprint hit knocks the target back further, so you keep the combo going without letting go of W.
 * Works for your own hits and KillAura's. Register it AFTER Sprint.
 */
class WTap : Module("WTap", Category.COMBAT) {
    override val editsInput get() = true

    private val ticks = setting(Setting.Int("releaseTicks", 1, 1..4))
    private val chance = setting(Setting.Int("chance", 100, 1..100))
    private val rng = java.util.Random()
    @Volatile private var handled = 0L
    @Volatile private var releaseLeft = 0
    @Volatile private var restart = false
    @Volatile private var count = 0

    override fun editInput(packet: PlayerAuthInputPacket) {
        if (Freecam.isActive) return
        val d = packet.inputData
        val la = Combat.lastAttack
        if (la != handled) {
            handled = la
            if (System.currentTimeMillis() - la < 200L && rng.nextInt(100) < chance.value) { releaseLeft = ticks.value; count++ }
        }
        if (releaseLeft > 0) {
            releaseLeft--
            if (d.contains(PlayerAuthInputData.SPRINTING)) {
                d.remove(PlayerAuthInputData.SPRINTING)
                d.remove(PlayerAuthInputData.START_SPRINTING)
                d.add(PlayerAuthInputData.STOP_SPRINTING)
                restart = true
            }
        } else if (restart) {
            restart = false
            if (d.contains(PlayerAuthInputData.SPRINTING)) d.add(PlayerAuthInputData.START_SPRINTING)
        }
    }

    override fun status(): List<String> = listOf("Sprint resets sent: $count")
}
