package dev.myclient.core.modules

import org.cloudburstmc.protocol.bedrock.packet.LevelChunkPacket

/**
 * One copy of a chunk's bytes, shared by every module that reads chunks (StorageFinder, AnchorEsp, Xray, ...).
 * Before, each of them copied the same 20-100 KB for every chunk; now the first one copies and the rest reuse it.
 * Packets are handled one at a time on the network thread, so remembering just the last packet is enough.
 * The returned array must only be READ.
 */
internal object ChunkBytes {
    @Volatile private var lastPacket: Any? = null
    @Volatile private var lastBytes: ByteArray? = null

    fun of(p: LevelChunkPacket): ByteArray? {
        if (p === lastPacket) return lastBytes
        val buf = p.data
        val out: ByteArray? = if (buf == null) null else {
            val n = buf.readableBytes()
            if (n < 8 || n > 8_000_000) null else ByteArray(n).also { buf.getBytes(buf.readerIndex(), it) }   // absolute read: the game still gets an untouched buffer
        }
        lastPacket = p
        lastBytes = out
        return out
    }
}
