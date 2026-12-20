package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.PcConnection
import io.github.wangnan05563.airmirror.pc.PcIdentity
import io.github.wangnan05563.airmirror.pc.receiver.PcPairingCode
import io.github.wangnan05563.airmirror.pc.receiver.PcReceiverConnection
import io.github.wangnan05563.airmirror.protocol.DeviceIdentity
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Protocol
import java.awt.image.BufferedImage
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * T09212：把现有 AMRC Socket / ECDH / AES-GCM 会话适配为多终端 [TerminalTransport]。
 *
 * 每台终端独立持有一条 socket 与独立的 [PcConnection]/[PcReceiverConnection]，
 * 独立完成 HELLO→HELLO_ACK→AUTH 握手；控制载荷按本 transport 对应设备回调，
 * 媒体帧交给本设备的 [TerminalVideoPipeline] 解码，不会串到其他瓦片。
 */
class AmrcTerminalTransport private constructor(
    val deviceId: String,
    val peerName: String,
    private val socket: Socket,
    private val peerCapabilitiesValue: Int,
    private val sendFrame: (Protocol.Frame) -> Unit,
    private val receiveFrame: () -> Protocol.Frame?,
    private val closeConnection: () -> Unit,
    private val onControlPayload: (ByteArray) -> Unit,
    private val onDisconnected: (String) -> Unit,
    onFrame: (BufferedImage?) -> Unit,
    decoderFactory: (() -> io.github.wangnan05563.airmirror.pc.p2a.P2AVideoDecoder)?,
) : TerminalTransport, AutoCloseable {

    private val closed = AtomicBoolean(false)
    private val pipeline: TerminalVideoPipeline = if (decoderFactory != null) {
        TerminalVideoPipeline(onFrame = onFrame, decoderFactory = decoderFactory)
    } else {
        TerminalVideoPipeline(onFrame = onFrame)
    }

    override val peerCapabilities: Int get() = peerCapabilitiesValue

    val videoPipeline: TerminalVideoPipeline get() = pipeline

    @Volatile
    private var lastQuality: StreamQuality? = null

    private val reader = Thread({ readLoop() }, "airmirror-terminal-$deviceId").apply {
        isDaemon = true
        start()
    }

    private fun readLoop() {
        var reason = "disconnected"
        try {
            while (!closed.get()) {
                val frame = receiveFrame() ?: break
                when (frame.type) {
                    Protocol.Type.CONTROL -> onControlPayload(frame.payload)
                    Protocol.Type.VIDEO -> {
                        if (frame.flags and Protocol.Flags.CONFIG != 0) {
                            pipeline.acceptFrame(frame.payload, ByteArray(0), frame.flags)
                        } else {
                            pipeline.acceptFrame(null, frame.payload, frame.flags)
                        }
                    }
                    Protocol.Type.PING -> runCatching { sendFrame(Protocol.Frame(Protocol.Type.PONG, payload = frame.payload)) }
                    Protocol.Type.BYE -> {
                        reason = "peer_bye"
                        break
                    }
                    else -> Unit
                }
            }
        } catch (e: Exception) {
            reason = if (closed.get()) "closed" else (e.message ?: e.javaClass.simpleName)
        } finally {
            val wasClosed = closed.getAndSet(true)
            runCatching { pipeline.close() }
            runCatching { closeConnection() }
            runCatching { socket.close() }
            if (!wasClosed) runCatching { onDisconnected(reason) }
        }
    }

    override fun send(bytes: ByteArray): Boolean {
        if (closed.get()) return false
        return runCatching {
            sendFrame(Protocol.Frame(Protocol.Type.CONTROL, payload = bytes))
            true
        }.getOrDefault(false)
    }

    /** T09130：应用当前瓦片档位，并把分辨率/帧率/码率上限通过 CONTROL 帧下发给发送端。 */
    fun applyQuality(quality: StreamQuality) {
        lastQuality = quality
        pipeline.applyQuality(quality)
        val payload = TerminalVideoPipeline.ceilingPayload(quality) ?: return
        runCatching { sendFrame(Protocol.Frame(Protocol.Type.CONTROL, payload = payload)) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { pipeline.close() }
        runCatching { closeConnection() }
        runCatching { socket.close() }
        runCatching { reader.join(800L) }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000
        const val DEFAULT_AUTH_TIMEOUT_MS = 90_000

        /**
         * PC 作为客户端连接终端接收端：建立 Socket 后走 AMRC HELLO + ECDH + AUTH。
         * 认证失败/握手异常会关闭 socket 并抛出，由 [TerminalSessionManager] 把该台单独标 OFFLINE。
         */
        fun connect(
            entry: TerminalEntry,
            deviceName: String,
            credential: String,
            identity: DeviceIdentity.Key? = PcIdentity.deviceIdentity(),
            connectTimeoutMs: Int = DEFAULT_CONNECT_TIMEOUT_MS,
            authTimeoutMs: Int = DEFAULT_AUTH_TIMEOUT_MS,
            onControlPayload: (ByteArray) -> Unit = {},
            onDisconnected: (String) -> Unit = {},
            onFrame: (BufferedImage?) -> Unit = {},
        ): AmrcTerminalTransport {
            val socket = Socket()
            try {
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(entry.host, entry.port), connectTimeoutMs)
                val conn = PcConnection(socket)
                val ack = conn.connectAsClient(
                    deviceName = deviceName,
                    capabilities = Handshake.Capability.CONTROL_P2A or Handshake.Capability.VIDEO_H264,
                )
                val result = conn.authorize(
                    deviceId = PcIdentity.deviceId(),
                    credential = credential,
                    timeoutMs = authTimeoutMs,
                    identity = identity,
                )
                if (!result.accepted) {
                    throw IOException("authorization refused: ${result.reason.ifBlank { "denied" }}")
                }
                conn.setReadTimeout(0)
                return AmrcTerminalTransport(
                    deviceId = entry.deviceId,
                    peerName = ack.deviceName,
                    socket = socket,
                    peerCapabilitiesValue = ack.capabilities,
                    sendFrame = { conn.send(it) },
                    receiveFrame = { conn.receive() },
                    closeConnection = { conn.close() },
                    onControlPayload = onControlPayload,
                    onDisconnected = onDisconnected,
                    onFrame = onFrame,
                    decoderFactory = null,
                )
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }

        /** PC 作为多终端接收端接受一条 Android 发起并已授权的 AMRC 会话。 */
        fun accept(
            socket: Socket,
            deviceName: String,
            codes: PcPairingCode,
            supportedCapabilities: Int = Handshake.Capability.CONTROL_P2A or Handshake.Capability.VIDEO_H264,
            onControlPayload: (String, ByteArray) -> Unit = { _, _ -> },
            onDisconnected: (String, String) -> Unit = { _, _ -> },
            onFrame: (String, BufferedImage?) -> Unit = { _, _ -> },
        ): AmrcTerminalTransport {
            val conn = PcReceiverConnection(socket)
            val session = conn.acceptSession(
                deviceName = deviceName,
                codes = codes,
                supportedCapabilities = supportedCapabilities,
            )
            conn.setReadTimeout(0)
            val id = session.deviceId
            return AmrcTerminalTransport(
                deviceId = id,
                peerName = session.peerName,
                socket = socket,
                peerCapabilitiesValue = session.capabilities,
                sendFrame = { conn.send(it) },
                receiveFrame = { conn.receive() },
                closeConnection = { conn.close() },
                onControlPayload = { payload -> onControlPayload(id, payload) },
                onDisconnected = { reason -> onDisconnected(id, reason) },
                onFrame = { image -> onFrame(id, image) },
                decoderFactory = null,
            )
        }
    }
}