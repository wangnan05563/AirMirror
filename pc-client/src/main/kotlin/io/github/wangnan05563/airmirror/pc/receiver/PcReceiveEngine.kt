package io.github.wangnan05563.airmirror.pc.receiver

import io.github.wangnan05563.airmirror.pairing.PairingLink
import io.github.wangnan05563.airmirror.pc.MdnsAdvertiser
import io.github.wangnan05563.airmirror.pc.PairingQrPage
import io.github.wangnan05563.airmirror.pc.QrPairing
import io.github.wangnan05563.airmirror.pc.p2a.P2AController
import io.github.wangnan05563.airmirror.pc.p2a.P2AControlPackets
import io.github.wangnan05563.airmirror.pc.p2a.P2ADecoderFactory
import io.github.wangnan05563.airmirror.pc.p2a.P2AMetrics
import io.github.wangnan05563.airmirror.pc.p2a.P2AVideoDecoder
import io.github.wangnan05563.airmirror.pc.p2a.P2AVideoWindow
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Protocol
import java.awt.image.BufferedImage
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.swing.SwingUtilities

/**
 * PC 接收端引擎：监听端口 → 握手授权 → FFmpeg 解码 → 窗口渲染，并把可解析的统计行打到标准输出。
 *
 * 只做「画面到手」这一段：音频收帧计数但不播放，CONTROL 收帧计数但不注入，H.265 直接跳过并回退上限。
 * 这三项都是已知缺口，各自有派生单，不在这里半途实现。
 */
