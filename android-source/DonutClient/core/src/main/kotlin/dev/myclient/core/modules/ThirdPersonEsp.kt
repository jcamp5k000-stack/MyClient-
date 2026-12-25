package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Module
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket

/**
 * Third Person X-Ray. Switch it on when you switch the game to third person: the camera then looks straight through hills,
 * floors and walls (everything is hidden except ores, storage, spawners and liquids) while you can still walk normally,
 * because the hidden blocks stay solid. The ESP is drawn from the third-person camera and your own body gets a box.
 * Local only: the server is never told. Switch it off (and back to first person) to get the real world back.
 *
 * The only options are which camera the game uses (Back / Front) and how far it is from your head - they have to match the
 * game so the boxes stick to the players.
 */
class ThirdPersonEsp : Module("ThirdPersonEsp", Category.RENDER), EspSource {

    private val mode = setting(Setting.Int("camera", 1, 1..2, listOf("Back", "Front")))   // same as the game's third-person view
    private val dist = setting(Setting.Float("distance", 4f, 1.5f..8f))                   // how far the game camera is from your head
    // What the camera hides: Terrain only keeps bases/tunnels/builds visible, All but ores hides everything except ores / storage / spawners / liquids.
    private val wallMode = setting(Setting.Int("wallMode", 1, 0..1, listOf("Terrain only", "All but ores")))
    // Flip on to resync the camera (abilities + hidden blocks) if it ever looks stuck; it switches itself back off.
    private val resetCamera = setting(Setting.Bool("resetCamera", false))

    init { inst = this }

    val backCamera: Boolean get() = mode.value == 1
    val distance: Double get() = dist.value.toDouble()
    /** Vertical shift of the drawn camera (blocks): not needed any more. */
    val camHeight: Double get() = 0.0

    companion object {
        @Volatile private var inst: ThirdPersonEsp? = null
        /** The module while it is switched on, else null. */
        fun active(): ThirdPersonEsp? = inst?.takeIf { it.enabled }
    }

    // mode 0 = invisible-but-solid blocks (glass if barrier is unknown); style comes from wallMode
    private fun sync() = SeeThrough.setThird(enabled, wallMode.value, 0)

    override fun onEnable() = sync()

    override fun onDisable() = SeeThrough.setThird(false, 1, 0)

    /** Runs on every movement packet so the see-through state can never fall out of step with the switch. */
    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket) {
            if (resetCamera.value) {                 // one-shot "reset camera" button: resync, then switch itself back off
                resetCamera.value = false
                if (enabled) sync()
            } else sync()
        }
        return false
    }

    override fun espTargets(): List<EspTarget> {
        if (!enabled || !PlayerState.hasPosition || Freecam.isActive) return emptyList()
        val x = PlayerState.x; val y = PlayerState.y; val z = PlayerState.z
        return listOf(EspTarget("You", 1, x - 0.3, y - 1.62, z - 0.3, x + 0.3, y + 0.18, z + 0.3))
    }

    override fun status(): List<String> {
        val l = ArrayList<String>()
        l += "Third Person X-Ray: ${if (enabled) "ON" else "OFF"}, distance ${"%.1f".format(dist.value)}, ${wallMode.labels[wallMode.value]}."
        l += "Switch on in third person: you see through walls and can still walk."
        l += if (BlockNames.size == 0) "Waiting for block ids - look around / move to new chunks. ${BlockNames.diag()}"
             else "${BlockNames.size} block ids known."
        l += "Hidden blocks use barrier, or glass when barrier is unknown. Install the Clear Glass pack to make that glass invisible."
        l += "If boxes drift off the players, change distance until they match."
        return l
    }
}
