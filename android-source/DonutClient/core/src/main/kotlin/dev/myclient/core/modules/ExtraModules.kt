package dev.myclient.core.modules

import dev.myclient.core.Category
import dev.myclient.core.ClientContext
import dev.myclient.core.EspKind
import dev.myclient.core.EspSource
import dev.myclient.core.EspTarget
import dev.myclient.core.Inv
import dev.myclient.core.Module
import dev.myclient.core.ModuleManager
import dev.myclient.core.PlayerState
import dev.myclient.core.Setting
import dev.myclient.core.modules.donut.BlockEsp
import dev.myclient.core.modules.donut.actionBar
import dev.myclient.core.modules.donut.bigTitle
import dev.myclient.core.modules.donut.stripColors
import org.cloudburstmc.protocol.bedrock.data.PlayerAuthInputData
import org.cloudburstmc.protocol.bedrock.packet.AddEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket
import org.cloudburstmc.protocol.bedrock.packet.ChangeDimensionPacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityAbsolutePacket
import org.cloudburstmc.protocol.bedrock.packet.MoveEntityDeltaPacket
import org.cloudburstmc.protocol.bedrock.packet.PlayerAuthInputPacket
import org.cloudburstmc.protocol.bedrock.packet.RemoveEntityPacket
import org.cloudburstmc.protocol.bedrock.packet.RespawnPacket
import org.cloudburstmc.protocol.bedrock.packet.StartGamePacket
import org.cloudburstmc.protocol.bedrock.packet.TextPacket
import org.cloudburstmc.protocol.bedrock.packet.UpdateAttributesPacket
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/*
 * v39 extra modules. Written without being able to compile or test them in game: if the build shows an error in this
 * file, only this file is affected (delete the line for that module in registerExtras and it builds again).
 */

fun ModuleManager.registerExtraEditors() {
    register(BunnyHop())       // edit the movement packet: must stay before Freecam
    register(AutoWalk())
}

fun ModuleManager.registerExtras() {
    register(ChunkBorders())
    register(AutoRespawn())
    register(AutoDeny())
    register(AutoSell())
    register(AutoRepair())
    register(CommandHistory())
    register(QueueHelper())
    register(AntiVoid())
    register(PacketInspector())
    register(AntiCrash())
    register(CrashDetection())
    register(DeathInventory())
    register(ItemValue())
    register(InventoryValue())
    register(SellHistory())
    register(ProfitTracker())
    register(ProjectileTracker())
    register(CrystalRange())
    register(BlockPreset("BedESP", "bed"))
    register(BlockPreset("SignESP", "standing_sign,wall_sign,oak_standing_sign,oak_wall_sign,spruce_standing_sign,spruce_wall_sign," +
        "birch_standing_sign,birch_wall_sign,jungle_standing_sign,jungle_wall_sign,acacia_standing_sign,acacia_wall_sign," +
        "darkoak_standing_sign,darkoak_wall_sign,crimson_standing_sign,crimson_wall_sign,warped_standing_sign,warped_wall_sign"))
}

// ------------------------------------------------------------------------------------------------ helpers

/** Sends a slash command to the server the way the game does (a CommandRequest). Built by reflection so a different protocol build can't break the compile. */
internal object Cmd {
    fun send(ctx: ClientContext, command: String): Boolean = runCatching {
        val text = if (command.startsWith("/")) command else "/$command"
        val cls = Class.forName("org.cloudburstmc.protocol.bedrock.packet.CommandRequestPacket")
        val p = cls.getDeclaredConstructor().newInstance()
        cls.getMethod("setCommand", String::class.java).invoke(p, text)
        runCatching { cls.getMethod("setInternal", java.lang.Boolean.TYPE).invoke(p, false) }
        val setOrigin = cls.methods.firstOrNull { it.name == "setCommandOriginData" } ?: return false
        val originCls = setOrigin.parameterTypes[0]
        val origin = originCls.constructors.firstNotNullOfOrNull { c ->
            runCatching {
                val args = c.parameterTypes.map { t ->
                    when {
                        t.isEnum -> t.enumConstants.firstOrNull { (it as Enum<*>).name == "PLAYER" } ?: t.enumConstants[0]
                        t == java.util.UUID::class.java -> java.util.UUID.randomUUID()
                        t == String::class.java -> ""
                        t == java.lang.Long.TYPE || t == java.lang.Long::class.java -> 0L
                        t == Integer.TYPE || t == Integer::class.java -> 0
                        else -> throw IllegalStateException()
                    }
                }.toTypedArray()
                c.newInstance(*args)
            }.getOrNull()
        } ?: return false
        setOrigin.invoke(p, origin)
        ctx.sendToServer(p as BedrockPacket)
        true
    }.getOrDefault(false)
}

