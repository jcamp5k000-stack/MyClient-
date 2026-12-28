package dev.myclient.core.net

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec

/**
 * Protocol selection for the Minecraft version supported by this client build.
 *
 * Do not select the numerically newest codec in the dependency: a newer snapshot can
 * contain a protocol for a newer Minecraft release (for example 1.27.x), which causes
 * older clients such as 1.26.71 to fail during InitialConnection.
 */
object Codecs {

    const val CLIENT_PROTOCOL = 2259 // Minecraft Bedrock 1.26.70/1.26.71

    private fun load(protocol: Int): BedrockCodec? = runCatching {
        val cls = Class.forName("org.cloudburstmc.protocol.bedrock.codec.v$protocol.Bedrock_v$protocol")
        cls.getField("CODEC").get(null) as BedrockCodec
    }.getOrNull()

    /** Codec matching the Minecraft client version targeted by this build. */
    val latest: BedrockCodec by lazy {
        load(CLIENT_PROTOCOL)
            ?: error("Bedrock protocol $CLIENT_PROTOCOL is missing from the pinned Cloudburst dependency")
    }

    /** Exact codec for a requested protocol, or null if it is not present. */
    fun exact(protocol: Int): BedrockCodec? = load(protocol)
}
