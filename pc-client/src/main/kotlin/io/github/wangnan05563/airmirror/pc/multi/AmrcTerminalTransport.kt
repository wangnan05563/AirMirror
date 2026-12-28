package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.PcConnection
import io.github.wangnan05563.airmirror.pc.PcIdentity
import io.github.wangnan05563.airmirror.pc.receiver.PcPairingCode
import io.github.wangnan05563.airmirror.pc.receiver.PcReceiverConnection
import io.github.wangnan05563.airmirror.protocol.DeviceIdentity
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.SessionControl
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
    override val secure: Boolean,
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
        TerminalVideoPipeline(onFrame = onFrame, decoderFactory = decoderFactory, onRequestKeyFrame = ::requestKeyFrame)
    } else {
        TerminalVideoPipeline(onFrame = onFrame, onRequestKeyFrame = ::requestKeyFrame)
    }

    override val peerCapabilities: Int get() = peerCapabilitiesValue

    val videoPipeline: TerminalVideoPipeline get() = pipeline

    private val qualityLock = Any()

    @Volatile
    private var lastQuality: StreamQuality? = null

    private val reader = Thread({ readLoop() }, "airmirror-terminal-$deviceId").apply {
        isDaemon = true
    }

    init {
        // 显式在全部字段就绪后再启动读线程，避免构造完成前就回调 onControlPayload/onDisconnected。
        reader.start()
    }

    private fun requestKeyFrame() {
        if (closed.get()) return
        runCatching { sendFrame(Protocol.Frame(Protocol.Type.CONTROL, payload = SessionControl.sync())) }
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

    /**
     * T09130：应用当前瓦片档位，并把分辨率/帧率/码率上限通过 CONTROL 帧下发给发送端。
     * - 同一档位重复应用是幂等的（不再重复广播 ceiling，避免把 Android 侧刷成 WARN 噪声）；
     * - 暂停解码（隐藏终端）时仍下发最低档上限，让发送端降分辨率/帧率而不是继续满速推流。
     */
    fun applyQuality(quality: StreamQuality) {
        synchronized(qualityLock) {
            if (lastQuality == quality) return
            lastQuality = quality
        }
        pipeline.applyQuality(quality)
        val effective = if (!quality.decodeEnabled) HIDDEN_CEILING else quality
        val payload = TerminalVideoPipeline.ceilingPayload(effective) ?: return
        runCatching { sendFrame(Protocol.Frame(Protocol.Type.CONTROL, payload = payload)) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // 与单设备 PcReceiveEngine 同口径：best-effort 通知对端 BYE，让手机端立即感知结束而不是等 socket 超时。
        runCatching { sendFrame(Protocol.Frame(Protocol.Type.BYE)) }
        runCatching { pipeline.close() }
        runCatching { closeConnection() }
        runCatching { socket.close() }
        runCatching { reader.join(800L) }
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 5_000
        const val DEFAULT_AUTH_TIMEOUT_MS = 90_000

        /** 隐藏/后台终端向发送端请求的最低档上限（与 QualityPolicy HIDDEN LOWEST_FPS 对齐）。 */
        val HIDDEN_CEILING = StreamQuality(width = 640, height = 360, fps = 5, decodeEnabled = true)

        /**
         * 多终端 PC 侧声明的能力位：视频 + P2A 控制 + 可选 sync_state（PRD §6.2 要求双方都声明才生效）。
         * 不声明 AUDIO_AAC：多终端链路目前不接音频帧，声明了只会让手机端白推音频流。
         */
        val PC_SUPPORTED_CAPABILITIES =
            Handshake.Capability.VIDEO_H264 or
                Handshake.Capability.CONTROL_P2A or
                Handshake.Capability.MULTI_SYNC_V1

        private val AUTH_REASONS = mapOf(
            "bad_code" to "投屏码错误",
            "locked" to "失败次数过多，已锁定",
            "denied" to "对方拒绝授权",
            "resume_unsupported" to "对方不支持恢复会话",
        )

        private fun authRejectedMessage(reason: String): String {
            val normalized = reason.ifBlank { "denied" }
            return "授权被拒：${AUTH_REASONS[normalized] ?: normalized}"
        }

        /**
         * PC 作为客户端连接终端接收端：建立 Socket 后走 AMRC HELLO + ECDH + AUTH。
         * 认证被拒（投屏码错误/锁定）抛 [AuthRejectedException]，由 [TerminalSessionManager] 落 AUTH_INVALID；
         * 其他握手/网络异常抛 IOException，由 [TerminalSessionManager] 把该台单独标 OFFLINE。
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
                socket.keepAlive = true
                socket.connect(InetSocketAddress(entry.host, entry.port), connectTimeoutMs)
                val conn = PcConnection(socket)
                val ack = try {
                    conn.connectAsClient(
                        deviceName = deviceName,
                        capabilities = PC_SUPPORTED_CAPABILITIES,
                    )
                } catch (e: Handshake.HandshakeException) {
                    val raw = e.message.orEmpty()
                    if (raw in AUTH_REASONS) throw AuthRejectedException(raw, authRejectedMessage(raw))
                    throw e
                }
                val result = conn.authorize(
                    deviceId = PcIdentity.deviceId(),
                    credential = credential,
                    timeoutMs = authTimeoutMs,
                    identity = identity,
                )
                if (!result.accepted) {
                    val raw = result.reason.ifBlank { "denied" }
                    throw AuthRejectedException(raw, authRejectedMessage(raw))
                }
                conn.setReadTimeout(0)
                return AmrcTerminalTransport(
                    deviceId = entry.deviceId,
                    peerName = ack.deviceName,
                    socket = socket,
                    // 对端声明能力：优先 serverCapabilities（完整声明），老端为 0 时退回协商交集。
                    peerCapabilitiesValue = if (ack.serverCapabilities != 0) ack.serverCapabilities else ack.capabilities,
                    secure = conn.secure,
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
            supportedCapabilities: Int = PC_SUPPORTED_CAPABILITIES,
            onControlPayload: (String, ByteArray) -> Unit = { _, _ -> },
            onDisconnected: (String, String) -> Unit = { _, _ -> },
            onFrame: (String, BufferedImage?) -> Unit = { _, _ -> },
        ): AmrcTerminalTransport {
            runCatching { socket.keepAlive = true }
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
                // 对端声明能力：优先 Session 携带的 HELLO 原始能力位，老端缺失时退回协商交集。
                peerCapabilitiesValue = if (session.peerCapabilities != 0) session.peerCapabilities else session.capabilities,
                secure = conn.secure,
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