private fun myHealth(packet: BedrockPacket): Float? {
    if (packet !is UpdateAttributesPacket || packet.runtimeEntityId != PlayerState.runtimeId) return null
    return packet.attributes.firstOrNull { it.name == "minecraft:health" }?.value
}

private fun inputFlag(name: String): PlayerAuthInputData? = runCatching { PlayerAuthInputData.valueOf(name) }.getOrNull()

/** "1500", "1.5k", "2m", "3b" -> number. */
private fun parseMoney(num: String, suffix: String?): Double? {
    val n = num.replace(",", "").toDoubleOrNull() ?: return null
    return n * when (suffix?.lowercase()) { "k" -> 1e3; "m" -> 1e6; "b" -> 1e9; else -> 1.0 }
}

private fun money(v: Double): String = when {
    abs(v) >= 1e9 -> "%.2fB".format(v / 1e9)
    abs(v) >= 1e6 -> "%.2fM".format(v / 1e6)
    abs(v) >= 1e3 -> "%.1fK".format(v / 1e3)
    else -> "%.0f".format(v)
}

private fun itemCount(item: Any?): Int {
    if (item == null) return 0
    return (Reflect.get(item, "Count") as? Number)?.toInt() ?: 1
}

/** "diamond=500, netherite_ingot=12k" -> name -> price. */
private fun parsePrices(text: String): Map<String, Double> {
    val m = HashMap<String, Double>()
    for (part in text.split(',', ';')) {
        val kv = part.split('=', ':').map { it.trim() }
        if (kv.size < 2) continue
        val v = Regex("([0-9][0-9.,]*)\\s*([kmbKMB])?").matchEntire(kv.last())?.let { parseMoney(it.groupValues[1], it.groupValues[2].ifEmpty { null }) } ?: continue
        m[kv[kv.size - 2].lowercase().removePrefix("minecraft")] = v
    }
    return m
}

private fun cleanName(id: String) = id.lowercase().removePrefix("minecraft:")

// ------------------------------------------------------------------------------------------------ movement

/** While you hold forward and stand on the ground, a jump is added to your movement packet every tick. */
class BunnyHop : Module("BunnyHop", Category.PLAYER) {
    override val editsInput get() = true
    private var lastY = Double.NaN

    override fun editInput(packet: PlayerAuthInputPacket) {
        val y = packet.position.y.toDouble()
        val onGround = !lastY.isNaN() && abs(y - lastY) < 0.0005
        lastY = y
        if (Freecam.isActive) return
        val d = packet.inputData
        if (!d.contains(PlayerAuthInputData.UP) || !onGround) return
        inputFlag("JUMPING")?.let { d.add(it) }
        inputFlag("JUMP_DOWN")?.let { d.add(it) }
        inputFlag("START_JUMPING")?.let { d.add(it) }
    }

    override fun status() = listOf("Hold forward: you keep jumping while on the ground.", "Servers with strict movement checks may rubberband you.")
}

/** Walks forward on its own. Turn it off to stop. */
class AutoWalk : Module("AutoWalk", Category.PLAYER) {
    override val editsInput get() = true

    override fun editInput(packet: PlayerAuthInputPacket) {
        if (Freecam.isActive) return
        packet.inputData.add(PlayerAuthInputData.UP)
        runCatching {                                           // the stick value (0, 1) = full forward; set by name so the compile does not depend on the vector class
            val v2 = Class.forName("org.cloudburstmc.math.vector.Vector2f")
            val vec = v2.getMethod("from", java.lang.Float.TYPE, java.lang.Float.TYPE).invoke(null, 0f, 1f)
            packet.javaClass.getMethod("setMotion", v2).invoke(packet, vec)
        }
    }

