package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Java-style toggle sprint: while you hold forward you are sprinting, no double-tap needed.
 * The server sees real sprint input, so anti-cheat treats it like normal sprinting.
 * Edits the shared movement copy built by the ModuleManager (so it combines cleanly with SilentAim / WTap).
 */
class Sprint : Module("Sprint", Category.PLAYER) {
    override val editsInput get() = true

    override fun editInput(packet: PlayerAuthInputPacket) {
        if (Freecam.isActive) return
        val d = packet.inputData
        if (!d.contains(PlayerAuthInputData.UP) || d.contains(PlayerAuthInputData.SPRINTING)) return
        d.add(PlayerAuthInputData.SPRINTING)
        d.add(PlayerAuthInputData.START_SPRINTING)
    }

    override fun status(): List<String> = listOf("Hold forward = sprinting. Does nothing while Freecam is on.")
}
