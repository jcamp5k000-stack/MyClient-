package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Stops AFK kicks: when you have not touched the controls for a while, the server is shown a tiny head turn
 * (or a jump) for one tick. Your own screen does not change. Does nothing while you are moving or in Freecam.
 */
class AntiAfk : Module("AntiAfk", Category.PLAYER) {
    override val editsInput get() = true

    private val interval = setting(Setting.Int("intervalSec", 25, 5..120))
    private val mode = setting(Setting.Int("mode", 0, 0..1, listOf("Look", "Jump")))
    @Volatile private var next = 0L
    @Volatile private var nudges = 0
    private var sign = 1f

    override fun onEnable() { next = System.currentTimeMillis() + interval.value * 1000L }

    override fun editInput(packet: PlayerAuthInputPacket) {
        if (Freecam.isActive) return
        val now = System.currentTimeMillis()
        val d = packet.inputData
        val busy = d.contains(PlayerAuthInputData.UP) || d.contains(PlayerAuthInputData.DOWN) ||
            d.contains(PlayerAuthInputData.LEFT) || d.contains(PlayerAuthInputData.RIGHT) || d.contains(PlayerAuthInputData.JUMPING)
        if (busy) { next = now + interval.value * 1000L; return }      // you are playing: nothing to do
        if (now < next) return
        next = now + interval.value * 1000L
        nudges++
        if (mode.value == 1) {
            d.add(PlayerAuthInputData.JUMPING)
            d.add(PlayerAuthInputData.JUMP_DOWN)
        } else {
            val r = packet.rotation
            sign = -sign
            Reflect.set(packet, "Rotation", Reflect.vec3(r, r.x, r.y + 3f * sign, r.z + 3f * sign))
        }
    }

    override fun status() = listOf("Nudges sent: $nudges (every ${interval.value}s while you are idle).")
}