    override fun status() = listOf("You walk forward until you switch this off.")
}

// ------------------------------------------------------------------------------------------------ chat / commands

class AutoRespawn : Module("AutoRespawn", Category.PLAYER) {
    override val alwaysListen get() = true
    private val delay = setting(Setting.Int("delayMs", 400, 0..3000))
    private var respawns = 0
    @Volatile private var pending = false

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (!enabled) return false
        val dead = (myHealth(packet) ?: 1f) <= 0f ||
            (packet is RespawnPacket && packet.state?.name == "SERVER_SEARCHING")
        if (!dead || pending) return false
        pending = true
        val ctx = context
        val rid = PlayerState.runtimeId
        Thread {
            try {
                Thread.sleep(delay.value.toLong())
                val reply = RespawnPacket().apply {
                    state = RespawnPacket.State.CLIENT_READY
                    runtimeEntityId = rid
                }
                runCatching {                                   // the packet writer needs a position: (0,0,0) like the game sends
                    val v3 = Class.forName("org.cloudburstmc.math.vector.Vector3f")
                    reply.javaClass.getMethod("setPosition", v3).invoke(reply, v3.getField("ZERO").get(null))
                }
                ctx.sendToServer(reply)
                respawns++
            } catch (_: Throwable) { } finally { pending = false }
        }.apply { isDaemon = true }.start()
        return false
    }

    override fun status() = listOf("Respawned automatically $respawns time(s).")
}

/** Answers teleport requests with a command (default /tpdeny). */
class AutoDeny : Module("AutoDeny", Category.DONUT) {
    private val keywords = setting(Setting.Text("keywords", "teleport request,wants to teleport,requested to teleport,/tpaccept"))
    private val command = setting(Setting.Text("command", "/tpdeny"))
    private val whitelist = setting(Setting.Text("friendsOnlyKeep", "true"))     // "true": a request from a friend is left alone
    private var last = 0L
    private var denied = 0

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is TextPacket) return false
        val msg = stripColors(packet.message ?: return false)
        val low = msg.lowercase()
        if (keywords.value.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.none { it in low }) return false
        if (whitelist.value == "true" && PlayerState.others.values.any { Friends.isFriend(it.name) && low.contains(it.name.lowercase()) }) return false
        val now = System.currentTimeMillis()
        if (now - last < 1500) return false
        last = now
        if (Cmd.send(context, command.value)) { denied++; actionBar(context, "\u00a7cDenied a teleport request", 40) }
        return false
    }

    override fun status() = listOf("Denied $denied request(s) with ${command.value}.", "Friends are never denied while friendsOnlyKeep is true.")
}

/** Runs one command every N seconds. */
private abstract class Periodic(name: String, private val defCmd: String, defSeconds: Int) : Module(name, Category.DONUT) {
    private val cmd = setting(Setting.Text("command", defCmd))
    private val seconds = setting(Setting.Int("everySeconds", defSeconds, 5..3600))
    private var last = 0L
    private var sent = 0
    private var lastOk = true

    override fun onEnable() { last = System.currentTimeMillis() }

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket || Freecam.isActive) return false
        val now = System.currentTimeMillis()
        if (now - last < seconds.value * 1000L) return false
        last = now
        lastOk = Cmd.send(context, cmd.value)
        if (lastOk) sent++
        return false
    }

    override fun status() = listOf("Sent ${cmd.value} $sent time(s), every ${seconds.value}s.", if (lastOk) "OK" else "The last command could not be built.")
}

/** Sends your sell command on a timer (set `command` to whatever your server uses). */
private class AutoSellImpl : Periodic("AutoSell", "/sell all", 120)
private class AutoRepairImpl : Periodic("AutoRepair", "/repair", 300)
fun AutoSell(): Module = AutoSellImpl()
fun AutoRepair(): Module = AutoRepairImpl()

