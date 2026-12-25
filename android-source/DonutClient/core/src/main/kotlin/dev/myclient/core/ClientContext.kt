package dev.myclient.core

import org.cloudburstmc.protocol.bedrock.packet.BedrockPacket

/** What modules are allowed to do with the live connection. Implemented by the relay layer. */
interface ClientContext {
    /** Send a packet to the Minecraft game client (as if the server sent it). */
    fun sendToClient(packet: BedrockPacket)

    /** Send a packet to the remote server (as if the game client sent it). */
    fun sendToServer(packet: BedrockPacket)

    /** Show a message in the app log. */
    fun log(message: String)

    /** Drop the game back to its menu. Nothing reconnects it. */
    fun disconnectClient(message: String) {}
}
