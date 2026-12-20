package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.receiver.PcPairingCode
import io.github.wangnan05563.airmirror.pc.receiver.PcReceiveEngine
import io.github.wangnan05563.airmirror.protocol.Handshake
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * T09212：多终端 P2A 入站 Hub。
 *
 * 现有 Android 被控端（CaptureService）以 P2A 发送端身份主动连接 PC 接收端；
 * 单设备 [PcReceiveEngine] 只允许一个 activeConn，这里为多终端工作区提供并发 accept：
 * 每条 socket 独立线程完成 HELLO/AUTH（由 [AmrcTerminalTransport.accept] 强制走 AMRC 加密握手），
 * 认证通过后把 transport 交给工作区注入 [TerminalSessionManager]，单台握手失败不阻塞其他终端。
 */
class MultiTerminalReceiveHub(
    private val port: Int = PcReceiveEngine.DEFAULT_PORT,
    private val deviceName: String = "AirMirror PC",
    val codes: PcPairingCode = PcPairingCode(),
    private val onIncoming: (TerminalDescriptor, AmrcTerminalTransport) -> Unit,
    private val onError: (String) -> Unit = {},
) : AutoCloseable {

    private val running = AtomicBoolean(false)
    private var server: ServerSocket? = null
    private var acceptThread: Thread? = null

    val listeningPort: Int get() = server?.localPort ?: port

    fun start(): Boolean {
        if (running.get()) return true
        return try {
            val socket = ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(port))
            }
            server = socket
            running.set(true)
            acceptThread = Thread({ acceptLoop(socket) }, "airmirror-multi-hub").apply {
                isDaemon = true
                start()
            }
            true
        } catch (e: Exception) {
            onError("多终端接收端口 $port 不可用：${e.message ?: e.javaClass.simpleName}")
            false
        }
    }

    /** 当前有效投屏码（60 秒自动轮换，旧码 10 秒宽限）。 */
    fun currentCode(): String = codes.code()

    private fun acceptLoop(server: ServerSocket) {
        while (running.get()) {
            val socket = try {
                server.accept()
            } catch (e: Exception) {
                if (running.get()) onError("接收连接失败：${e.message ?: e.javaClass.simpleName}")
                break
            }
            Thread({ handle(socket) }, "airmirror-multi-hub-peer").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            val transport = AmrcTerminalTransport.accept(
                socket = socket,
                deviceName = deviceName,
                codes = codes,
                supportedCapabilities = Handshake.Capability.CONTROL_P2A or Handshake.Capability.VIDEO_H264,
                onControlPayload = onPeerControl,
                onDisconnected = onPeerDisconnected,
                onFrame = onPeerFrame,
            )
            val descriptor = TerminalDescriptor(
                deviceId = transport.deviceId,
                name = transport.peerName.ifBlank { transport.deviceId },
                host = socket.inetAddress?.hostAddress ?: "",
                port = socket.port,
                source = TerminalSource.MDNS,
                lastSeenAtMs = System.currentTimeMillis(),
            )
            onIncoming(descriptor, transport)
        } catch (e: Exception) {
            runCatching { socket.close() }
            if (running.get()) onError("终端握手失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** 由工作区注入的回调：控制载荷按 transport 的设备 id 路由。 */
    var onPeerControl: (String, ByteArray) -> Unit = { _, _ -> }
    var onPeerDisconnected: (String, String) -> Unit = { _, _ -> }
    var onPeerFrame: (String, java.awt.image.BufferedImage?) -> Unit = { _, _ -> }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { server?.close() }
        server = null
        acceptThread?.interrupt()
        runCatching { acceptThread?.join(800L) }
    }

    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 30_000
    }
}