class CommandHistory : Module("CommandHistory", Category.CHAT) {
    private val keep = setting(Setting.Int("keep", 20, 5..100))
    private val history = ArrayDeque<String>()

    override fun onServerBound(packet: BedrockPacket): Boolean {
        val text = when {
            packet is TextPacket && packet.message?.startsWith("/") == true -> packet.message
            PacketNames.of(packet) == "CommandRequestPacket" -> Reflect.get(packet, "Command") as? String
            else -> null
        } ?: return false
        synchronized(history) {
            history.addFirst(text)
            while (history.size > keep.value) history.removeLast()
        }
        return false
    }

    override fun status(): List<String> = synchronized(history) { if (history.isEmpty()) listOf("No commands yet.") else history.take(12) }
}

/** Reads queue messages ("position 12 in queue") and shows the number on screen. */
class QueueHelper : Module("QueueHelper", Category.DONUT) {
    private val alertAt = setting(Setting.Int("alertAt", 3, 1..50))
    @Volatile private var position = -1
    private var alerted = false

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is TextPacket) return false
        val msg = stripColors(packet.message ?: return false)
        val low = msg.lowercase()
        if (!low.contains("queue") && !low.contains("position")) return false
        val n = Regex("(\\d{1,5})").find(low)?.groupValues?.get(1)?.toIntOrNull() ?: return false
        position = n
        actionBar(context, "\u00a7eQueue position \u00a7f$n", 60)
        if (n <= alertAt.value && !alerted) { alerted = true; bigTitle(context, "\u00a7aAlmost in! ($n)") }
        if (n > alertAt.value) alerted = false
        return false
    }

    override fun status() = listOf(if (position < 0) "No queue message seen." else "Last queue position: $position")
}

// ------------------------------------------------------------------------------------------------ safety

class AntiVoid : Module("AntiVoid", Category.PLAYER) {
    private val voidY = setting(Setting.Int("voidY", -64, -128..64))
    private var lastWarn = 0L
    private var lastY = 0.0

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val y = packet.position.y.toDouble()
        val falling = y < lastY - 0.05
        lastY = y
        val now = System.currentTimeMillis()
        if (falling && y < voidY.value + 20 && now - lastWarn > 800) {
            lastWarn = now
            actionBar(context, "\u00a7c\u00a7lVOID! y=${y.toInt()}", 20)
        }
        return false
    }

    override fun status() = listOf("Warns when you fall below y = ${voidY.value + 20}. It cannot stop the fall, only warn you.")
}

/** Counts what the server and your game are sending: the top packet types of the last second. */
class PacketInspector : Module("PacketInspector", Category.PERF) {
    private val inCount = ConcurrentHashMap<String, Int>()
    private val outCount = ConcurrentHashMap<String, Int>()
    @Volatile private var inTop: List<String> = emptyList()
    @Volatile private var outTop: List<String> = emptyList()
    @Volatile private var windowStart = System.currentTimeMillis()

    private fun roll() {
        val now = System.currentTimeMillis()
        if (now - windowStart < 1000) return
        windowStart = now
        inTop = inCount.entries.sortedByDescending { it.value }.take(6).map { "${it.key.removeSuffix("Packet")} ${it.value}/s" }
        outTop = outCount.entries.sortedByDescending { it.value }.take(6).map { "${it.key.removeSuffix("Packet")} ${it.value}/s" }
        inCount.clear(); outCount.clear()
    }

    override fun onClientBound(packet: BedrockPacket): Boolean { inCount.merge(PacketNames.of(packet), 1) { a, b -> a + b }; roll(); return false }
    override fun onServerBound(packet: BedrockPacket): Boolean { outCount.merge(PacketNames.of(packet), 1) { a, b -> a + b }; roll(); return false }
    override fun status(): List<String> = listOf("From the server:") + inTop + listOf("From your game:") + outTop
}

/** Shared flood detector for AntiCrash / CrashDetection. */
private class Flood(private val limit: () -> Int, private val maxChars: () -> Int) {
    private val noisy = setOf("SpawnParticleEffectPacket", "LevelEventPacket", "LevelSoundEventPacket", "PlaySoundPacket",
        "LevelEventGenericPacket", "SetTitlePacket", "TextPacket", "ToastRequestPacket")
    private val counts = ConcurrentHashMap<String, Int>()
    @Volatile private var window = System.currentTimeMillis()
    @Volatile var flagged: String = ""
    @Volatile var hits = 0