class PcReceiveEngine(
    private val port: Int = DEFAULT_PORT,
    private val deviceName: String = defaultDeviceName(),
    private val codes: PcPairingCode = PcPairingCode(),
    private val ceiling: Ceiling = Ceiling(),
    private val headless: Boolean = false,
    private val advertise: Boolean = true,
    private val p2a: Boolean = false,
    private val p2aHomeOnce: Boolean = false,
    private val p2aSoakHz: Int = 0,
    private val metricsFile: String? = null,
    private val statsEveryMs: Long = 2_000L,
    private val onLine: (String) -> Unit = { println(it) },
) : AutoCloseable {

    data class Ceiling(
        val width: Int = 1920,
        val height: Int = 1080,
        val fps: Int = 30,
        val bitRateKbps: Int = 8_000,
        val tierLabel: String = "FHD30",
    )

    /** 一次会话的观测值；验收口径（首帧耗时、帧率、丢帧、断流）全部由这里派生。 */
    class SessionStats {
        val received = AtomicLong()
        val decoded = AtomicLong()
        val rendered = AtomicLong()
        val configFrames = AtomicLong()
        val audioFrames = AtomicLong()
        val audioBytes = AtomicLong()
        val controlFrames = AtomicLong()
        val controlIgnored = AtomicLong()
        val hevcSkipped = AtomicLong()
        val decodeFailed = AtomicLong()
        val decodeWarmup = AtomicLong()
        var firstConfigNs = 0L
        var firstFrameNs = 0L
        var lastFrameNs = 0L
        var maxGapMs = 0L
        var windowMaxGapMs = 0L
        var lastWindowMaxGapMs = 0L
        var startupMaxGapMs = 0L
        var windowBaseDecoded = 0L
        var windowStartNs = 0L
        var authNs = 0L
        @Volatile var decodedSize = ""
        @Volatile var peerName = ""
        @Volatile var deviceId = ""
        @Volatile var protocolVersion = 0
        @Volatile var secure = false
        @Volatile var open = true

        fun fps(nowNs: Long): Double {
            val spanMs = (nowNs - authNs) / 1_000_000L
            return if (spanMs <= 0L) 0.0 else decoded.get() * 1000.0 / spanMs
        }

        /** 每次 stats 打印一次的窗口帧率；首帧前的空窗（FFmpeg 预热）不计入分母。 */
        fun sampleWindowFps(nowNs: Long): Double {
            val base = windowBaseDecoded
            val start = windowStartNs
            windowBaseDecoded = decoded.get()
            windowStartNs = nowNs
            lastWindowMaxGapMs = windowMaxGapMs
            windowMaxGapMs = 0L
            if (start == 0L) return 0.0
            val spanMs = (nowNs - start) / 1_000_000L
            return if (spanMs <= 0L) 0.0 else (windowBaseDecoded - base) * 1000.0 / spanMs
        }
    }

    /** 握手授权后的会话身份，供宿主按 peer/公钥/来源做二次准入与会话生命周期跟踪。 */
    data class SessionIdentity(
        val peerName: String,
        val deviceId: String,
        val remoteAddress: String = "",
    )

    private val running = AtomicBoolean(false)
    /** T09278：USB 直连模式下不弹「扫码/投屏码」待连接页，投屏码经 adb 直接带给手机。 */
    @Volatile var showPairingPage: Boolean = true
    /** T09278：会话握手授权成功/结束回调（USB 宿主控制器用来跟踪「已建立 / 已断开」）。 */
    @Volatile var onSessionOpened: ((SessionIdentity) -> Unit)? = null
    @Volatile var onSessionClosed: ((SessionIdentity) -> Unit)? = null
    /** 可选的二次准入过滤（USB 投屏只接受当前连接的手机型号）；返回 false 时握手后立即关闭连接。 */
    @Volatile var acceptSession: ((SessionIdentity) -> Boolean)? = null
    /** 停止代际：stopActiveSession 与握手收口竞态时，旧握手不得在 stop 之后重新占住 activeConn。 */
    private val stopGeneration = AtomicLong(0)
    private val sessions = java.util.concurrent.CopyOnWriteArrayList<SessionStats>()
    private val metrics = P2AMetrics()
    @Volatile private var server: ServerSocket? = null
    @Volatile private var window: P2AVideoWindow? = null
    @Volatile private var controller: P2AController? = null
    @Volatile private var activeConn: PcReceiverConnection? = null
    @Volatile private var advertiser: MdnsAdvertiser? = null
    @Volatile private var qrPage: PairingQrPage? = null
    @Volatile private var soakThread: Thread? = null
    private var acceptThread: Thread? = null
    private var codeThread: Thread? = null
    private var statsThread: Thread? = null
    private var lastCodeShown = ""

    val listeningPort: Int get() = server?.localPort ?: port

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val opened = try {
            ServerSocket(port)
        } catch (e: IOException) {
            running.set(false)
            throw IOException("PC 接收端无法监听 :$port（端口占用或权限不足）: ${e.message}", e)
        }
        server = opened
        onLine("[listen] port=$port name=$deviceName cap=${codes.code()}")
        if (p2a) {
            metrics.start()
            onLine("[p2a] mode=controller 等待 Android 声明 CONTROL_P2A（手机需开启「允许被控制」）")
        }
        if (advertise) startAdvertiser()
        showCode(force = true)
        acceptThread = Thread({ acceptLoop(opened) }, "airmirror-pc-accept").apply { isDaemon = true; start() }
        codeThread = Thread({ codeLoop() }, "airmirror-pc-code").apply { isDaemon = true; start() }
        statsThread = Thread({ statsLoop() }, "airmirror-pc-stats").apply { isDaemon = true; start() }
    }

    /** 只接一笔会话并跑完整个生命周期；供测试与单次验收使用。 */
    fun acceptOnce(timeoutMs: Int = 30_000): SessionStats {
        val srv = server ?: throw IllegalStateException("engine not started")
        srv.soTimeout = timeoutMs
        val socket = srv.accept()
        return SessionStats().also { handle(socket, it) }
    }

    private fun acceptLoop(srv: ServerSocket) {
        while (running.get()) {
            val socket = try {
                srv.accept()
            } catch (_: IOException) {
                break // close() 关监听套接字时走这里
            }
            val stats = SessionStats()
            sessions += stats
            Thread({ handle(socket, stats) }, "airmirror-pc-session").apply { isDaemon = true; start() }
        }
    }

    /** 投屏码每 5 秒重新看一次：换码时打一行，操作者能在控制台读到当前码。 */
    private fun codeLoop() {
        while (running.get()) {
            showCode(force = false)
            sleep(5_000L)
        }
    }

    private fun showCode(force: Boolean) {
        val code = codes.code()
        if (!force && code == lastCodeShown) return
        lastCodeShown = code
        val link = pairingLink(code)
        onLine("[code] $code ttl=${codes.secondsUntilRotation()}s")
        // 二维码载荷同时打一行，headless 脚本可以离线复算/比对，不必截图识别
        onLine("[qr] ${PairingLink.build(link)}")
        refreshQrPage(link)
    }

    /**
     * 待连接页二维码：令牌位用当前投屏码，宿主地址取 mDNS 通告出去的 IPv4。
     * 手机扫这个码等于「地址 + 码」一次给全，与手输走同一套校验。
     */
    private fun pairingLink(code: String): PairingLink.Link {
        val advertised = advertiser?.advertisedHost.orEmpty()
        val host = advertised.ifBlank {
            MdnsAdvertiser.pickSiteLocal()?.joinToString(".") { (it.toInt() and 0xFF).toString() }.orEmpty()
        }
        return PairingLink.Link(
            deviceId = fingerprint(deviceName),
            name = deviceName,
            token = code,
            host = host,
            port = listeningPort,
        )
    }

    private fun refreshQrPage(link: PairingLink.Link) {
        if (headless || !showPairingPage) return
        val image = QrPairing.encode(link)
        if (image == null) onLine("[warn] 二维码生成失败，仍可用投屏码连接")
        val page: PairingQrPage? = qrPage ?: runCatching {
            PairingQrPage(deviceName).also { SwingUtilities.invokeLater { it.isVisible = true } }
        }.getOrNull().also { qrPage = it }
        page?.update(link, image)
    }

    private val sessionLock = Any()

    private fun handle(socket: Socket, stats: SessionStats) {
        val conn = PcReceiverConnection(socket)
        // 必须在握手开始前捕获代际：握手期间用户停止/切模式递增后，本次握手不得再占住 activeConn。
        val genAtStart = stopGeneration.get()
        var decoder: P2AVideoDecoder? = null
        var videoQueue: VideoFrameQueue? = null
        var videoWorker: Thread? = null
        var sessionController: P2AController? = null
        var authorizedPeer: SessionIdentity? = null
        try {
            val session = conn.acceptSession(
                deviceName = deviceName,
                codes = codes,
                supportedCapabilities = Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC or
                    if (p2a) Handshake.Capability.CONTROL_P2A else 0,
            )
            val identity = SessionIdentity(
                peerName = session.peerName,
                deviceId = session.deviceId,
                remoteAddress = runCatching { socket.inetAddress?.hostAddress.orEmpty() }.getOrDefault(""),
            )
            if (acceptSession?.invoke(identity) == false) {
                onLine("[warn] 会话被宿主准入过滤拒绝 peer=${session.peerName} device=${session.deviceId}")
                runCatching { conn.close() }
                stats.open = false
                return
            }
            val claimed = synchronized(sessionLock) {
                if (stopGeneration.get() != genAtStart) {
                    false
                } else if (activeConn != null && activeConn !== conn) {
                    false
                } else {
                    activeConn = conn
                    controller = null
                    p2aStatus = null
                    true
                }
            }
            if (!claimed) {
                onLine("[warn] 会话被拒绝/已停止或已有并发连接 peer=${session.peerName}")
                runCatching { conn.close() }
                stats.open = false
                return
            }
            stats.authNs = System.nanoTime()
            stats.peerName = session.peerName
            stats.deviceId = session.deviceId
            stats.protocolVersion = session.protocolVersion
            stats.secure = session.anchored
            authorizedPeer = identity
            onLine(
                "[auth] peer=${session.peerName} device=${session.deviceId} " +
                    "ver=${session.protocolVersion} caps=" + "0x%02X".format(session.capabilities) +
                    " secure=${session.anchored}",
            )
            runCatching { onSessionOpened?.invoke(identity) }
            // 上限必须在发端 1.5 秒等待窗内到达，否则它按本机分级直推（可能是 4K）
            conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = encode(ceiling)))
            openWindow(session.peerName)
            if (p2a) sessionController = startP2A(conn, session)
            val dec = P2ADecoderFactory.create(preferFfmpeg = true)
            decoder = dec
            onLine("[decode] backend=${dec::class.java.simpleName}")
            val queue = VideoFrameQueue()
            videoQueue = queue
            videoWorker = Thread({ videoPump(dec, queue, stats) }, "airmirror-pc-video").apply {
                isDaemon = true
                start()
            }
            var config: ByteArray? = null
            while (running.get()) {
                val frame = conn.receive() ?: break
                when (frame.type) {
                    Protocol.Type.VIDEO -> {
                        stats.received.incrementAndGet()
                        if (frame.flags and Protocol.Flags.CONFIG != 0) {
                            val newConfig = onVideoConfig(conn, frame, stats, System.nanoTime())
                            if (newConfig != null) config = newConfig
                        } else if (frame.flags and Protocol.Flags.CODEC_HEVC != 0) {
                            stats.hevcSkipped.incrementAndGet()
                        } else {
                            // 解码放独立线程：FFmpeg 预热期单帧可阻塞 1 秒，不能卡住同一条 socket 上的 CONTROL 回包。
                            val cfg = config ?: continue
                            queue.put(PendingVideo(cfg, frame.payload, frame.flags, System.nanoTime()))
                        }
                    }
                    Protocol.Type.AUDIO -> {
                        stats.audioFrames.incrementAndGet()
                        stats.audioBytes.addAndGet(frame.payload.size.toLong())
                    }
                    Protocol.Type.CONTROL -> {
                        stats.controlFrames.incrementAndGet()
                        val ctrl = sessionController
                        if (ctrl == null || !ctrl.onControlPayload(frame.payload)) {
                            // 投屏控制（接管/同步/画质上限）走原有分支；这里只记录未消费的 CONTROL
                            stats.controlIgnored.incrementAndGet()
                        }
                    }
                    Protocol.Type.PING -> conn.send(Protocol.Frame(Protocol.Type.PONG, payload = frame.payload))
                    Protocol.Type.BYE -> {
                        onLine("[bye] peer=${stats.peerName}")
                        break
                    }
                    else -> Unit
                }
            }
        } catch (e: Exception) {
            onLine("[error] ${e.javaClass.simpleName}: ${e.message}")
        } finally {
            synchronized(sessionLock) { if (activeConn === conn) activeConn = null }
            // 进程被杀/系统回收时对端来不及发 control_stop：本端按断链立即收口，窗口不能停在“已授权”。
            if (sessionController != null && controller === sessionController) {
                runCatching { sessionController.onPeerDisconnected("disconnected") }
                controller = null
            }
            stats.open = false
            videoQueue?.close()
            runCatching { conn.send(Protocol.Frame(Protocol.Type.BYE)) }
            runCatching { conn.close() }
            runCatching { videoWorker?.join(1_500L) }
            runCatching { decoder?.close() }
            onLine("[session] closed peer=${stats.peerName} decoded=${stats.decoded.get()} rendered=${stats.rendered.get()}")
            authorizedPeer?.let { closed -> runCatching { onSessionClosed?.invoke(closed) } }
        }
    }

    /** 当前投屏码（USB 直连投屏拉起手机端时随 Intent 带给手机）。 */
    fun currentPairingCode(): String = codes.code()

    /**
     * T09278：结束当前投屏会话（USB 拔出、用户停止或切换为仅文件传输时调用）。
     * 发 BYE 并关闭套接字，让手机端采集服务一起收尾；窗口同步切到停止文案。
     */
    fun stopActiveSession(reason: String) {
        // 即使当前还没占住 activeConn，也要递增代际，让正在握手中的旧连接在 claim 时失败关闭。
        // 递增与读取 activeConn 必须和 claim 在同一把锁内，否则会漏掉「刚通过代际校验、尚未写入 activeConn」的连接。
        val conn = synchronized(sessionLock) {
            stopGeneration.incrementAndGet()
            activeConn
        } ?: return
        onLine("[session] stop reason=$reason")
        val terminal = when (reason) {
            "usb_removed" -> "USB 数据线已断开，投屏已停止"
            "usb_file_only" -> "已切换为仅文件传输，投屏已停止"
            "usb_user_stop" -> "已停止 USB 投屏"
            else -> "投屏已停止"
        }
        if (!headless) SwingUtilities.invokeLater { window?.markStopped(terminal) }
        Thread({
            runCatching { controller?.stop(reason) }
            runCatching { conn.send(Protocol.Frame(Protocol.Type.BYE)) }
            runCatching { conn.close() }
        }, "airmirror-pc-stop-session").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * P2A 生产入口：PC 作控制器，在视频这条已授权的连接上发 control_request，
     * 授权后把窗口手势与工具条接到同一控制器。被控端未声明能力时只打一行原因，不影响看画面。
     */
    private fun startP2A(conn: PcReceiverConnection, session: PcReceiverConnection.Session): P2AController? {
        if (session.capabilities and Handshake.Capability.CONTROL_P2A == 0) {
            onLine("[p2a] peer=${session.peerName} 未声明 CONTROL_P2A；检查手机「允许被控制」与无障碍服务")
            return null
        }
        lateinit var ctrl: P2AController
        ctrl = P2AController(
            requestId = P2AControlPackets.newRequestId(),
            nonce = P2AControlPackets.newNonce(),
            from = deviceName,
            sid = "pc-" + fingerprint(deviceName),
            send = { payload -> conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = payload)) },
            metrics = metrics,
            onState = { state, message ->
                onLine("[p2a] state=${state.label} $message")
                p2aStatus = message
                if (state == P2AController.State.STOPPED) window?.markStopped(message) else window?.setStatus(message)
                if (state == P2AController.State.ACTIVE) {
                    window?.bindController(ctrl)
                    if (p2aHomeOnce) {
                        // 无鼠标环境的端到端自检：授权后按一次 HOME，用前台应用变化证明注入真的落地
                        Thread {
                            sleep(800L)
                            val sent = ctrl.global(io.github.wangnan05563.airmirror.protocol.ControlPacketCodec.InputAction.HOME)
                            onLine("[p2a] selftest home sent=$sent")
                        }.apply { isDaemon = true; start() }
                    }
                    startSoak(ctrl)
                }
            },
        )
        controller = ctrl
        ctrl.start()
        return ctrl
    }

    /**
     * T06663 soak 驱动：授权后按固定频率发真实 P2A tap，走同一条控制 socket 与 Android 注入链路，
     * 让 `inputP95Ms / inputCount` 有连续样本；坐标取屏幕中部（授权页/桌面/计算器的非操作区），
     * 避免无人值守 30 分钟里反复点到桌面图标或设置项。
     */
    private fun startSoak(ctrl: P2AController) {
        val hz = p2aSoakHz
        if (hz <= 0 || soakThread != null) return
        val intervalMs = (1000L / hz).coerceAtLeast(1L)
        soakThread = Thread({
            var taps = 0
            var nextLogAt = System.nanoTime() + 60_000_000_000L
            onLine("[p2a] soak start hz=$hz interval=${intervalMs}ms")
            while (running.get() && ctrl.isActive) {
                if (ctrl.tap(0.5, 0.5)) taps++
                val now = System.nanoTime()
                if (now >= nextLogAt) {
                    onLine("[p2a] soak taps=$taps state=${ctrl.state.label}")
                    nextLogAt = now + 60_000_000_000L
                }
                sleep(intervalMs)
            }
            onLine("[p2a] soak stop taps=$taps state=${ctrl.state.label}")
        }, "airmirror-p2a-soak").apply { isDaemon = true; start() }
    }

    /** 解码工作线程：只保留最新待解码帧，慢解码或预热时自动丢弃过期画面，不反压 socket 读线程。 */
    private fun videoPump(decoder: P2AVideoDecoder, queue: VideoFrameQueue, stats: SessionStats) {
        while (true) {
            val work = queue.take() ?: break
            videoFrame(decoder, work.config, work.payload, stats)
        }
    }

    /** 返回新的 config 帧载荷（只在收到 CONFIG 时），供后续切片带上 SPS/PPS。 */
    private fun videoFrame(decoder: P2AVideoDecoder, config: ByteArray, payload: ByteArray, stats: SessionStats) {
        val now = System.nanoTime()
        val image = try {
            decoder.decode(config, payload)
        } catch (_: Exception) {
            null
        }
        if (image == null) {
            if (stats.decoded.get() < 240) stats.decodeWarmup.incrementAndGet() else stats.decodeFailed.incrementAndGet()
            return
        }
        stats.decoded.incrementAndGet()
        if (stats.decodedSize.isEmpty()) stats.decodedSize = "${image.width}x${image.height}"
        if (stats.firstFrameNs == 0L) stats.firstFrameNs = now
        recordFrameGap(stats, now)
        stats.lastFrameNs = now
        if (render(image, stats)) stats.rendered.incrementAndGet()
    }

    private fun onVideoConfig(
        conn: PcReceiverConnection,
        frame: Protocol.Frame,
        stats: SessionStats,
        now: Long,
    ): ByteArray? {
        if (frame.flags and Protocol.Flags.CODEC_HEVC != 0) {
            stats.hevcSkipped.incrementAndGet()
            // PC 首版没有 H.265 硬解通道：把上限重发一次（不含 codec），逼发端切回 H.264
            runCatching { conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = encode(ceiling))) }
            return null
        }
        stats.configFrames.incrementAndGet()
        if (stats.firstConfigNs == 0L) stats.firstConfigNs = now
        return frame.payload
    }

    private fun recordFrameGap(stats: SessionStats, now: Long) {
        val gapMs = if (stats.lastFrameNs > 0L) (now - stats.lastFrameNs) / 1_000_000L else 0L
        if (stats.decoded.get() < 240) {
            if (gapMs > stats.startupMaxGapMs) stats.startupMaxGapMs = gapMs
        } else if (gapMs > stats.maxGapMs) {
            stats.maxGapMs = gapMs
        }
        if (gapMs > stats.windowMaxGapMs) stats.windowMaxGapMs = gapMs
    }

    @Volatile private var currentStats: SessionStats = SessionStats()

    /** P2A 控制状态文案（请求中/已授权/被拒绝/超时）；视频帧刷新不得把它盖回“已连接”。 */
    @Volatile private var p2aStatus: String? = null

    private fun render(image: BufferedImage, stats: SessionStats): Boolean {
        val win = window ?: return false
        // 存在 P2A 控制会话时，画面持续到达也只保留控制状态文案；普通投屏才显示“已连接”。
        val status = p2aWindowStatus(controller != null, p2aStatus, stats.peerName)
        return try {
            win.showFrame(image, status)
            true
        } catch (_: Throwable) {
            false
        }
    }

    /** 三项验收指标的 PC 落点：CPU 增量、输入发送 P95、视频丢帧/解码失败；同时写机器可读 JSON。 */
    private fun emitP2AMetrics(s: SessionStats?) {
        controller?.checkTimeout()
        val snap = metrics.snapshot(
            received = s?.received?.get() ?: 0L,
            decoded = s?.decoded?.get() ?: 0L,
            decodeFail = s?.decodeFailed?.get() ?: 0L,
            gapMaxMs = s?.maxGapMs ?: 0L,
            warmupFail = s?.decodeWarmup?.get() ?: 0L,
            state = controller?.state?.label ?: "none",
            peer = s?.peerName.orEmpty(),
        )
        onLine(
            "[p2a] cpu=${"%.1f".format(snap.cpuPercent)}% p95=${snap.inputP95Ms}ms n=${snap.inputCount} " +
                "max=${snap.inputMaxMs}ms videoDrop=${snap.videoDrop} decodeFail=${snap.decodeFail} " +
                "gapMax=${snap.gapMaxMs}ms state=${snap.p2aState} peer=${snap.peer}",
        )
        metricsFile?.let { path ->
            runCatching { metrics.writeJson(java.io.File(path), snap) }
                .onFailure { onLine("[warn] 指标文件写入失败：${it.javaClass.simpleName}") }
        }
    }

    /** 周期打印统计行，脚本按 `[stats]` 前缀解析；`[summary]` 在退出时给最终值。 */
    fun statsLoop(stopAtNs: Long = Long.MAX_VALUE) {
        while (running.get() && System.nanoTime() < stopAtNs) {
            val s = sessions.lastOrNull()
            if (s != null) {
                val now = System.nanoTime()
                val winFps = s.sampleWindowFps(now)
                onLine(
                    "[stats] recv=${s.received.get()} decoded=${s.decoded.get()} rendered=${s.rendered.get()} " +
                        "fps=${"%.1f".format(s.fps(now))} winFps=${"%.1f".format(winFps)} " +
                        "gapMax=${s.maxGapMs}ms gapWin=${s.lastWindowMaxGapMs}ms audio=${s.audioFrames.get()}(${s.audioBytes.get()}B) " +
                        "ctrl=${s.controlFrames.get()} hevcSkip=${s.hevcSkipped.get()} decodeFail=${s.decodeFailed.get()} " +
                        "warmup=${s.decodeWarmup.get()} size=${s.decodedSize.ifEmpty { "-" }} open=${s.open}",
                )
            } else {
                onLine("[stats] idle code=${codes.code()} locked=${codes.isLocked()}")
            }
            if (p2a) emitP2AMetrics(s)
            sleep(statsEveryMs)
        }
    }

    fun summary(): String {
        val s = sessions.lastOrNull() ?: return "[summary] none"
        val firstFrameMs = if (s.firstFrameNs > 0L && s.authNs > 0L) (s.firstFrameNs - s.authNs) / 1_000_000L else -1L
        val configToFrameMs = if (s.firstFrameNs > 0L && s.firstConfigNs > 0L) (s.firstFrameNs - s.firstConfigNs) / 1_000_000L else -1L
        val p2aPart = if (p2a) {
            val snap = metrics.snapshot(
                received = s.received.get(),
                decoded = s.decoded.get(),
                decodeFail = s.decodeFailed.get(),
                gapMaxMs = s.maxGapMs,
                warmupFail = s.decodeWarmup.get(),
                state = controller?.state?.label ?: "none",
                peer = s.peerName,
            )
            " p2aState=${snap.p2aState} cpuPercent=${snap.cpuPercent} inputP95Ms=${snap.inputP95Ms} " +
                "inputCount=${snap.inputCount} videoDrop=${snap.videoDrop}"
        } else {
            ""
        }
        return "[summary] peer=${s.peerName} secure=${s.secure} recv=${s.received.get()} config=${s.configFrames.get()} " +
            "decoded=${s.decoded.get()} rendered=${s.rendered.get()} decodeFail=${s.decodeFailed.get()} " +
            "warmup=${s.decodeWarmup.get()} size=${s.decodedSize.ifEmpty { "-" }} " +
            "hevcSkip=${s.hevcSkipped.get()} audio=${s.audioFrames.get()} firstFrameMs=$firstFrameMs " +
            "configToFrameMs=$configToFrameMs gapMaxMs=${s.maxGapMs} startupGapMaxMs=${s.startupMaxGapMs} " +
            "gapWinMs=${s.lastWindowMaxGapMs}$p2aPart"
    }

    /** mDNS 通告失败不影响投屏本身：手机还能手输 IP + 码，这里只打一行原因。 */
    private fun startAdvertiser() {
        val adv = MdnsAdvertiser(
            serviceName = deviceName,
            port = listeningPort,
            fingerprint = fingerprint(deviceName),
            onLog = onLine,
        )
        advertiser = adv
        runCatching { adv.start() }.onFailure { onLine("[warn] mDNS 通告异常：${it.javaClass.simpleName}") }
        val host = adv.advertisedHost
        if (host.isNotBlank()) onLine("[advertise] $host:$listeningPort")
    }

    fun openWindow(peerName: String) {
        if (headless) return
        val existing = window
        if (existing != null) {
            existing.resetForSession(peerName)
            return
        }
        window = try {
            val win = P2AVideoWindow(peerName)
            win.onStop = { if (!win.hasController()) win.markStopped() }
            win.onExit = {
                onLine("[p2a] exit control")
                closeActiveSession()
                if (window === win) window = null
            }
            SwingUtilities.invokeLater { win.isVisible = true }
            win
        } catch (_: Throwable) {
            onLine("[warn] 无法创建视频窗口（无图形界面？），改用 --headless 口径只统计")
            null
        }
    }

    /** 退出远程 Android：先停止控制，再向手机发 BYE 并关会话套接字，让采集端一起收尾。 */
    private fun closeActiveSession() {
        val ctrl = controller
        val conn = activeConn
        if (ctrl == null && conn == null) return
        Thread({
            runCatching { ctrl?.stop("user") }
            if (conn != null) {
                runCatching { conn.send(Protocol.Frame(Protocol.Type.BYE)) }
                runCatching { conn.close() }
            }
        }, "airmirror-pc-close-session").apply {
            isDaemon = true
            start()
        }
    }

    override fun close() {
        running.set(false)
        val conn = synchronized(sessionLock) {
            stopGeneration.incrementAndGet()
            activeConn.also { activeConn = null }
        }
        runCatching { controller?.stop("close") }
        controller = null
        p2aStatus = null
        if (p2a) emitP2AMetrics(sessions.lastOrNull())
        runCatching { server?.close() }
        runCatching { advertiser?.close() }
        advertiser = null
        runCatching { conn?.close() }
        runCatching { window?.dispose() }
        window = null
        qrPage?.closeQuietly()
        qrPage = null
        acceptThread?.interrupt()
    }

    private fun sleep(ms: Long) = runCatching { Thread.sleep(ms) }

    companion object {
        const val DEFAULT_PORT = 41523

        /** 与 Android 侧 `Limit.encode` 同口径的 `k=v&k=v`；不带 `codec` 字段即「只支持 H.264」。 */
        fun encode(ceiling: Ceiling): ByteArray = buildString {
            append("w=").append(ceiling.width)
            append("&h=").append(ceiling.height)
            append("&fps=").append(ceiling.fps)
            append("&br=").append(ceiling.bitRateKbps)
            append("&tier=").append(ceiling.tierLabel)
        }.toByteArray(Charsets.UTF_8)

        fun defaultDeviceName(): String = try {
            InetAddress.getLocalHost().hostName.ifBlank { "Windows PC" }
        } catch (_: Throwable) {
            "Windows PC"
        }

        /**
         * mDNS TXT 里的 `fp`：与 Android 侧「接收端长期身份」同口径，由主机名派生而非随机，
         * 所以同一台 PC 重启后手机看到的仍是同一条设备，不会在列表里堆重复项。
         */
        fun fingerprint(deviceName: String): String = try {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest(("AMRC-PC|" + deviceName.lowercase()).toByteArray(Charsets.UTF_8))
            "pc-" + digest.take(8).joinToString("") { "%02x".format(it) }
        } catch (_: Throwable) {
            "pc-" + deviceName.hashCode().toString(16)
        }
    }
}

