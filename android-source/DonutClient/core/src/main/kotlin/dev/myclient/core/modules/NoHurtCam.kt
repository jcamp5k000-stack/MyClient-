package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.EntityEventPacket

/** Removes the screen shake / red flash when you get hit, and the big totem animation. Your screen only. */
class NoHurtCam : Module("NoHurtCam", Category.RENDER) {
    private val hurt = setting(Setting.Bool("hurtShake", true))
    private val totem = setting(Setting.Bool("totemAnimation", true))
    @Volatile private var blocked = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is EntityEventPacket || packet.runtimeEntityId != PlayerState.runtimeId) return false
        val name = (packet.type as? Enum<*>)?.name ?: return false
        if ((hurt.value && name == "HURT") || (totem.value && name.contains("TOTEM"))) { blocked++; return true }
        return false
    }

    override fun status(): List<String> = listOf("Blocked $blocked effects.")
}