    /** True when this packet is part of a flood (or a text line that is far too long). */
    fun suspicious(packet: BedrockPacket): Boolean {
        val now = System.currentTimeMillis()
        if (now - window >= 1000) { window = now; counts.clear() }
        if (packet is TextPacket && (packet.message?.length ?: 0) > maxChars()) { flagged = "huge chat line"; hits++; return true }
        val name = PacketNames.of(packet)
        if (name !in noisy) return false
        val n = counts.merge(name, 1) { a, b -> a + b } ?: 1
        if (n > limit()) { flagged = "$name flood"; hits++; return true }
        return false
    }
}

/** Drops floods of particles / sounds / events and absurdly long chat lines, which are the usual ways to lag or crash a phone. */
class AntiCrash : Module("AntiCrash", Category.PERF) {
    private val perSecond = setting(Setting.Int("maxPerSecond", 400, 50..3000))
    private val chars = setting(Setting.Int("maxChatChars", 3000, 200..20000))
    private val flood = Flood({ perSecond.value }, { chars.value })
    private var lastLog = 0L

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (!flood.suspicious(packet)) return false
        val now = System.currentTimeMillis()
        if (now - lastLog > 3000) { lastLog = now; context.log("AntiCrash: dropped ${flood.flagged}") }
        return true
    }

    override fun status() = listOf("Dropped ${flood.hits} packet(s).", if (flood.flagged.isEmpty()) "Nothing suspicious yet." else "Last: ${flood.flagged}")
}

/** Same detector, but it only tells you (nothing is dropped). */
class CrashDetection : Module("CrashDetection", Category.PERF) {
    private val perSecond = setting(Setting.Int("maxPerSecond", 400, 50..3000))
    private val chars = setting(Setting.Int("maxChatChars", 3000, 200..20000))
    private val flood = Flood({ perSecond.value }, { chars.value })
    private var lastWarn = 0L

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (!flood.suspicious(packet)) return false
        val now = System.currentTimeMillis()
        if (now - lastWarn > 3000) { lastWarn = now; actionBar(context, "\u00a7cPossible crash attempt: ${flood.flagged}", 60) }
        return false
    }

    override fun status() = listOf("Flagged ${flood.hits} packet(s).", if (flood.flagged.isEmpty()) "Nothing suspicious yet." else "Last: ${flood.flagged}")
}

// ------------------------------------------------------------------------------------------------ inventory

/** Remembers what you were carrying when you died. */
class DeathInventory : Module("DeathInventory", Category.DONUT) {
    override val alwaysListen get() = true
    @Volatile private var lines: List<String> = emptyList()
    @Volatile private var diedAt = ""
    private var dead = false

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet is StartGamePacket) dead = false
        val hp = myHealth(packet) ?: return false
        if (hp > 0f) { dead = false; return false }
        if (dead || !enabled) return false
        dead = true
        val totals = LinkedHashMap<String, Int>()
        for (i in 0..35) {
            val it = Inv.item(i)
            if (Inv.isEmpty(it)) continue
            totals.merge(cleanName(Inv.describe(it)), itemCount(it)) { a, b -> a + b }
        }
        if (!Inv.isEmpty(Inv.offhand)) totals.merge(cleanName(Inv.describe(Inv.offhand)), itemCount(Inv.offhand)) { a, b -> a + b }
        lines = totals.entries.sortedByDescending { it.value }.map { "${it.key} x${it.value}" }
        diedAt = "%d %d %d".format(PlayerState.x.toInt(), PlayerState.y.toInt(), PlayerState.z.toInt())
        context.sendToClient(clientMessage("You died at $diedAt carrying ${lines.size} kind(s) of item. Open the DeathInventory module to see them."))
        return false
    }

    override fun status(): List<String> =
        if (lines.isEmpty()) listOf("No death recorded yet.") else listOf("Died at $diedAt") + lines.take(25)
}

