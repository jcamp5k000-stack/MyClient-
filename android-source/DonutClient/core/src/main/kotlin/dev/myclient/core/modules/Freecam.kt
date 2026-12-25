package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.Module
import dev.myclient.core.Setting
import org.cloudburstmc.protocol.bedrock.data.Ability
import org.cloudburstmc.protocol.bedrock.data.AbilityLayer
import org.cloudburstmc.protocol.bedrock.data.command.CommandPermission
import org.cloudburstmc.protocol.bedrock.data.PlayerPermission
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.InventoryTransactionPacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityDeltaPacket
import org.cloudburstmc.protocol.bedrock.packet.MovePlayerPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.SetEntityMotionPacket
import org.cloudburstmc.protocol.bedrock.packet.SetPlayerGameTypePacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateAbilitiesPacket

/**
 * Fly your camera around while your real character stays frozen where it is.
 *
 * How (v4.2):
 *  - your game is switched to spectator + no-clip locally (the server is never told);
 *  - every movement packet your game sends is replaced by a copy that says "standing still at the frozen spot":
 *    same position, no walking input, no velocity, no clicks. (Before v4.2 the walking input was still sent, so a
 *    server that simulates movement walked your body into the wall, noticed the mismatch and yanked the camera back
 *    - that was the glitch at walls.)
 *  - while the camera is free, every server message that would move YOU (position corrections, teleport-back,
 *    velocity pushes) is blocked; a real teleport or a dimension change switches Freecam off by itself.
 *  - switching off puts your game back on the frozen spot and restores your real game mode.
 *
 * Register this module LAST so ESP / Waypoints still see your real camera position.
 */
class Freecam : Module("Freecam", Category.RENDER) {

    override val alwaysListen get() = true
    override val persistEnabled get() = false

    /** While the camera is free, X-ray is switched on for it (the X-ray module's own switch is not changed). */
    private val seeThrough = setting(Setting.Bool("seeThrough", true))
    /** What the camera hides when see-through is on: 0 = natural terrain only (bases, tunnels, builds stay visible), 1 = everything except ores / storage. */
    private val seeThroughStyle = setting(Setting.Int("seeThroughStyle", 0, 0..1, listOf("Terrain only", "All but ores")))
    // Camera speed. NOTE: Bedrock ties the field of view to the fly speed ability, so anything above vanilla creative (0.05) makes the
    // view zoom the moment Freecam switches on. 0.05 = no zoom. New name on purpose: an old saved "flySpeed" of 0.15 would bring the zoom back.
    private val flySpeed = setting(Setting.Float("cameraBoost", 0f, 0f..1f))   // 0 = the game's own fly speed (no zoom); above 0 = faster camera, may change the FOV
    /** The server also sees your head standing still (otherwise other players watch you look around). */
    private val lockRotation = setting(Setting.Bool("lockRotation", true))
    /** Hits, placing and using items are blocked while the camera is free (they would come from a spot you are not at). */
    private val blockActions = setting(Setting.Bool("blockActions", true))

    companion object {
        /** True while the camera is detached from your body (other modules must not act from the frozen body). */
        @Volatile var isActive = false
            private set
    }

