package dev.myclient.core.net

import dev.myclient.core.ClientContext
import dev.myclient.core.Inv
import dev.myclient.core.ModuleManager
import dev.myclient.core.Relay
import dev.myclient.core.auth.Accounts
import dev.myclient.core.auth.AuthUtils
import io.netty.bootstrap.Bootstrap
import io.netty.buffer.ByteBufUtil
import io.netty.buffer.Unpooled
import io.netty.bootstrap.ServerBootstrap
import io.netty.channel.Channel
import io.netty.channel.ChannelFuture
import io.netty.channel.nio.NioEventLoopGroup
import io.netty.channel.socket.nio.NioDatagramChannel
import io.netty.util.internal.PlatformDependent
import net.raphimc.minecraftauth.step.bedrock.session.StepFullBedrockSession.FullBedrockSession
import org.cloudburstmc.netty.channel.raknet.RakChannelFactory
import org.cloudburstmc.netty.channel.raknet.config.RakChannelOption
import org.cloudburstmc.netty.handler.codec.raknet.server.RakServerRateLimiter
import org.cloudburstmc.protocol.bedrock.*
import org.cloudburstmc.protocol.bedrock.data.EncodingSettings
import org.cloudburstmc.protocol.bedrock.data.PacketCompressionAlgorithm
import org.cloudburstmc.protocol.bedrock.data.auth.AuthType
import org.cloudburstmc.protocol.bedrock.data.auth.CertificateChainPayload
import org.cloudburstmc.protocol.bedrock.data.definitions.ItemDefinition
import org.cloudburstmc.protocol.bedrock.netty.BedrockPacketWrapper
import org.cloudburstmc.protocol.bedrock.netty.initializer.BedrockChannelInitializer
import org.cloudburstmc.protocol.bedrock.packet.*
import org.cloudburstmc.protocol.bedrock.util.EncryptionUtils
import org.cloudburstmc.protocol.bedrock.definition.NamedDefinition
import org.cloudburstmc.protocol.bedrock.definition.SimpleDefinitionRegistry
import org.jose4j.json.JsonUtil
import org.jose4j.json.internal.json_simple.JSONObject
import org.jose4j.jws.JsonWebSignature
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.Base64
import java.util.Queue
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/**
 * Localhost relay: game client <-> this app <-> real server.
 * Login/auth flow is the same as WClient's OnlineLoginPacketListener.
 *
 * Direction naming: "serverBound" = game client -> server, "clientBound" = server -> game client.
 */