private val DEFAULT_PRICES = ""

/** Price of the item in your hand, from a price list you type (the app cannot know your server's prices). */
class ItemValue : Module("ItemValue", Category.DONUT) {
    private val prices = setting(Setting.Text("prices", DEFAULT_PRICES))
    private var lastSlot = -1
    private var lastShown = 0L
    @Volatile private var text = "Type prices like: diamond=500, netherite_ingot=12k"

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - lastShown < 700 && lastSlot == Inv.heldSlot) return false
        lastShown = now; lastSlot = Inv.heldSlot
        val item = Inv.item(Inv.heldSlot)
        if (Inv.isEmpty(item)) return false
        val name = cleanName(Inv.describe(item)).removePrefix(":")
        val unit = parsePrices(prices.value)[name]
        text = if (unit == null) "$name: no price set" else "$name x${itemCount(item)} = ${money(unit * itemCount(item))}"
        actionBar(context, "\u00a76$text", 20)
        return false
    }

    override fun status() = listOf(text, "Edit: .set ItemValue prices diamond=500, emerald=200")
}

/** Total value of your inventory from your own price list. */
class InventoryValue : Module("InventoryValue", Category.DONUT) {
    private val prices = setting(Setting.Text("prices", DEFAULT_PRICES))
    private val everyMs = setting(Setting.Int("updateMs", 3000, 1000..20000))
    private var last = 0L
    @Volatile private var summary: List<String> = listOf("Type prices like: diamond=500, netherite_ingot=12k")

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - last < everyMs.value) return false
        last = now
        val table = parsePrices(prices.value)
        var total = 0.0
        val unknown = HashSet<String>()
        val per = LinkedHashMap<String, Double>()
        for (i in 0..35) {
            val it = Inv.item(i)
            if (Inv.isEmpty(it)) continue
            val n = cleanName(Inv.describe(it)).removePrefix(":")
            val p = table[n]
            if (p == null) { unknown += n; continue }
            val v = p * itemCount(it)
            total += v; per.merge(n, v) { a, b -> a + b }
        }
        summary = listOf("Total: ${money(total)}") + per.entries.sortedByDescending { it.value }.take(8).map { "${it.key} ${money(it.value)}" } +
            (if (unknown.isEmpty()) emptyList() else listOf("No price for: " + unknown.take(8).joinToString(", ")))
        actionBar(context, "\u00a76Inventory \u00a7f${money(total)}", 60)
        return false
    }

    override fun status() = summary
}

// ------------------------------------------------------------------------------------------------ money from chat

private const val EARN = "(?i)(?:sold|received|earned|you got|gained).{0,60}?\\$\\s?([0-9][0-9,.]*)\\s?([kmb])?"
private const val SPEND = "(?i)(?:bought|purchased|paid|spent).{0,60}?\\$\\s?([0-9][0-9,.]*)\\s?([kmb])?"

private fun matchMoney(regex: String, msg: String): Double? = runCatching {
    Regex(regex).find(msg)?.let { parseMoney(it.groupValues[1], it.groupValues[2].ifEmpty { null }) }
}.getOrNull()

/** The chat lines about selling, with the amount. The pattern is a setting because every server words it differently. */
class SellHistory : Module("SellHistory", Category.DONUT) {
    private val pattern = setting(Setting.Text("pattern", EARN))
    private val keep = setting(Setting.Int("keep", 20, 5..100))
    private val rows = ArrayDeque<String>()

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is TextPacket) return false
        val msg = stripColors(packet.message ?: return false)
        val v = matchMoney(pattern.value, msg) ?: return false
        synchronized(rows) {
            rows.addFirst("${money(v)}  ${msg.take(60)}")
            while (rows.size > keep.value) rows.removeLast()
        }
        return false
    }

    override fun status(): List<String> = synchronized(rows) { if (rows.isEmpty()) listOf("No sales seen yet.", "If nothing shows up, change `pattern` to match your server's sell message.") else rows.take(12) }
}

