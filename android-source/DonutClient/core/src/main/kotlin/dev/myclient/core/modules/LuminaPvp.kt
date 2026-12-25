/*
 * PvP modules adapted from Lumina Client (https://github.com/TheProjectLumina/LuminaClient),
 * (c) Project Lumina, licensed under GNU GPLv3. Rewritten for this project's module API
 * (packet hooks + Reflect helpers). Because this adapts GPLv3 code, builds of this project that are
 * distributed must also be offered under GPLv3 with source. Not compiled or tested in game.
 */
package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataMap
import org.cloudburstmc.protocol.bedrock.data.entity.EntityDataTypes
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityDataPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket

/**
 * Lumina "Hitbox": tells YOUR game that other players are wider / taller than they are, so your taps hit them more
 * easily. Only what your game is told changes; the server still uses real hitboxes (it may reject hits that are too far).
 * The size is re-sent every couple of seconds because the server keeps resetting it.
 */
class Hitbox : Module("Hitbox", Category.COMBAT) {
    private val width = setting(Setting.Float("width", 1.5f, 0.5f..8f))
    private val height = setting(Setting.Float("height", 1.5f, 0.5f..8f))
    private val friendsToo = setting(Setting.Bool("includeFriends", false))
    @Volatile private var last = 0L
    @Volatile private var sent = 0

    private fun push(id: Long, w: Float, h: Float) {
        val p = SetEntityDataPacket()
        Hands.setNum(p, "RuntimeEntityId", id)
        val md = (Reflect.get(p, "Metadata") as? EntityDataMap) ?: EntityDataMap().also { Reflect.set(p, "Metadata", it) }
        md.put(EntityDataTypes.WIDTH, w)
        md.put(EntityDataTypes.HEIGHT, h)
        context.sendToClient(p)
        sent++
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - last < 2000L) return false
        last = now
        for ((id, o) in PlayerState.others) {
            if (!Combat.valid(id, o) && !(friendsToo.value && id != PlayerState.runtimeId && o.name.isNotBlank())) continue
            push(id, width.value, height.value)
        }
        return false
    }

    override fun onDisable() {
        for ((id, o) in PlayerState.others) if (id != PlayerState.runtimeId && o.name.isNotBlank()) push(id, 0.6f, 1.8f)
    }

    override fun status(): List<String> = listOf(
        "Players look ${"%.1f".format(width.value)} x ${"%.1f".format(height.value)} to your game ($sent updates sent).",
        "Server-side hitboxes are unchanged, so far hits can still be refused."
    )
}

/**
 * Lumina "Criticals": a small hop on your side right after every hit, so the hit lands while you are falling.
 * Your game really jumps (it is pushed up), so you can see it. Works for your own hits and KillAura's.
 */
class Criticals : Module("Criticals", Category.COMBAT) {
    private val height = setting(Setting.Float("jumpHeight", 0.3f, 0.1f..0.5f))
    private val cooldownMs = setting(Setting.Int("cooldownMs", 450, 150..1500))
    @Volatile private var handled = 0L
    @Volatile private var lastHop = 0L
    @Volatile private var hops = 0
    @Volatile private var sample: Any? = null

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket || Freecam.isActive) return false
        sample = packet.position
        val la = Combat.lastAttack
        if (la == handled) return false
        handled = la
        val now = System.currentTimeMillis()
        if (now - la > 150L || now - lastHop < cooldownMs.value || PlayerState.runtimeId < 0) return false
        val s = sample ?: return false
        lastHop = now
        context.sendToClient(SetEntityMotionPacket().apply {
            runtimeEntityId = PlayerState.runtimeId
            Reflect.set(this, "Motion", Reflect.vec3(s, 0f, height.value, 0f))
        })
        hops++
        return false
    }

    override fun status(): List<String> = listOf("Hops after hits: $hops. You will see yourself bounce.")
}

/**
 * Lumina "AntiCrystal": the height the SERVER sees you at is lowered a little, so an end-crystal blast that goes off
 * above you is farther away from your server-side body. Your own screen stays where it is.
 * Edits the shared movement copy (like SilentAim), so it is registered before Freecam.
 */
class AntiCrystal : Module("AntiCrystal", Category.COMBAT) {
    override val editsInput get() = true
    private val drop = setting(Setting.Float("yOffset", 0.4f, 0.1f..1.6f))

    override fun editInput(packet: PlayerAuthInputPacket) {
        if (Freecam.isActive) return
        val pos = packet.position
        Reflect.set(packet, "Position", Reflect.vec3(pos, pos.x, pos.y - drop.value, pos.z))
    }

    override fun status(): List<String> = listOf(
        "The server sees you ${"%.1f".format(drop.value)} blocks lower. Anti-cheat can flag position mismatches; keep it small."
    )
}
