package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.data.LevelEvent
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelEventPacket
import org.cloudburstmc.protocol.bedrock.packet.LevelSoundEventPacket
import org.cloudburstmc.protocol.bedrock.packet.RequestChunkRadiusPacket
import org.cloudburstmc.protocol.bedrock.packet.SpawnParticleEffectPacket

/**
 * One switch for a lighter game: drops particle spam and weather before your game ever draws it.
 * Local only (nothing is sent to the server). Gains depend on your phone; busy spawn areas benefit most.
 */
class FpsBoost : Module("FpsBoost", Category.PERF) {

    private val particles = setting(Setting.Bool("particles", true))
    private val levelParticles = setting(Setting.Bool("levelParticles", true))
    private val weather = setting(Setting.Bool("weather", true))
    // Fewer loaded chunks = more FPS, but ESP can only see loaded chunks (6 = nothing past ~96 blocks). 0 = leave your game's own render distance alone (default).
    // (Takes effect when the game asks for its render distance, i.e. on join or when you change the slider.)
    private val chunkRadius = setting(Setting.Int("chunkCap", 0, 0..32))
    // Footsteps, hits and block sounds from far away are inaudible but still cost the game a sound voice each.
    // Other modules (DigRadar, AnchorEsp...) still see them: only what is forwarded to your game is dropped. 0 = off.
    private val farSounds = setting(Setting.Int("farSoundRange", 32, 0..128))
    private val soundCull = setting(Setting.Bool("soundCull", true))
    private val particleCull = setting(Setting.Bool("particleCull", true))
    private var dropped = 0
    private var capped = 0
    private val noisy = setOf("STEP", "HIT", "BREAK", "PLACE", "LAND", "FALL", "BIG_FALL", "SMALL_FALL", "BREAK_BLOCK", "PLACE_BLOCK",
        "ATTACK_NODAMAGE", "ATTACK_STRONG", "HURT", "SWIM", "SPLASH", "ITEM_USE_ON", "ARMOR_EQUIP_GENERIC")

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is RequestChunkRadiusPacket && chunkRadius.value > 0 && packet.radius > chunkRadius.value) {
            // the relay forwards the game's original bytes, so send an edited copy and drop the original
            val copy = RequestChunkRadiusPacket()
            Reflect.copyBean(packet, copy)
            Hands.setNum(copy, "Radius", chunkRadius.value.toLong())
            Hands.setNum(copy, "MaxRadius", chunkRadius.value.toLong())
            context.sendToServer(copy)
            capped++
            return true
        }
        return false
    }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is SpawnParticleEffectPacket && particles.value && particleCull.value) { dropped++; return true }
        if (packet is LevelSoundEventPacket && soundCull.value && farSounds.value > 0 && PlayerState.hasPosition) {
            val n = (packet.sound as? Enum<*>)?.name
            if (n != null && n in noisy) {
                val p = packet.position
                if (PlayerState.dist(p.x.toDouble(), p.y.toDouble(), p.z.toDouble()) > farSounds.value) { dropped++; return true }
            }
        }
        if (packet is LevelEventPacket) {
            val name = (packet.type as? Enum<*>)?.name ?: return false
            if (weather.value && (packet.type == LevelEvent.START_RAINING || packet.type == LevelEvent.START_THUNDERSTORM)) {
                dropped++; return true
            }
            if (levelParticles.value && name.startsWith("PARTICLE_")) { dropped++; return true }
        }
        return false
    }

    override fun onEnable() {
        if (weather.value) {
            context.sendToClient(LevelEventPacket().apply { type = LevelEvent.STOP_RAINING })
            context.sendToClient(LevelEventPacket().apply { type = LevelEvent.STOP_THUNDERSTORM })
        }
    }

    override fun status(): List<String> = listOf(
        "Dropped $dropped effects/sounds this session.",
        "Particle packet culling: ${if (particleCull.value && particles.value) "on" else "off"}; distant sound culling: ${if (soundCull.value && farSounds.value > 0) "on" else "off"}.",
        if (chunkRadius.value > 0) "Render distance capped at ${chunkRadius.value} chunks (${capped}x). Rejoin to apply." else "Render distance cap is off.",
        "Also: in the app, Texture packs > install Smooth Blocks (or Flat Lite) and Clear Air. In Minecraft turn off Fancy Leaves and Smooth Lighting.",
        "Overlay: lower ESP > drawFps (30 is plenty) if the game stutters with many boxes."
    )
}