/** Money earned minus money spent, per session and per hour, read from chat lines. */
class ProfitTracker : Module("ProfitTracker", Category.DONUT) {
    private val earn = setting(Setting.Text("earnPattern", EARN))
    private val spend = setting(Setting.Text("spendPattern", SPEND))
    private var gained = 0.0
    private var lost = 0.0
    private var since = System.currentTimeMillis()

    override fun onEnable() { gained = 0.0; lost = 0.0; since = System.currentTimeMillis() }

    override fun onClientBound(packet: BedrockPacket): Boolean {
        if (packet !is TextPacket) return false
        val msg = stripColors(packet.message ?: return false)
        matchMoney(earn.value, msg)?.let { gained += it; return false }
        matchMoney(spend.value, msg)?.let { lost += it }
        return false
    }

    override fun status(): List<String> {
        val hours = ((System.currentTimeMillis() - since) / 3_600_000.0).coerceAtLeast(1.0 / 3600)
        val net = gained - lost
        return listOf("Earned ${money(gained)}, spent ${money(lost)}", "Profit ${money(net)}  (${money(net / hours)}/h)",
            "Patterns are settings: change them if your server words things differently.")
    }
}

// ------------------------------------------------------------------------------------------------ entities and blocks

private abstract class EntityEsp(name: String, cat: Category, private val kind: Int, private val label: String,
                                 private val match: (String) -> Boolean) : Module(name, cat), EspSource {
    override val alwaysListen get() = true
    protected val range = setting(Setting.Int("range", 96, 8..256))

    protected class E(val uid: Long, val id: String, var x: Double, var y: Double, var z: Double, val at: Long)
    protected val ents = ConcurrentHashMap<Long, E>()

    override fun onClientBound(packet: BedrockPacket): Boolean {
        when (packet) {
            is StartGamePacket, is ChangeDimensionPacket -> ents.clear()
            is AddEntityPacket -> if (match(packet.identifier ?: "")) {
                val p = packet.position
                ents[packet.runtimeEntityId] = E(packet.uniqueEntityId, packet.identifier, p.x.toDouble(), p.y.toDouble(), p.z.toDouble(), System.currentTimeMillis())
            }
            is MoveEntityAbsolutePacket -> ents[packet.runtimeEntityId]?.let {
                val p = packet.position
                it.x = p.x.toDouble(); it.y = p.y.toDouble(); it.z = p.z.toDouble()
            }
            is MoveEntityDeltaPacket -> ents[packet.runtimeEntityId]?.let {
                val f = packet.flags
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_X)) it.x = packet.x.toDouble()
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_Y)) it.y = packet.y.toDouble()
                if (f.contains(MoveEntityDeltaPacket.Flag.HAS_Z)) it.z = packet.z.toDouble()
            }
            is RemoveEntityPacket -> ents.entries.removeIf { it.value.uid == packet.uniqueEntityId }
            else -> {}
        }
        return false
    }

    protected fun near(): List<E> {
        val now = System.currentTimeMillis()
        ents.entries.removeIf { now - it.value.at > 10 * 60_000L }
        return ents.values.filter { PlayerState.dist(it.x, it.y, it.z) <= range.value }.sortedBy { PlayerState.dist(it.x, it.y, it.z) }
    }

    override fun espTargets(): List<EspTarget> {
        if (!enabled) return emptyList()
        return near().take(60).map {
            val d = PlayerState.dist(it.x, it.y, it.z).toInt()
            EspTarget("$label ${d}m", kind, it.x - 0.3, it.y - 0.3, it.z - 0.3, it.x + 0.3, it.y + 0.3, it.z + 0.3)
        }
    }

    override fun status(): List<String> = near().take(8).map { "${it.id.removePrefix("minecraft:")}  ${PlayerState.dist(it.x, it.y, it.z).toInt()}m" }
        .ifEmpty { listOf("None in range.") }
}

/** Boxes on arrows, pearls, tridents, snowballs and fireballs that are flying around you. */
private class ProjectileTrackerImpl : EntityEsp("ProjectileTracker", Category.COMBAT, EspKind.MARKER, "projectile",
    { id -> listOf("arrow", "ender_pearl", "thrown_trident", "snowball", "fireball", "egg", "wind_charge", "splash_potion").any { id.contains(it) } })
