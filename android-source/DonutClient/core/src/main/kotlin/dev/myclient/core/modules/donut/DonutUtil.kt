package dev.myclient.core.modules.donut

import dev.myclient.core.ClientContext
import org.cloudburstmc.protocol.bedrock.packet.SetTitlePacket
import kotlin.math.atan2

/** Small text above your hotbar. Local only. */
internal fun actionBar(ctx: ClientContext, text: String, stayTicks: Int = 40) {
    ctx.sendToClient(SetTitlePacket().apply {
        type = SetTitlePacket.Type.ACTIONBAR
        this.text = text
        fadeInTime = 0; stayTime = stayTicks; fadeOutTime = 10
        xuid = ""; platformOnlineId = ""
    })
}

/** Big text in the middle of the screen. Local only. */
internal fun bigTitle(ctx: ClientContext, text: String, stayTicks: Int = 50) {
    ctx.sendToClient(SetTitlePacket().apply {
        type = SetTitlePacket.Type.TITLE
        this.text = text
        fadeInTime = 2; stayTime = stayTicks; fadeOutTime = 10
        xuid = ""; platformOnlineId = ""
    })
}

/** Arrow pointing from where you look toward (tx, tz). Minecraft: yaw 0 faces +Z, yaw 90 faces -X. */
internal fun arrowTo(px: Double, pz: Double, yaw: Double, tx: Double, tz: Double): String {
    val target = Math.toDegrees(atan2(-(tx - px), tz - pz))
    val rel = (((target - yaw) % 360.0) + 360.0) % 360.0
    val i = ((rel + 22.5) / 45.0).toInt() % 8
    return listOf("\u2191", "\u2197", "\u2192", "\u2198", "\u2193", "\u2199", "\u2190", "\u2196")[i]
}

/** Removes Minecraft colour codes (\u00a7x) from a chat line. */
internal fun stripColors(s: String): String = s.replace(Regex("\u00a7."), "")

internal fun mmss(seconds: Long): String = "%d:%02d".format(seconds / 60, seconds % 60)
