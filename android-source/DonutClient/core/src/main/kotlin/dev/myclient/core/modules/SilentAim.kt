package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Turns the head the SERVER sees toward the nearest player in front of you. Your own screen does not move (this client
 * only rewrites what is sent to the server), so it helps hits land on servers that check where you face and costs
 * nothing visually. With `onlyWhileHitting` it only acts for a moment after you (or KillAura) attacked.
 */
class SilentAim : Module("SilentAim", Category.COMBAT) {
    override val editsInput get() = true

    private val range = setting(Setting.Float("range", 4.5f, 1f..8f))
    private val fov = setting(Setting.Int("fov", 90, 10..360))
    private val strength = setting(Setting.Int("strength", 100, 5..100))        // % of the turn done per tick (lower = smoother)
    private val vertical = setting(Setting.Bool("vertical", true))
    private val onlyWhileHitting = setting(Setting.Bool("onlyWhileHitting", true))
    @Volatile private var locked = ""

    override fun editInput(packet: PlayerAuthInputPacket) {
        if (Freecam.isActive || !PlayerState.hasPosition) return
        if (onlyWhileHitting.value && System.currentTimeMillis() - Combat.lastAttack > 350L) { locked = ""; return }

        val pos = packet.position
        val rot = packet.rotation
        val px = pos.x.toDouble(); val py = pos.y.toDouble(); val pz = pos.z.toDouble()
        val curYaw = rot.y.toDouble(); val curPitch = rot.x.toDouble()

        var best: PlayerState.Other? = null
        var bestTurn = Double.MAX_VALUE
        for ((id, o) in PlayerState.others) {
            if (!Combat.valid(id, o)) continue
            val dx = o.x - px; val dy = o.y - py; val dz = o.z - pz
            if (sqrt(dx * dx + dy * dy + dz * dz) > range.value) continue
            val turn = abs(Combat.yawDiff(curYaw, px, pz, o.x, o.z))
            if (fov.value < 360 && turn > fov.value / 2.0) continue
            if (turn < bestTurn) { best = o; bestTurn = turn }
        }
        val t = best ?: run { locked = ""; return }
        locked = t.name

        val k = strength.value / 100.0
        val newYaw = curYaw + Combat.yawDiff(curYaw, px, pz, t.x, t.z) * k
        var newPitch = curPitch
        if (vertical.value) {
            val hd = sqrt((t.x - px) * (t.x - px) + (t.z - pz) * (t.z - pz)).coerceAtLeast(0.01)
            val wantPitch = -Math.toDegrees(atan2((t.y - 0.5) - py, hd))      // aim at the chest, not the eyes
            newPitch = curPitch + (wantPitch - curPitch) * k
        }
        Reflect.set(packet, "Rotation", Reflect.vec3(rot, newPitch.toFloat(), newYaw.toFloat(), newYaw.toFloat()))
    }

    override fun status(): List<String> = listOf(
        if (locked.isEmpty()) "No target." else "Facing $locked (server side only).",
        "Your screen does not turn. Anti-cheat can see unnatural head snaps; lower `strength` for smoother turns.",
    )
}
