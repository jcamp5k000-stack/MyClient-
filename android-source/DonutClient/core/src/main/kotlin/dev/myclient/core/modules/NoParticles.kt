package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.SpawnParticleEffectPacket

/** Drops server-spawned particle effects. Cleaner screen and better FPS on busy spawns. */
class NoParticles : Module("NoParticles", Category.PERF) {
    private var count = 0
    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is SpawnParticleEffectPacket) { count++; return true }
        return false
    }
    override fun status(): List<String> = listOf("Dropped $count particle effects.")
}
