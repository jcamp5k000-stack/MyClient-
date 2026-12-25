package dev.myclient.core.net

import org.cloudburstmc.protocol.bedrock.codec.BedrockCodec

/**
 * Finds codecs that exist in whatever protocol library version you pinned, by probing for
 * classes named org.cloudburstmc.protocol.bedrock.codec.v<N>.Bedrock_v<N>.
 * This means bumping `bedrockProtocol` in libs.versions.toml is all it takes to support a newer game.
 */
object Codecs {

    private const val MIN = 898
    private const val MAX = 3000

    private fun load(protocol: Int): BedrockCodec? = runCatching {
        val cls = Class.forName("org.cloudburstmc.protocol.bedrock.codec.v$protocol.Bedrock_v$protocol")
        cls.getField("CODEC").get(null) as BedrockCodec
    }.getOrNull()

    /** Newest codec present in the library. */
    val latest: BedrockCodec by lazy {
        (MAX downTo MIN).firstNotNullOfOrNull { load(it) }
            ?: error("No Bedrock codec (v$MIN..v$MAX) found on the classpath - check bedrockProtocol version")
    }

    /** Exact codec for the game client's protocol number, or null if the library doesn't know it. */
    fun exact(protocol: Int): BedrockCodec? = if (protocol == latest.protocolVersion) latest else load(protocol)
}