fun ProjectileTracker(): Module = ProjectileTrackerImpl()

/** Boxes on end crystals, and a warning when one is close to you. */
private class CrystalRangeImpl : EntityEsp("CrystalRange", Category.COMBAT, EspKind.ANCHOR, "crystal", { it.contains("ender_crystal") }) {
    private val warn = setting(Setting.Int("warnBlocks", 8, 3..12))
    private var lastWarn = 0L

    override fun onServerBound(packet: BedrockPacket): Boolean {
        if (packet !is PlayerAuthInputPacket) return false
        val now = System.currentTimeMillis()
        if (now - lastWarn < 700) return false
        val c = near().firstOrNull() ?: return false
        val d = PlayerState.dist(c.x, c.y, c.z)
        if (d > warn.value) return false
        lastWarn = now
        actionBar(context, "\u00a7cCrystal ${d.toInt()}m away", 20)
        return false
    }
}
fun CrystalRange(): Module = CrystalRangeImpl()

/** A block ESP for one kind of block (BedESP, SignESP): it reuses the BlockEsp scanner with its own block list. */
class BlockPreset(name: String, private val defaults: String) : Module(name, Category.DONUT), EspSource {
    private val range = setting(Setting.Int("range", 128, 16..512))
    private val blocks = setting(Setting.Text("blocks", defaults, pick = 2))
    private val engine = BlockEsp(customOnly = true)

    private fun eng(): BlockEsp {
        if (!engine.enabled) { engine.context = context; engine.setEnabledQuiet(true) }
        engine.setCustom(blocks.value, range.value)
        return engine
    }

    // the scanner only sees chunks that arrive while this is on: walk away and back (or rejoin) after switching it on
    override fun onClientBound(packet: BedrockPacket): Boolean { runCatching { eng().onClientBound(packet) }; return false }
    override fun espTargets(): List<EspTarget> = if (!enabled) emptyList() else runCatching { eng().espTargets() }.getOrDefault(emptyList())
    override fun status(): List<String> = (if (enabled) runCatching { eng().status() }.getOrDefault(emptyList()) else emptyList()) +
        "Only chunks that load AFTER you switch this on are scanned: rejoin or walk away and back."
}

// ------------------------------------------------------------------------------------------------ chunk borders

/** Draws the chunk borders around you (16x16 columns, with a line every 16 blocks up and down), like the F3+G view in Java. */
class ChunkBorders : Module("ChunkBorders", Category.RENDER), EspSource {
    private val radius = setting(Setting.Int("radius", 1, 0..3))              // 0 = only your chunk, 1 = 3x3 chunks...
    private val levels = setting(Setting.Int("levelsUpDown", 2, 0..6))        // 16-block layers above and below you
    private val ownColor = 0xFF55FF55.toInt()
    private val otherColor = 0xFF3FA9FF.toInt()

    override fun espTargets(): List<EspTarget> {
        if (!enabled || !PlayerState.hasPosition) return emptyList()
        val cx = Math.floorDiv(PlayerState.x.toInt(), 16)
        val cz = Math.floorDiv(PlayerState.z.toInt(), 16)
        val baseY = Math.floorDiv(PlayerState.y.toInt(), 16) * 16
        val out = ArrayList<EspTarget>()
        for (dx in -radius.value..radius.value) for (dz in -radius.value..radius.value) {
            val color = if (dx == 0 && dz == 0) ownColor else otherColor
            val x0 = ((cx + dx) * 16).toDouble()
            val z0 = ((cz + dz) * 16).toDouble()
            for (l in -levels.value..levels.value) {
                val y0 = (baseY + l * 16).toDouble()
                out += EspTarget("", EspKind.CHUNK, x0, y0, z0, x0 + 16, y0 + 16, z0 + 16, color, wire = true)
            }
        }
        return out
    }

    override fun status() = listOf("Your chunk: ${Math.floorDiv(PlayerState.x.toInt(), 16)}, ${Math.floorDiv(PlayerState.z.toInt(), 16)}",
        "Green = your chunk, blue = the ones next to it.", "Needs the ESP overlay (Show menu) to be visible.")
}
