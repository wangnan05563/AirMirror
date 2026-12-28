package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.MdnsAdvertiser
import io.github.wangnan05563.airmirror.pc.receiver.PcPairingCode
import io.github.wangnan05563.airmirror.pc.receiver.PcReceiveEngine
import java.awt.image.BufferedImage
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean

/**
 * T09212：多终端 P2A 入站 Hub。
 *
 * 现有 Android 被控端（CaptureService）以 P2A 发送端身份主动连接 PC 接收端；
 * 单设备 [PcReceiveEngine] 只允许一个 activeConn，这里为多终端工作区提供并发 accept：
 * 每条 socket 独立线程完成 HELLO/AUTH（由 [AmrcTerminalTransport.accept] 强制走 AMRC 加密握手），
 * 认证通过后把 transport 交给工作区注入 [TerminalSessionManager]，单台握手失败不阻塞其他终端。
 *
 * 入站终端的 host/port 是手机侧临时源端口，PC 无法反向回拨；入池来源固定为 [TerminalSource.INBOUND]，
 * 会话安全属性由握手结果 `transport.secure` 写入 descriptor。
 */
class MultiTerminalReceiveHub(
    private val port: Int = PcReceiveEngine.DEFAULT_PORT,
    private val deviceName: String = PcReceiveEngine.defaultDeviceName(),
    val codes: PcPairingCode = PcPairingCode(),
    private val onIncoming: (TerminalDescriptor, AmrcTerminalTransport) -> Unit,
    private val onError: (String) -> Unit = {},
    private val onPeerControl: (String, ByteArray) -> Unit = { _, _ -> },
    private val onPeerDisconnected: (String, String) -> Unit = { _, _ -> },
    private val onPeerFrame: (String, BufferedImage?) -> Unit = { _, _ -> },
) : AutoCloseable {

    private val running = AtomicBoolean(false)
    private val handshakes = Semaphore(MAX_CONCURRENT_HANDSHAKES)
    private val peerSockets = ConcurrentHashMap.newKeySet<Socket>()

    @Volatile
    private var server: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var advertiser: MdnsAdvertiser? = null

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
            // 与单设备接收端一致：广播 mDNS，手机端「用投屏码连接」才能发现并连到本机；失败不阻塞直连 IP。
            // 枚举网卡/joinGroups 可能耗时，放到后台线程，避免阻塞窗口初始化（EDT）。
            if (port != 0) {
                val adv = MdnsAdvertiser(
                    serviceName = deviceName,
                    port = socket.localPort,
                    fingerprint = PcReceiveEngine.fingerprint(deviceName),
                )
                advertiser = adv
                Thread({
                    runCatching { adv.start() }.onFailure {
                        if (running.get()) onError("mDNS 通告失败：${it.message ?: it.javaClass.simpleName}（可手输 IP + 投屏码）")
                    }
                    // 启动期间 Hub 已被关闭：补关 advertiser，避免后台线程泄漏组播 socket。
                    if (!running.get()) runCatching { adv.close() }
                }, "airmirror-multi-hub-mdns").apply {
                    isDaemon = true
                    start()
                }
            }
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
            if (!running.get()) {
                runCatching { socket.close() }
                break
            }
            if (!handshakes.tryAcquire()) {
                // 握手最长 30 秒：不限制并发会被局域网刷连接打满线程。
                runCatching { socket.close() }
                onError("同时握手的终端过多，已拒绝新连接")
                continue
            }
            peerSockets += socket
            Thread({
                try {
                    handle(socket)
                } finally {
                    peerSockets.remove(socket)
                    handshakes.release()
                }
            }, "airmirror-multi-hub-peer").apply {
                isDaemon = true
                start()
            }
        }
    }

    private fun handle(socket: Socket) {
        val transport = try {
            socket.soTimeout = HANDSHAKE_TIMEOUT_MS
            runCatching { socket.keepAlive = true }
            AmrcTerminalTransport.accept(
                socket = socket,
                deviceName = deviceName,
                codes = codes,
                supportedCapabilities = AmrcTerminalTransport.PC_SUPPORTED_CAPABILITIES,
                onControlPayload = { id, payload -> onPeerControl(id, payload) },
                onDisconnected = { id, reason -> onPeerDisconnected(id, reason) },
                onFrame = { id, image -> onPeerFrame(id, image) },
            )
        } catch (e: Exception) {
            runCatching { socket.close() }
            if (running.get()) onError("终端握手失败：${e.message ?: e.javaClass.simpleName}")
            return
        }
        if (!running.get()) {
            // close() 与握手完成竞态：Hub 已关闭，不再把新 transport 交给工作区，直接回收。
            runCatching { transport.close() }
            runCatching { socket.close() }
            return
        }
        if (transport.deviceId.isBlank()) {
            runCatching { transport.close() }
            runCatching { socket.close() }
            onError("终端握手失败：缺少设备标识")
            return
        }
        val descriptor = TerminalDescriptor(
            deviceId = transport.deviceId,
            name = transport.peerName.ifBlank { transport.deviceId },
            host = socket.inetAddress?.hostAddress ?: "",
            // 入站 socket 的 port 是手机侧临时源端口，仅作展示/日志；source=INBOUND 保证 PC 不会回拨它。
            port = socket.port,
            source = TerminalSource.INBOUND,
            lastSeenAtMs = System.currentTimeMillis(),
            // 明文会话（对端未交换公钥/老端）在 PC 侧同样标记为受限：不允许控制、不能入同步组（AC-13/AC-26）。
            security = TerminalSecurity(plaintext = !transport.secure),
        )
        try {
            onIncoming(descriptor, transport)
        } catch (e: Exception) {
            runCatching { transport.close() }
            runCatching { socket.close() }
            if (running.get()) onError("接入终端失败：${e.message ?: e.javaClass.simpleName}")
        }
    }

    override fun close() {
        if (!running.compareAndSet(true, false)) return
        runCatching { advertiser?.close() }
        advertiser = null
        runCatching { server?.close() }
        server = null
        // 关闭正在握手（最长 30s）或尚未交给工作区的 socket，避免半握手连接泄漏与线程悬挂。
        for (peer in peerSockets.toList()) runCatching { peer.close() }
        acceptThread?.interrupt()
        runCatching { acceptThread?.join(800L) }
        acceptThread = null
    }

    companion object {
        const val HANDSHAKE_TIMEOUT_MS = 30_000
        const val MAX_CONCURRENT_HANDSHAKES = 8
    }
}