    @Volatile private var runtimeId = 0L
    @Volatile private var uniqueId = 0L
    @Volatile private var haveId = false
    @Volatile private var anchor: PlayerAuthInputPacket? = null   // last packet from the REAL you
    @Volatile private var active = false
    @Volatile private var releaseAt = 0L                          // keep rewriting briefly after switching off
    // The server's own base ability layer (flags + walk/fly speed). Freecam reuses it so the game's speed values - and with them the
    // field of view - never change; hardcoded speeds made the view zoom in hard and stay zoomed.
    @Volatile private var srcSet: Set<Ability>? = null
    @Volatile private var srcValues: Set<Ability>? = null
    @Volatile private var srcWalk = 0.1f
    @Volatile private var srcFly = 0.05f
    @Volatile private var origMode = 0                            // game mode to restore (0 = survival)

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket -> {
                runtimeId = packet.runtimeEntityId
                uniqueId = packet.uniqueEntityId
                haveId = true
                active = false
                isActive = false
                releaseAt = 0L
                SeeThrough.setFreecam(false)
                anchor = null
                (Reflect.get(packet, "PlayerGameType") as? Enum<*>)?.let { origMode = it.ordinal }
                if (enabled) setEnabled(false)
            }
            is ChangeDimensionPacket -> if (active) abort("Freecam off (dimension changed)")
            is UpdateAbilitiesPacket -> {
                remember(packet)                                  // the real values, so Freecam can give back exactly what the game had
                if (active) return true                           // don't let the server switch noclip off again
            }
            is SetPlayerGameTypePacket -> {
                origMode = packet.gamemode
                if (active) return true   // stay in spectator until Freecam is switched off
            }
            is MovePlayerPacket -> if (active && isMine(packet)) {
                val kind = packet.mode?.name ?: ""
                if (kind == "TELEPORT" || kind == "RESET") {
                    abort("Freecam off (the server teleported you)")   // a real teleport: let it through
                    return false
                }
                return true   // a position correction would yank the camera back to your body
            }
            is MoveEntityAbsolutePacket -> if (active && isMine(packet)) return true
            is MoveEntityDeltaPacket -> if (active && isMine(packet)) return true
            is SetEntityMotionPacket -> if (active && isMine(packet)) return true
            else -> {
                // "you moved wrong, go back here": looked up by name so a renamed class in a new protocol build can't break compilation
                if ((active || System.currentTimeMillis() < releaseAt) && PacketNames.of(packet) == "CorrectPlayerMovePredictionPacket") return true
            }
        }
        return false
    }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet is PlayerAuthInputPacket) {
            val now = System.currentTimeMillis()
            val rewriting = active || now < releaseAt
            if (!rewriting) {
                anchor = packet
                if (enabled) start(packet)   // enabled before we had a position
                return false
            }
            val a = anchor ?: return false
            // The relay forwards the ORIGINAL bytes of a packet, so editing it in place changes nothing.
            // Send an edited copy instead and drop the original.
            val copy = PlayerAuthInputPacket()
            Reflect.copyBean(packet, copy)
            freeze(copy, a)
            context.sendToServer(copy)
            return true
        }
        if (active && blockActions.value && packet is InventoryTransactionPacket) return true
        if (active && packet is MovePlayerPacket) return true
        return false
    }

    /** Turns [copy] into "your body, standing perfectly still at the frozen spot". */
    private fun freeze(copy: PlayerAuthInputPacket, a: PlayerAuthInputPacket) {
        copy.position = a.position                 // the server keeps seeing you at the frozen spot
        if (lockRotation.value) copy.rotation = a.rotation
        copy.inputData.clear()                     // ...no jumping, sneaking, sprinting or clicking
        // ...and no walking input or velocity either. A server that simulates movement from these would
        // walk your body into the wall and then correct your camera ("glitching" at walls).
        for (name in ZERO_VECTORS) {
            val cur = Reflect.get(copy, name) ?: continue
            val zero = zeroOf(cur) ?: continue
            Reflect.set(copy, name, zero)
        }
        if (lockRotation.value) {
            for (name in COPY_FROM_ANCHOR) {
                val v = Reflect.get(a, name) ?: continue
                Reflect.set(copy, name, v)
            }
        }
    }

    private val ZERO_VECTORS = listOf("Delta", "Motion", "AnalogueMoveVector", "RawMoveVector", "VrGazeDirection")
    private val COPY_FROM_ANCHOR = listOf("InteractRotation", "CameraOrientation")

    /** A zero vector of the same class as [sample] (2 or 3 floats), built by reflection so any protocol build works. */
    private fun zeroOf(sample: Any): Any? {
        val cls = sample.javaClass
        val f = java.lang.Float.TYPE
        try { return cls.getMethod("from", f, f, f).invoke(null, 0f, 0f, 0f) } catch (_: Throwable) { }
        try { return cls.getMethod("from", f, f).invoke(null, 0f, 0f) } catch (_: Throwable) { }
        return null
    }

    private fun isMine(packet: BedrockPacket): Boolean =
        haveId && (Reflect.get(packet, "RuntimeEntityId") as? Long) == runtimeId

    override fun onEnable() {
        val a = anchor
        if (a != null && haveId) start(a)
        else context.log("Freecam: waiting for your position - join a server and move once.")
    }

    override fun onDisable() {
        if (!active) return
        active = false
        isActive = false
        SeeThrough.setFreecam(false)
        releaseAt = System.currentTimeMillis() + 600
        sendMode(origMode)
        sendAbilities(false)
        anchor?.let { teleportBack(it) }
        context.sendToClient(clientMessage("Freecam off"))
    }

    /** Ends Freecam without moving you back (the server or a dimension change already moved you). */
    private fun abort(message: String) {
        active = false
        isActive = false
        releaseAt = 0L
        SeeThrough.setFreecam(false)
        sendMode(origMode)
        sendAbilities(false)
        context.sendToClient(clientMessage(message))
        setEnabled(false)   // onDisable returns at once because active is already false
    }

    private fun start(at: PlayerAuthInputPacket) {
        if (active) return
        anchor = at
        active = true
        isActive = true
        SeeThrough.freecamStyle = seeThroughStyle.value
        if (seeThrough.value) SeeThrough.setFreecam(true)
        // Always use local Creative mode. Spectator mode can trigger Bedrock's abrupt camera/FOV zoom on touch clients.
        sendMode(1)
        sendAbilities(true) // newer game versions only let you through blocks when "no clip" is granted
        context.sendToClient(clientMessage("Freecam on - your body is frozen here"))
    }

    /** Looks abilities up by name so a renamed enum constant in a newer protocol build can't break compilation. */
    private fun abilities(vararg names: String): Set<Ability> =
        names.mapNotNull { n -> runCatching { Ability.valueOf(n) }.getOrNull() }.toSet()

    /**
     * Local only: grants (or removes) no-clip + flying for your game.
     * The layer lists EVERY ability (like a real server does) - a partial layer left flying undefined, which is why
     * the camera used to just drop through the ground. A spectator layer is sent too, for newer clients.
     */
    private fun remember(p: UpdateAbilitiesPacket) {
        val l = p.abilityLayers.firstOrNull { it.layerType == AbilityLayer.Type.BASE } ?: return
        srcSet = HashSet(l.abilitiesSet)
        srcValues = HashSet(l.abilityValues)
        srcWalk = l.walkSpeed
        srcFly = l.flySpeed
    }

    private fun sendAbilities(on: Boolean) {
        try {
            val keptSet = srcSet
            val keptValues = srcValues
            if (keptSet != null && keptValues != null) {
                // same layer the server sent, with only fly / no-clip changed; speeds untouched unless cameraBoost is set
                val set = HashSet(keptSet)
                val values = HashSet(keptValues)
                if (on) {
                    val extra = abilities("NO_CLIP", "FLYING", "MAY_FLY", "INVULNERABLE")
                    set += extra; values += extra
                }
                val layer = AbilityLayer().apply {
                    layerType = AbilityLayer.Type.BASE
                    abilitiesSet.addAll(set)
                    abilityValues.addAll(values)
                    walkSpeed = srcWalk
                    flySpeed = if (on && this@Freecam.flySpeed.value > 0f) this@Freecam.flySpeed.value else srcFly
                }
                context.sendToClient(UpdateAbilitiesPacket().apply {
                    uniqueEntityId = uniqueId
                    playerPermission = PlayerPermission.OPERATOR
                    commandPermission = CommandPermission.OWNER
                    abilityLayers.add(layer)
                })
                return
            }
            val everything = Ability.values().filter { it.name != "FLY_SPEED" && it.name != "WALK_SPEED" }.toSet()
            val basic = abilities("BUILD", "MINE", "DOORS_AND_SWITCHES", "OPEN_CONTAINERS", "ATTACK_PLAYERS", "ATTACK_MOBS")
            val values = when {
                on -> basic + abilities("NO_CLIP", "FLYING", "MAY_FLY", "INVULNERABLE")
                origMode == 1 -> basic + abilities("MAY_FLY", "INSTABUILD", "INVULNERABLE")
                else -> basic
            }
            fun layer(type: AbilityLayer.Type) = AbilityLayer().apply {
                layerType = type
                abilitiesSet.addAll(everything)
                abilityValues.addAll(values)
                walkSpeed = 0.1f
                flySpeed = if (on) this@Freecam.flySpeed.value else 0.05f
            }
            context.sendToClient(UpdateAbilitiesPacket().apply {
                uniqueEntityId = uniqueId
                playerPermission = PlayerPermission.OPERATOR
                commandPermission = CommandPermission.OWNER
                abilityLayers.add(layer(AbilityLayer.Type.BASE))
            })
        } catch (t: Throwable) {
            context.log("Freecam: couldn't change abilities (${t.javaClass.simpleName}: ${t.message})")
        }
    }

    private fun sendMode(mode: Int) {
        context.sendToClient(SetPlayerGameTypePacket().apply { gamemode = mode })
    }

    /** Moves your game back to the frozen position. Vector objects are built by reflection so this works with any protocol build. */
    private fun teleportBack(a: PlayerAuthInputPacket) {
        try {
            val pos = a.position
            val cls = pos.javaClass
            val rot = make3(cls, a.rotation.x, a.rotation.y, a.rotation.y)
            val pkt = MovePlayerPacket()
            pkt.runtimeEntityId = runtimeId
            pkt.javaClass.getMethod("setPosition", cls).invoke(pkt, pos)
            pkt.javaClass.getMethod("setRotation", cls).invoke(pkt, rot)
            pkt.mode = MovePlayerPacket.Mode.TELEPORT
            pkt.teleportationCause = MovePlayerPacket.TeleportationCause.COMMAND
            context.sendToClient(pkt)
        } catch (t: Throwable) {
            context.log("Freecam: couldn't snap you back (${t.javaClass.simpleName}); the server will correct you.")
        }
    }

    private fun make3(cls: Class<*>, x: Float, y: Float, z: Float): Any {
        val f = java.lang.Float.TYPE
        try {
            return cls.getMethod("from", f, f, f).invoke(null, x, y, z)
        } catch (_: Throwable) {
        }
        return cls.getConstructor(f, f, f).newInstance(x, y, z)
    }

    override fun status(): List<String> =
        if (active) listOf(
            "Camera is free (local Creative). Your body is frozen where you switched it on.",
            "Up/Down: the game's own fly buttons (or jump/sneak). Switch off to return to your body.",
            "cameraBoost 0 keeps the game's own speed (no zoom). Raising it makes the camera faster but can change the view.")
        else listOf("Switch on, then fly with your normal controls.", "Your body freezes in place. Tip: bind it to a floating button.")
}