internal data class PendingVideo(
    val config: ByteArray,
    val payload: ByteArray,
    val flags: Int = 0,
    val enqueuedAtNs: Long = System.nanoTime(),
) {
    val isKeyFrame: Boolean get() = flags and Protocol.Flags.KEY_FRAME != 0
}

/** 视频帧刷新时的窗口状态文案：P2A 会话已产生控制状态时保留控制文案（等待授权/已授权/被拒绝/超时），普通投屏才显示已连接。 */
internal fun p2aWindowStatus(hasController: Boolean, p2aStatus: String?, peerName: String): String =
    if (hasController && p2aStatus != null) p2aStatus else "已连接 · $peerName"

/**
 * 有界有序帧队列：解码线程按序消费；旧解码器预热偏慢时保留足够连续帧。
 * 积压/超龄时不盲目丢最旧 P 帧（会破坏参考链导致持续花屏），而是优先裁到队列中
 * 最新的关键帧；整段都没有可用关键帧时清空并进入“丢弃至下一个关键帧”状态，从
 * 关键帧重新建立连续解码链。停顿换稳定画面优先于持续解码损坏帧。
 */
internal class VideoFrameQueue(
    private val capacity: Int = 240,
    private val maxAgeNs: Long = 2_000_000_000L,
) {
    private val lock = Object()
    private val frames = ArrayDeque<PendingVideo>()
    private var closed = false
    private var droppingUntilKeyFrame = false

    fun put(frame: PendingVideo) = synchronized(lock) {
        if (closed) return@synchronized
        if (droppingUntilKeyFrame) {
            if (!frame.isKeyFrame) return@synchronized
            droppingUntilKeyFrame = false
            frames.clear()
            frames.addLast(frame)
            lock.notifyAll()
            return@synchronized
        }
        val oldest = frames.firstOrNull()
        val overflow = frames.size >= capacity ||
            (oldest != null && frame.enqueuedAtNs - oldest.enqueuedAtNs > maxAgeNs)
        if (overflow) {
            val newestKey = frames.indexOfLast { it.isKeyFrame }
            if (newestKey > 0) {
                repeat(newestKey) { frames.removeFirst() }
            }
            val head = frames.firstOrNull()
            val stillTooBig = frames.size >= capacity ||
                (head != null && frame.enqueuedAtNs - head.enqueuedAtNs > maxAgeNs)
            if (stillTooBig || (head == null && newestKey < 0)) {
                frames.clear()
                if (frame.isKeyFrame) {
                    frames.addLast(frame)
                    lock.notifyAll()
                } else {
                    droppingUntilKeyFrame = true
                }
                return@synchronized
            }
        }
        frames.addLast(frame)
        lock.notifyAll()
    }

    fun take(): PendingVideo? {
        synchronized(lock) {
            while (frames.isEmpty() && !closed) {
                try {
                    lock.wait()
                } catch (_: InterruptedException) {
                    return null
                }
            }
            if (frames.isEmpty()) return null
            return frames.removeFirst()
        }
    }

    internal fun size(): Int = synchronized(lock) { frames.size }

    fun close() = synchronized(lock) {
        closed = true
        frames.clear()
        lock.notifyAll()
    }
}
