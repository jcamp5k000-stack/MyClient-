package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/** KillAura / TriggerBot / SilentAim ignore "players" that are not in the server's tab list (fake players, NPCs, bots). */
class AntiBot : Module("AntiBot", Category.COMBAT) {
    override fun onEnable() { Combat.antiBot = true }
    override fun onDisable() { Combat.antiBot = false }
    override fun status() = listOf(
        "${Combat.tab.size} names in the tab list; anyone else is ignored by the combat modules.",
        "If the tab list is empty nothing is filtered.",
    )
}

/** Holding jump jumps again the moment you land (no pause between jumps). */
class NoJumpDelay : Module("NoJumpDelay", Category.PLAYER) {
    override val editsInput get() = true
    override fun editInput(packet: PlayerAuthInputPacket) {
        if (Freecam.isActive) return
        val d = packet.inputData
        if (d.contains(PlayerAuthInputData.JUMP_DOWN)) d.add(PlayerAuthInputData.JUMPING)
    }
    override fun status() = listOf("Hold jump = a new jump every time you land.")
}