class RakRelay(
    private val manager: ModuleManager,
    private val log: (String) -> Unit,
    private val account: () -> FullBedrockSession?,
    private val saveAccount: (FullBedrockSession) -> Unit = {},
    private val minecraftDeviceId: () -> String = { java.util.UUID.randomUUID().toString() },
) : Relay, ClientContext {

    override var running = false
        private set

    private var serverChannel: ChannelFuture? = null
    private var bossGroup: NioEventLoopGroup? = null
    private var upstreamGroup: NioEventLoopGroup? = null

    private var remoteHost = ""
    private var remotePort = 19132
    private var localPort = 19132

    @Volatile private var down: DownSession? = null   // game client side
    @Volatile private var up: UpSession? = null       // real server side
    private val pending: Queue<BedrockPacket> = PlatformDependent.newMpscQueue()
    private var auth: FullBedrockSession? = null
    private var skinJson: JSONObject? = null

    private val packs = PackPrefetch()

    // ---- ClientContext (for modules) ----
    override fun sendToClient(packet: BedrockPacket) { down?.sendPacket(packet) }
    override fun sendToServer(packet: BedrockPacket) {
        val u = up
        if (u != null) u.sendPacket(packet) else if (pending.size < 1000) pending.add(packet)
    }
    override fun log(message: String) = log.invoke(message)

    override fun disconnectClient(message: String) {
        down?.disconnect(message)
        up?.disconnect()
    }

    // ---- warm-up: do the slow work before Minecraft asks to join ----
    private var warmer: ScheduledExecutorService? = null
    @Volatile private var resolved: InetAddress? = null
    @Volatile private var joinStart = 0L

    @Synchronized
    private fun freshAccount(): FullBedrockSession {
        var acc = auth ?: error("Not signed in")
        if (acc.isExpired) {
            acc = Accounts.refresh(acc).also(saveAccount); auth = acc
            log("Session refreshed for ${acc.mcChain.displayName}")
        }
        return acc
    }

    private fun warmUp() {
        runCatching { resolved = InetAddress.getByName(remoteHost) }
        runCatching { AuthUtils.fetchOnlineChain(freshAccount()) }   // also loads the crypto classes
            .onFailure { log("Warm-up failed: ${it.message}") }
    }

    // ---- Relay ----
    override fun start(localPort: Int, remoteHost: String, remotePort: Int) {
        if (running) return
        val acc = account()
        if (acc == null) { log("Sign in first."); return }
        auth = acc
        this.remoteHost = remoteHost
        this.remotePort = remotePort
        this.localPort = localPort
        dev.myclient.core.StorageIndex.serverKey = "$remoteHost:$remotePort"

        val codec = Codecs.latest
        val pong = BedrockPong()
            .edition("MCPE").gameType("Survival")
            .version(codec.minecraftVersion).protocolVersion(codec.protocolVersion)
            .motd("MyClient").subMotd("relay")
            .playerCount(0).maximumPlayerCount(20).nintendoLimited(false)
            .ipv4Port(localPort).ipv6Port(localPort)

        bossGroup = NioEventLoopGroup()
        serverChannel = ServerBootstrap()
            .group(bossGroup)
            .channelFactory(RakChannelFactory.server(NioDatagramChannel::class.java))
            .option(RakChannelOption.RAK_ADVERTISEMENT, pong.toByteBuf())
            .option(RakChannelOption.RAK_GUID, Random.nextLong())
            .childHandler(object : BedrockChannelInitializer<DownSession>() {
                override fun createSession0(peer: BedrockPeer, subClientId: Int) = DownSession(peer, subClientId)
                override fun initSession(session: DownSession) { down = session }
                override fun preInitChannel(channel: Channel) {
                    channel.attr(PacketDirection.ATTRIBUTE).set(PacketDirection.CLIENT_BOUND)
                    super.preInitChannel(channel)
                }
            })
            .localAddress(InetSocketAddress("0.0.0.0", localPort))
            .bind().awaitUninterruptibly()
            .also { it.channel().pipeline().remove(RakServerRateLimiter.NAME) }

        running = true
        resolved = null
        // now, then every 5 minutes so the sign-in never expires right when you join
        warmer = Executors.newSingleThreadScheduledExecutor().also {
            it.scheduleWithFixedDelay({ warmUp() }, 0, 5, TimeUnit.MINUTES)
        }
        log("Relay listening on port $localPort (game ${codec.minecraftVersion}, protocol ${codec.protocolVersion}). " +
            "In Minecraft add a server: 127.0.0.1 port $localPort")
    }

    override fun stop() {
        warmer?.shutdownNow(); warmer = null
        runCatching { up?.disconnect() }
        runCatching { down?.disconnect() }
        runCatching { serverChannel?.channel()?.close()?.sync() }
        bossGroup?.shutdownGracefully(); upstreamGroup?.shutdownGracefully()
        serverChannel = null; bossGroup = null; upstreamGroup = null
        up = null; down = null; pending.clear(); running = false
        log("Relay stopped.")
    }

    // ---- helpers ----
    /** [now] skips the send queue (flushed on a timer), so each pack piece doesn't wait for the next flush. */
    private fun forwardRaw(wrapper: BedrockPacketWrapper, to: BedrockSession?, queueIfNull: Boolean, now: Boolean = false) {
        val buf = wrapper.packetBuffer.retainedSlice().skipBytes(wrapper.headerLength.toInt())
        val raw = UnknownPacket().apply { payload = buf; packetId = wrapper.packetId }
        if (to != null) { if (now) to.sendPacketImmediately(raw) else to.sendPacket(raw) }
        else if (queueIfNull && pending.size < 1000) pending.add(raw)
        else buf.release()
    }

    private fun syncDefinitions(from: BedrockSession, vararg to: BedrockSession?) {
        for (s in to) s?.peer?.codecHelper?.let {
            it.blockDefinitions = from.peer.codecHelper.blockDefinitions
            it.itemDefinitions = from.peer.codecHelper.itemDefinitions
            it.cameraPresetDefinitions = from.peer.codecHelper.cameraPresetDefinitions
            it.encodingSettings = from.peer.codecHelper.encodingSettings
        }
    }

    // ================= game client side =================
    inner class DownSession(peer: BedrockPeer, subClientId: Int) : BedrockServerSession(peer, subClientId) {

        init {
            packetHandler = object : BedrockPacketHandler {
                override fun onDisconnect(reason: String) {
                    log("Game client disconnected: $reason")
                    dev.myclient.core.StorageIndex.saveLast()
                    runCatching { up?.disconnect() }
                }
            }
        }

        override fun onPacket(wrapper: BedrockPacketWrapper) {
            try {
                val packet = runCatching { wrapper.packet }.getOrElse {
                    log("Could not decode game-client packet id ${wrapper.packetId}: ${it.message} - forwarding as-is")
                    forwardRaw(wrapper, up, queueIfNull = true)
                    return
                }
                when (packet) {
                    is RequestNetworkSettingsPacket -> { handleNetworkSettings(packet); return }
                    is LoginPacket -> { handleLogin(packet); return }
                }
                if (manager.dispatchServerBound(packet)) return
                if (packet is ResourcePackChunkRequestPacket && requestPackPiece(packet, wrapper.packetId)) return
                forwardRaw(wrapper, up, queueIfNull = true, now = packet is ResourcePackChunkRequestPacket)
            } catch (t: Throwable) {
                log("Error handling game-client packet: ${t.message}")
            }
        }

        private fun requestPackPiece(packet: ResourcePackChunkRequestPacket, requestId: Int): Boolean {
            val server = up ?: return false
            val plan = packs.onGameRequest(packet.packId.toString(), packet.chunkIndex)
            for (i in plan.fetch) server.sendPacketImmediately(ResourcePackChunkRequestPacket().apply {
                packId = packet.packId
                packVersion = packet.packVersion
                chunkIndex = i
            })
            plan.cached?.let { bytes ->
                // the data packet id is always the one right before the request id (0x53 / 0x54)
                sendPacketImmediately(UnknownPacket().apply { payload = Unpooled.wrappedBuffer(bytes); packetId = requestId - 1 })
            }
            return true
        }

        private fun handleNetworkSettings(packet: RequestNetworkSettingsPacket) {
            val codec = Codecs.exact(packet.protocolVersion)
            if (codec == null) {
                log("Your game protocol ${packet.protocolVersion} isn't supported by this build (supports ${Codecs.latest.protocolVersion}).")
                disconnect("Unsupported game version. This client supports ${Codecs.latest.minecraftVersion}.")
                return
            }
            this.codec = codec
            peer.codecHelper.apply {
                itemDefinitions = LenientItemRegistry
                blockDefinitions = LenientBlockRegistry
                cameraPresetDefinitions = SimpleDefinitionRegistry.builder<NamedDefinition>().build()
                encodingSettings = EncodingSettings.builder()
                    .maxListSize(Int.MAX_VALUE).maxByteArraySize(Int.MAX_VALUE)
                    .maxNetworkNBTSize(Int.MAX_VALUE).maxItemNBTSize(Int.MAX_VALUE)
                    .maxStringLength(Int.MAX_VALUE).build()
            }
            val settings = NetworkSettingsPacket().apply {
                compressionThreshold = 1
                compressionAlgorithm = PacketCompressionAlgorithm.ZLIB
            }
            sendPacketImmediately(settings)
            setCompression(PacketCompressionAlgorithm.ZLIB)
        }

        private fun handleLogin(packet: LoginPacket) {
            joinStart = System.currentTimeMillis()
            up = null; pending.clear()   // forget the previous connection when you rejoin
            LenientItemRegistry.clear()
            packs.clear()
            try { freshAccount() } catch (e: Exception) {
                disconnect("Session expired - sign in again in the app."); return
            }
            val jws = JsonWebSignature().apply { compactSerialization = packet.clientJwt }
            skinJson = JSONObject(JsonUtil.parseJson(jws.unverifiedPayload))
            connectUpstream(this)
        }
    }

    // ================= real server side =================
    private fun connectUpstream(downSession: DownSession) {
        upstreamGroup?.shutdownGracefully()
        val group = NioEventLoopGroup().also { upstreamGroup = it }
        val address = try {
            InetSocketAddress(resolved ?: InetAddress.getByName(remoteHost), remotePort)
        } catch (e: Exception) {
            downSession.disconnect("Could not resolve $remoteHost"); return
        }
        log("Connecting to $remoteHost:$remotePort ...")
        Bootstrap()
            .group(group)
            .channelFactory(RakChannelFactory.client(NioDatagramChannel::class.java))
            .option(RakChannelOption.RAK_PROTOCOL_VERSION, downSession.codec.raknetProtocolVersion)
            .option(RakChannelOption.RAK_GUID, Random.nextLong())
            .option(RakChannelOption.RAK_CONNECT_TIMEOUT, 25000L)
            .option(RakChannelOption.RAK_SESSION_TIMEOUT, 30000L)
            .option(RakChannelOption.RAK_MTU, 1400)
            .handler(object : BedrockChannelInitializer<UpSession>() {
                override fun createSession0(peer: BedrockPeer, subClientId: Int) = UpSession(peer, subClientId)
                override fun initSession(session: UpSession) {
                    session.codec = downSession.codec
                    syncDefinitions(downSession, session)
                    up = session
                    // WClient order: request settings first, login after the reply.
                    session.sendPacketImmediately(RequestNetworkSettingsPacket().apply {
                        protocolVersion = downSession.codec.protocolVersion
                    })
                }
                override fun preInitChannel(channel: Channel) {
                    channel.attr(PacketDirection.ATTRIBUTE).set(PacketDirection.SERVER_BOUND)
                    super.preInitChannel(channel)
                }
            })
            .remoteAddress(address)
            .connect()
            .addListener { f ->
                if (!f.isSuccess) {
                    log("Connection failed: ${f.cause()?.message}")
                    downSession.disconnect("Failed to connect to server: ${f.cause()?.message}")
                }
            }
    }

    inner class UpSession(peer: BedrockPeer, subClientId: Int) : BedrockClientSession(peer, subClientId) {

        init {
            packetHandler = object : BedrockPacketHandler {
                override fun onDisconnect(reason: String) {
                    if (up !== this@UpSession) return   // an old session must not kick the new one
                    log("Server disconnected: $reason")
                    dev.myclient.core.StorageIndex.saveLast()
                    runCatching { down?.disconnect(reason.toString()) }
                }
            }
        }

        override fun onPacket(wrapper: BedrockPacketWrapper) {
            try {
                val d = down
                val packet = runCatching { wrapper.packet }.getOrElse {
                    log("Could not decode server packet id ${wrapper.packetId}: ${it.message} - forwarding as-is")
                    forwardRaw(wrapper, d, queueIfNull = false)
                    return
                }
                if (packet is ResourcePackDataInfoPacket) {
                    val first = packs.info(packet.packId.toString(), packet.chunkCount.toInt())
                    log("Resource pack ${packet.packId}: ${packet.chunkCount} pieces, fetching ahead")
                    for (i in first) sendPacketImmediately(ResourcePackChunkRequestPacket().apply {
                        packId = packet.packId
                        packVersion = packet.packVersion
                        chunkIndex = i
                    })
                }
                if (packet is ResourcePackChunkDataPacket && !packs.onServerData(packet.packId.toString(), packet.chunkIndex) {
                        ByteBufUtil.getBytes(wrapper.packetBuffer.slice().skipBytes(wrapper.headerLength.toInt()))
                    }) return
                when (packet) {
                    is NetworkSettingsPacket -> { onNetworkSettings(packet); return }
                    is ServerToClientHandshakePacket -> { onHandshake(packet); return }
                    is StartGamePacket -> onStartGame(packet)
                    is CameraPresetsPacket -> onCameraPresets(packet)
                    is DisconnectPacket -> log("Server kick: ${packet.kickMessage}")
                    is TransferPacket -> {
                        // Network servers (lobby -> game server) send this. Left alone, your game would connect straight to the
                        // new server and skip the relay. Instead: remember the new target, and send the game back to the relay.
                        val newHost = packet.address
                        val newPort = packet.port
                        if (!newHost.isNullOrBlank() && d != null) {
                            log("Server transfer to $newHost:$newPort - staying on the relay.")
                            remoteHost = newHost; remotePort = newPort; resolved = null
                            packet.address = "127.0.0.1"
                            packet.port = localPort
                            d.sendPacketImmediately(packet)
                            return
                        }
                    }
                    is PlayStatusPacket -> if (packet.status == PlayStatusPacket.Status.PLAYER_SPAWN && joinStart > 0) {
                        log("Joined in ${(System.currentTimeMillis() - joinStart) / 1000.0}s"); joinStart = 0
                    }
                    else -> {
                        val n = packet.javaClass.simpleName
                        if (n.contains("ItemComponent") || n.contains("ItemRegistry")) onItemList(packet)
                    }
                }
                if (manager.dispatchClientBound(packet)) return
                forwardRaw(wrapper, d, queueIfNull = false,
                    now = packet is ResourcePackDataInfoPacket || packet is ResourcePackChunkDataPacket)
            } catch (t: Throwable) {
                log("Error handling server packet: ${t.message}")
            }
        }

        private fun onNetworkSettings(packet: NetworkSettingsPacket) {
            setCompression(if (packet.compressionThreshold > 0) packet.compressionAlgorithm else PacketCompressionAlgorithm.NONE)
            val acc = auth!!
            val chain = AuthUtils.fetchOnlineChain(acc)
            val skin = AuthUtils.fetchOnlineSkinData(acc, skinJson!!, remoteHost, remotePort, minecraftDeviceId())
            sendPacketImmediately(LoginPacket().apply {
                protocolVersion = codec.protocolVersion
                authPayload = CertificateChainPayload(chain, AuthType.FULL)
                clientJwt = skin
            })
        }

        private fun onHandshake(packet: ServerToClientHandshakePacket) {
            val parts = packet.jwt.split(".")
            require(parts.size == 3) { "Invalid handshake JWT" }
            val header = JSONObject(JsonUtil.parseJson(String(Base64.getUrlDecoder().decode(parts[0]))))
            val payload = JSONObject(JsonUtil.parseJson(String(Base64.getUrlDecoder().decode(parts[1]))))
            val serverKey = EncryptionUtils.parseKey(header["x5u"] as String)
            val salt = Base64.getDecoder().decode(payload["salt"] as String)
            val key = EncryptionUtils.getSecretKey(auth!!.mcChain.privateKey, serverKey, salt)
            enableEncryption(key)
            sendPacketImmediately(ClientToServerHandshakePacket())
            // Login complete: flush anything the game client sent while we were connecting.
            while (true) { sendPacket(pending.poll() ?: break) }
            log("Logged in as ${auth!!.mcChain.displayName}")
        }

        private fun onStartGame(packet: StartGamePacket) {
            useItems(packet.itemDefinitions)
            for (s in listOfNotNull<BedrockSession>(this, down)) s.peer.codecHelper.blockDefinitions = LenientBlockRegistry
        }

        /** Newer versions send the item list in its own packet instead of StartGame (or a second list with custom items on top of it). */
        private fun onItemList(packet: Any) {
            for (name in listOf("getItems", "items", "getItemDefinitions", "itemDefinitions", "getDefinitions", "definitions")) {
                val m = packet.javaClass.methods.firstOrNull { it.name == name && it.parameterCount == 0 } ?: continue
                val list = runCatching { (m.invoke(packet) as? Collection<*>)?.filterIsInstance<ItemDefinition>() }.getOrNull() ?: continue
                if (list.isNotEmpty()) { useItems(list); return }
            }
        }

        /** Lists are merged, never replaced: a later list with only custom items must not erase the vanilla ones. */
        private fun useItems(list: List<ItemDefinition>) {
            if (list.isEmpty()) return
            LenientItemRegistry.add(list)
            Inv.learnItemNames(list)
        }

        private fun onCameraPresets(packet: CameraPresetsPacket) {
            val defs = SimpleDefinitionRegistry.builder<NamedDefinition>()
                .addAll(List(packet.presets.size) { CameraPresetDefinition(packet.presets[it].identifier, it) })
                .build()
            for (s in listOfNotNull<BedrockSession>(this, down)) s.peer.codecHelper.cameraPresetDefinitions = defs
        }
    }
}

private class CameraPresetDefinition(private val id: String, private val rid: Int) : NamedDefinition {
    override fun identifier(): String = id
    override fun runtimeId(): Int = rid
}
