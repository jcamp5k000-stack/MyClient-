package dev.myclient.core

/** Network layer contract. The implementation is [dev.myclient.core.net.RakRelay]. */
interface Relay {
    val running: Boolean

    /** @param localPort port you add as a server in Minecraft (127.0.0.1:<port>)
     *  @param remoteHost real server address, @param remotePort its port */
    fun start(localPort: Int, remoteHost: String, remotePort: Int)

    fun stop()
}
