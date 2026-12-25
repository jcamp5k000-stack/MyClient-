package dev.myclient.core.modules

import org.cloudburstmc.protocol.bedrock.packet.TextPacket

/** A chat line shown only to you (the server never sees it). */
internal fun clientMessage(text: String) = TextPacket().apply {
    type = TextPacket.Type.RAW
    sourceName = ""
    message = "\u00a75[Donut Client]\u00a7r $text"
    xuid = ""
}
