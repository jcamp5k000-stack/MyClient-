package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import kotlin.math.cos
import kotlin.math.sin

/**
 * Draws boxes on top of the game (the Android overlay does the drawing; this module tracks where you
 * are looking). Turn StorageFinder / PlayerTracker data into boxes. Match [fov] to your in-game FOV.
 */
class Esp : Module("ESP", Category.RENDER) {

    override val alwaysListen get() = true

    private val fovSetting = setting(Setting.Int("fov", 70, 30..110))
    private val maxRangeSetting = setting(Setting.Int("maxRange", 400, 32..512))   // hide any box farther than this
    private val fillSetting = setting(Setting.Bool("fill", true))
    private val smoothSetting = setting(Setting.Int("smoothing", 40, 0..90))
    private val debugSetting = setting(Setting.Bool("debugText", false))
    private val tracersSetting = setting(Setting.Bool("tracers", false))             // lines to players / mobs / drops (entities)
    // Lines to storage, spawners, shulkers, anchors and your custom blocks. Its own switch (it no longer needs "tracers" on) and a new
    // name, so an old saved "off" from the broken version is not carried over.
    private val blockTracersSetting = setting(Setting.Bool("blockTracers", false))
    private val tracerFromSetting = setting(Setting.Int("tracerFrom", 1, 0..2, listOf("Crosshair", "Bottom", "Top")))   // where the lines start
    private val tracerWidthSetting = setting(Setting.Int("tracerWidth", 2, 1..6))                                     // line thickness
    private val tracerMaxSetting = setting(Setting.Int("tracerMax", 12, 1..100))                                      // only the nearest N block tracers (a big base is not a wall of lines)
    private val fillOpacitySetting = setting(Setting.Int("fillOpacity", 30, 0..100)) // how strong the coloured sides are
    private val playersSetting = setting(Setting.Bool("players", true))
    private val drawFpsSetting = setting(Setting.Int("drawFps", 24, 15..120))   // overlay redraw rate; lower = lighter on the phone
    private val boxStyleSetting = setting(Setting.Int("boxStyle", 0, 0..2))      // 0 / 2 = 3D boxes (Meteor look), 1 = flat 2D boxes
    private val glowSetting = setting(Setting.Bool("glow", false))               // soft outer glow around boxes (auto-off with 30+ boxes)
    private val distanceSetting = setting(Setting.Bool("distance", true))       // distance in the name tag
    private val fadeSetting = setting(Setting.Bool("distanceFade", false))      // far boxes get fainter (off = every box stays fully visible, best underground)
    private val verticalSetting = setting(Setting.Bool("heightHint", true))     // "\u25BC12" in the tag = 12 blocks below you, so you know which way to dig
    private val labelMaxSetting = setting(Setting.Int("maxLabels", 16, 4..60))  // only the nearest name tags are written, so a big base never turns into a wall of text

    val maxRange: Int get() = maxRangeSetting.value
    val fill: Boolean get() = fillSetting.value
    val smooth: Int get() = smoothSetting.value
    val debug: Boolean get() = debugSetting.value
    val showTracers: Boolean get() = tracersSetting.value
    val blockTracers: Boolean get() = blockTracersSetting.value
    val tracerFrom: Int get() = tracerFromSetting.value
    val tracerWidth: Int get() = tracerWidthSetting.value
    val tracerMax: Int get() = tracerMaxSetting.value
    val fillOpacity: Int get() = fillOpacitySetting.value
    val fov: Double get() = fovSetting.value.toDouble()
    val showPlayers: Boolean get() = playersSetting.value
    val drawFps: Int get() = drawFpsSetting.value
    val boxStyle: Int get() = boxStyleSetting.value
    val glow: Boolean get() = glowSetting.value
    val distance: Boolean get() = distanceSetting.value
    val distanceFade: Boolean get() = fadeSetting.value
    val heightHint: Boolean get() = verticalSetting.value
    val maxLabels: Int get() = labelMaxSetting.value

    @Volatile var hasCam = false
    @Volatile var camX = 0.0
    @Volatile var camY = 0.0
    @Volatile var camZ = 0.0
    @Volatile var camYaw = 0.0
    @Volatile var camPitch = 0.0

    override fun onServerBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is PlayerAuthInputPacket -> {
                val p = packet.position
                val r = packet.rotation
                set(p.x.toDouble(), p.y.toDouble(), p.z.toDouble(), r.y.toDouble(), r.x.toDouble())
            }
            is MovePlayerPacket -> {
                val p = packet.position
                val r = packet.rotation
                set(p.x.toDouble(), p.y.toDouble(), p.z.toDouble(), r.y.toDouble(), r.x.toDouble())
            }
            else -> {}
        }
        return false
    }

    private fun set(x: Double, y: Double, z: Double, yaw: Double, pitch: Double) {
        val tp = if (Freecam.isActive) null else ThirdPersonEsp.active()   // the free camera is its own view
        if (tp == null) {
            camX = x; camY = y; camZ = z; camYaw = yaw; camPitch = pitch
        } else {
            // third person: the game camera floats [distance] blocks behind (or in front of) your eyes, so the boxes must be drawn from there
            val yr = Math.toRadians(yaw); val pr = Math.toRadians(pitch)
            val fx = -sin(yr) * cos(pr); val fy = -sin(pr); val fz = cos(yr) * cos(pr)   // where you look
            val s = if (tp.backCamera) -tp.distance else tp.distance
            camX = x + fx * s; camY = y + fy * s + tp.camHeight; camZ = z + fz * s
            camYaw = if (tp.backCamera) yaw else yaw + 180.0
            camPitch = if (tp.backCamera) pitch else -pitch
        }
        hasCam = true
    }

    override fun status(): List<String> =
        if (hasCam) listOf("Camera: %.0f %.0f %.0f".format(camX, camY, camZ), "Set fov to match Minecraft's FOV slider.")
        else listOf("Waiting for your position - join a server and move.")
}
