package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.pc.audio.AudioProfile
import io.github.wangnan05563.airmirror.pc.audio.AudioSender
import io.github.wangnan05563.airmirror.pc.audio.WasapiLoopbackCapture
import io.github.wangnan05563.airmirror.protocol.ControlAuditLog
import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.FileTransferSession
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.SessionControl
import io.github.wangnan05563.airmirror.protocol.TextClipboardCodec
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * PC 发送端主循环：连接 → 握手/鉴权 → 采屏 → H.264 → 帧发送。
 *
 * 采集/编码优先走 FFmpeg 子进程（ddagrab/gdigrab + h264_mf 硬编，QSV/OpenH264 回退），
 * 缺失 FFmpeg 时回退 AWT Robot + JCodec（仅用于单链路兜底）。
 */
class SenderEngine(
    private val config: Config,
    private val onStatus: (String) -> Unit,
    private val onStats: (Stats) -> Unit = {},
    private val onAuthorized: (Session) -> Unit = {},
    private val onFirstFrame: () -> Unit = {},
    /** 发送循环因不可重试的鉴权拒绝自行退出时回调（GUI 用来恢复按钮），参数为原因文案。 */
    private val onStopped: (String) -> Unit = {},
    /** 仅鉴权被拒时先于 [onStopped] 回调，GUI 仅据此降级免码直连记录，普通断线不降级。 */
    private val onAuthRejected: (String) -> Unit = {},
) {
    data class Session(val deviceName: String, val host: String, val port: Int)
    data class Config(
        val host: String,
        val port: Int,
        val code: String,
        val deviceName: String,
        val width: Int,
        val height: Int,
        val fps: Int,
        val bitrateKbps: Int = 8000,
        /** 投送系统声音；关闭后视频照常。 */
        val audioEnabled: Boolean = true,
        /** 发送增益 0..100，仅影响音频，不改变系统播放音量。 */
        val volumePercent: Int = 100,
        /** 音频编码档位（采样率/声道/码率），会话建立后固定。 */
        val audioProfile: AudioProfile = AudioProfile.DEFAULT,
        /** 采集模式；WINDOW_GDIGRAB 时只抓 windowHwnd/windowTitle 指定的顶层窗口。 */
        val captureMode: FfmpegCaptureEncoder.CaptureMode = FfmpegCaptureEncoder.CaptureMode.AUTO,
        val windowHwnd: Long = 0L,
        val windowTitle: String? = null,
        /** 运行中取码来源；返回空串表示暂停重连、等待新码。CLI 用它实现 --code-file 热更新。 */
        val codeProvider: (() -> String)? = null,
        /**
         * 允许用空凭据发起 AUTH：仅用于已配对/已信任设备的免码直连。
         * 接收端仍按可信列表 + 设备公钥验签决定放行或要求确认，PC 端不保存任何长期密码。
         */
        val allowEmptyCredential: Boolean = false,
        /** 覆盖发送端身份；仅测试/多实例隔离用，生产留空走 PcIdentity。 */
        val deviceId: String? = null,
        /** 仅测试用：绑定本机源地址，构造不同 peer 以验证限流分键。 */
        val bindAddress: String? = null,
        /**
         * 「允许被控制」总开关的会话快照。默认 false：未显式打开时握手就不声明
         * CONTROL_A2P，接收端拿不到能力位，从源头避免“门开着但用户没同意”。
         */
        val allowControl: Boolean = false,
        /** 控制审计目录；null 表示不落盘（CLI 与单测不污染用户目录）。 */
        val auditDir: java.io.File? = null,
        /**
         * 「允许文本输入」实时开关（FR-17）。默认关闭，且每帧读取：
         * 会话中途关掉立即拒绝后续文本注入；控制授权不会带出这一项。
         */
        val allowTextInput: () -> Boolean = { false },
        /**
         * 「允许剪贴板同步」实时开关（FR-17）。默认关闭，且每帧读取；
         * PC 侧只写不读，从不读取本机剪贴板。
         */
        val allowClipboardSync: () -> Boolean = { false },
        /** 采集显示器索引；0 为主屏，-1 表示全部屏幕并集（仅兼容 CLI 旧行为）。 */
        val displayIndex: Int = 0,
        /** 手机下载文件的保存目录；null 走用户 Downloads/主目录。 */
        val fileDownloadDir: java.io.File? = null,
    )

    enum class Backend(val wire: String) {
        FFMPEG("ffmpeg"),
        JCODEC("jcodec"),
        UNKNOWN("unknown"),
    }

    data class Stats(
        val frames: Long = 0,
        val bytes: Long = 0,
        /** >=0 为实测编码耗时；-1 表示该后端不暴露逐帧耗时，不能拿 0 冒充。 */
        val encodeMs: Long = -1,
        val fps: Double = 0.0,
        val backend: Backend = Backend.UNKNOWN,
        /** 接收端下发的画质上限代次；0 表示未启用上限。 */
        val limitGeneration: Int = 0,
        /** T06908：`req=... eff=... by=receiver|none|raised`，把「被谁压下来」带进每行统计。 */
        val gear: String = "",
    ) {
        /** 机器可读的统计尾串：backend/gen 与 encode 一起出现，避免 encode=n/a 被误读成 0。 */
        fun label(): String {
            val enc = if (encodeMs >= 0) "${encodeMs}ms" else "n/a"
            val gearPart = if (gear.isNotBlank()) " gear=$gear" else ""
            return "backend=${backend.wire} gen=$limitGeneration encode=$enc$gearPart"
        }
    }

    companion object {
        /** 重连节奏：常态 3 秒；被接收端静默窗连续挡下时按 3/6/12/15 退避，封顶 15 秒。 */
        const val RECONNECT_BASE_MS = 3_000L
        const val RECONNECT_MAX_MS = 15_000L

        /** 文本/剪贴板审计的会话标识；只用于日志分列，不含任何正文。 */
        private const val TEXT_AUDIT_SESSION = "text-clipboard"

        /** 明文拒绝回执使用的占位标识（满足协议 id 长度约束，不含任何正文）。 */
        private const val INSECURE_FALLBACK_ID = "insecure-frame"

        /** 被静默窗连续挡下第 [shedStreak] 次应当等多久；0 表示本轮不是限流形态。 */
        fun reconnectDelayMs(shedStreak: Int): Long =
            if (shedStreak <= 0) RECONNECT_BASE_MS
            else minOf(RECONNECT_BASE_MS shl (shedStreak - 1).coerceAtMost(3), RECONNECT_MAX_MS)

        /**
         * PC 作发送端时的握手能力位。CONTROL_A2P 只在总开关打开时声明；
         * FILE_TRANSFER 表示支持文件任务（去访问手机文件），FILE_ACCESS 不声明：
         * PC 不开放自身文件，手机端因此不会出现浏览电脑的入口。
         *
         * TEXT_INPUT / CLIPBOARD_SYNC 表示 PC **支持接收**文本与剪贴板内容，不代表已授权：
         * 授权由两个独立开关逐帧判定，默认关闭，控制授权不会带出这两项。
         */
        fun advertisedCapabilities(audioCapable: Boolean, allowControl: Boolean): Int {
            var caps = Handshake.Capability.VIDEO_H264 or Handshake.Capability.FILE_TRANSFER or
                Handshake.Capability.TEXT_INPUT or Handshake.Capability.CLIPBOARD_SYNC
            if (audioCapable) caps = caps or Handshake.Capability.AUDIO_AAC
            if (allowControl) caps = caps or Handshake.Capability.CONTROL_A2P
            return caps
        }
    }

    private val running = AtomicBoolean(false)
    private val paused = AtomicBoolean(false)
    private val sessionFailed = AtomicBoolean(false)
    private val generation = AtomicLong()
    private var worker: Thread? = null
    private var reader: Thread? = null
    private var controlWatchdog: Thread? = null
    private var controlHeartbeat: Thread? = null
    @Volatile
    private var connection: PcConnection? = null
    private var capture: ScreenCapture? = null
    private var encoder: H264VideoEncoder? = null
    private var ffmpegEncoder: FfmpegCaptureEncoder? = null
    private var audioSender: AudioSender? = null
    /** 控制期间最后一次收到 PONG 的时刻；TCP 写缓冲会掩盖断网，必须用应用层往返判活。 */
    private val lastControlPongAt = AtomicLong(0L)
    private val controlHeartbeatSeq = AtomicLong(0L)
    /** 接收端下发画质上限后的动态采集参数；0 表示沿用 Config。 */
    @Volatile
    private var limitWidth = 0
    @Volatile
    private var limitHeight = 0
    @Volatile
    private var limitFps = 0
    @Volatile
    private var limitBitrate = 0
    /** 每次上限变化 +1，runFfmpeg 据此重建编码器而不结束会话。 */
    private val limitGeneration = AtomicLong()
    /** 同一会话的视频/音频时间戳基准；建连授权后固定，重连时重置。 */
    private var mediaEpochNanos = 0L
    /** 本轮是否已拿到握手回执：没拿到就失败，说明对方接受 TCP 却不回握手（静默窗形态）。 */
    @Volatile
    private var handshakeAcked = false
    private val frameCount = AtomicLong()
    private val byteCount = AtomicLong()
    private val firstFrameNotified = AtomicBoolean(false)
    /** 运行中换码覆盖值；为空时用 Config.codeProvider / Config.code。 */
    @Volatile
    private var codeOverride: String? = null

    /** A2P 被控端路由：状态机与报文决策；注入器只认 ACTIVE。 */
    private val controlRouter = PcControlRouter()
    /** 串行化授权完成/停止/锁屏收口，保证 grant+activate、markAuthorized 与停止不会交叉。 */
    private val controlLock = Any()
    /** 500ms 轮询 Windows 交互桌面：UAC/锁屏出现立即释放按键并吊销旧控制会话。 */
    private val desktopLockWatch: PcDesktopLockWatch = PcDesktopLockWatch(
        releaseAll = { controlInjector.releaseAll() },
        onLocked = { stopActiveControl("lock") },
    )
    private val controlInjector: PcInputInjector = PcInputInjector(
        controlRouter.session,
        // 切换显示器后坐标跟随新屏边界；旧边界注入会把点击落到错误的屏幕。
        screenBounds = { PcDisplayCatalog.resolve(displayIndex) },
        // 轮询间隙也做实时门禁：安全桌面出现即拒绝注入，0 事件进入系统。
        desktopAvailable = { desktopLockWatch.isInjectable() && WindowsInteractiveDesktop.isAvailable() },
        onDesktopUnavailable = { stopActiveControl("lock") },
    )
    /** 控制审计按需落盘，保留策略由 ControlAuditLog 统一处理。 */
    private val auditLog = config.auditDir?.let { dir ->
        ControlAuditLog(dir) { stage, error ->
            // 审计失败过去完全静默（只有“文件不再变长”这一条线索）；库内已按 60s 限流，
            // 这里把它落到 stderr，方便现场排查磁盘/权限问题。
            System.err.println("control audit $stage failed: ${error.javaClass.simpleName}: ${error.message}")
        }
    }

    /**
     * 文本/剪贴板被控会话（FR-17）。与控制授权完全独立：控制会话停止或断线都会
     * [closeTextClipboardSession] 收口，下一帧 TEXT 到来时按需重建，
     * 保证缓存与已写入的剪贴板都被清空。
     */
    @Volatile
    private var textClipboardSession: PcTextClipboardSession? = null
    private val textClipboardLock = Any()

    /** 当前会话的文件任务对象；连接收口时关闭并置空。 */
    @Volatile
    private var fileTransfer: FileTransferSession? = null
    /** 对端在握手回执里声明了 FILE_TRANSFER，即支持文件任务。 */
    @Volatile
    private var filePeerSupported = false
    /** 对端声明了 FILE_ACCESS，即手机已允许文件访问。 */
    @Volatile
    private var filePeerAuthorized = false
    /** 文件任务只允许在加密会话内跑：明文会话里文件名和内容都会裸奔。 */
    @Volatile
    private var fileSessionSecure = false
    /** 对端设备名；只用于本机 UI 标题，不写入协议日志。 */
    @Volatile
    private var peerName = "手机"

    /** 当前采集显示器；-1 为并集。运行中切换会递增代次并重建编码器。 */
    @Volatile
    private var displayIndex: Int = config.displayIndex
    private val displayGeneration = AtomicLong()

    /**
     * 被控端 UI 钩子。未设置（CLI/无界面）时所有控制请求直接拒绝，
     * 由调用方在用户决策后回调 decide，避免把 Swing 依赖带进发送引擎。
     */
    var controlRequestHandler: ((PcControlRequest, Boolean, (PcControlDecision) -> Unit) -> Unit)? = null
    var controlActiveHandler: ((String, String) -> Unit)? = null
    var controlStoppedHandler: ((String) -> Unit)? = null

    /**
     * 其他设备请求接管当前会话时的表态：true=让出，false=拒绝。
     * 未设置（CLI/无界面默认）一律拒绝并回执，避免接收端空等 60 秒超时。
     */
    var takeoverDecider: ((from: String) -> Boolean)? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        worker = Thread({ runSender() }, "airmirror-pc-sender").apply { isDaemon = true; start() }
        controlHeartbeat = Thread({ runControlHeartbeat() }, "airmirror-control-heartbeat").apply { isDaemon = true; start() }
        controlWatchdog = Thread({ runControlWatchdog() }, "airmirror-control-watchdog").apply { isDaemon = true; start() }
        desktopLockWatch.start()
    }

    private fun runControlHeartbeat() {
        while (running.get()) {
            sendControlHeartbeatIfActive()
            Thread.sleep(300)
        }
    }

    private fun sendControlHeartbeatIfActive() {
        if (!controlRouter.hasActiveControl()) return
        val conn = connection ?: return
        val seq = controlHeartbeatSeq.incrementAndGet().toString().toByteArray(Charsets.UTF_8)
        val sent = runCatching {
            conn.send(Protocol.Frame(Protocol.Type.PING, payload = seq))
        }.isSuccess
        if (!sent) {
            lastControlPongAt.set(0L)
            runCatching { conn.close() }
        }
    }

    private fun runControlWatchdog() {
        while (running.get()) {
            if (controlRouter.hasActiveControl()) checkControlWatchdog() else lastControlPongAt.set(0L)
            Thread.sleep(100)
        }
    }

    private fun checkControlWatchdog() {
        val now = System.nanoTime()
        if (ControlLinkWatchdog.shouldRelease(now, lastControlPongAt.get())) {
            onStatus("控制链路 1 秒无心跳应答，释放按键")
            releaseControl("error")
            runCatching { connection?.close() }
        }
    }

    /** 供授权门禁判断忙碌态；与状态机同源，不另建标志位。 */
    fun hasActiveControl(): Boolean = controlRouter.hasActiveControl()

    /**
     * PC 本端主动停止当前控制（常驻条停止按钮/锁屏/UAC/关闭窗口）：状态机收口、
     * 同步释放鼠标键盘、通知手机 OP_STOP，返回是否真的停掉了一个占用中的会话。
     */
    fun stopActiveControl(reason: String = "user"): Boolean {
        // 安全桌面/用户停止都先立刻抬键，再收口状态机；网络发包/审计放到锁外，避免阻塞释放。
        controlInjector.releaseAll()
        val requestId = synchronized(controlLock) {
            if (!controlRouter.hasActiveControl()) return false
            val stopped = controlRouter.release(reason)
            if (stopped.isNotEmpty()) closeTextClipboardSession()
            stopped
        }
        if (requestId.isEmpty()) return false
        recordAudit(ControlAuditLog.Kind.STOP, requestId, reason)
        val conn = connection
        if (conn != null) {
            val packet = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_STOP,
                direction = ControlPacketCodec.Direction.A2P,
                requestId = requestId,
                reason = reason,
            )
            Thread({ runCatching { sendControl(conn, packet) } }, "airmirror-control-stop").apply {
                isDaemon = true
                start()
            }
        }
        controlStoppedHandler?.invoke(reason)
        return true
    }

    /** 常驻条兜底释放入口；即使状态机已收口也必须把左右键抬起，避免卡键。 */
    internal fun releaseControlInputs() {
        controlInjector.releaseAll()
    }

    /** 文件任务对象；仅在本轮会话已完成授权且对端声明文件能力时非空。 */
    fun fileTransferSession(): FileTransferSession? = fileTransfer

    /** 当前会话的对端设备名；未连接时返回默认占位。 */
    fun peerName(): String = peerName

    /**
     * 文件入口不可用的原因；空串表示可用。
     * 文件能力独立于控制：控制已授权不会让这里通过，手机没打开「允许文件访问」也不会出现能力位。
     */
    fun fileTransferUnavailableReason(): String {
        if (fileTransfer == null) return "未连接"
        if (!fileSessionSecure) return "当前会话未加密，文件传输不可用"
        if (!filePeerSupported) return "对方版本不支持文件传输"
        if (!filePeerAuthorized) return "手机未允许文件访问"
        return ""
    }

    /** 显示器数量；只有一台时界面不应展示切换入口。 */
    fun displayCount(): Int = PcDisplayCatalog.enumerate().size

    /**
     * 切换采集显示器：0..N-1 为单屏，-1 为并集。
     * 只递增代次，由采集循环重建编码器并下发新的 CONFIG。
     */
    fun switchDisplay(index: Int): Boolean {
        val count = displayCount()
        if (index < -1 || index >= count) return false
        if (index == displayIndex) return true
        displayIndex = index
        displayGeneration.incrementAndGet()
        onStatus(if (index < 0) "已切换为全部显示器" else "已切换到显示器 ${index + 1}")
        return true
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        desktopLockWatch.stop()
        releaseControl("error")
        runCatching { connection?.send(Protocol.Frame(Protocol.Type.BYE)) }
        runCatching { audioSender?.stop() }
        audioSender = null
        runCatching { ffmpegEncoder?.stop() }
        runCatching { connection?.close() }
        runCatching { worker?.join(1500) }
        runCatching { reader?.join(800) }
        runCatching { controlHeartbeat?.join(500) }
        runCatching { controlWatchdog?.join(500) }
        capture?.close()
        onStatus("已停止")
    }

    /** 投屏中切换声音；关掉时只停发音频，画面与编码器不动。 */
    fun setAudioEnabled(on: Boolean) {
        audioSender?.setEnabled(on)
    }

    /** 发送增益 0..100；不改变接收端扬声器音量，也不改变系统音量。 */
    fun setVolume(percent: Int) {
        audioSender?.setVolume(percent)
    }

    /**
     * 运行中换码：下一次重连立即使用新码，不重启进程、不重建采集。
     * 传空串表示恢复使用 Config 里的初始码/Provider。
     */
    fun updateCode(code: String) {
        codeOverride = code.trim().takeIf { it.isNotEmpty() }
        onStatus("投屏码已更新，下次重连生效")
    }

    private fun currentCode(): String {
        codeOverride?.let { return it }
        config.codeProvider?.let { return it().trim() }
        return config.code
    }

    /** 文件下载保存目录：优先用户 Downloads，不存在时退回主目录。 */
    private fun defaultFileDownloadDir(): java.io.File {
        val home = java.io.File(System.getProperty("user.home"))
        val downloads = java.io.File(home, "Downloads")
        return if (downloads.isDirectory) downloads else home
    }

    private class AuthRejectedException(val reason: String) : IOException("免码直连被拒：$reason")

    private fun runSender() {
        var abortedHandshakes = 0
        var waitingForCode = false
        while (running.get()) {
            // T06925：静默窗跨过码有效期时，允许发送端在同一进程里换码。
            // 码源为空（例如 --code-file 被清空）就暂停重连，等新码写入；不重启进程、不空码撞击。
            // 例外：已配对设备允许空凭据直连（allowEmptyCredential），此时 AUTH 由接收端可信列表验签决定。
            if (currentCode().isBlank() && !config.allowEmptyCredential) {
                if (!waitingForCode) {
                    onStatus("等待新的投屏码…")
                    waitingForCode = true
                }
                Thread.sleep(500)
                continue
            }
            waitingForCode = false
            try {
                connectAndRun()
                abortedHandshakes = 0
            } catch (e: AuthRejectedException) {
                // 免码直连被拒（接收端未信任/已撤销/旧版本不认）：停止循环，让 GUI 提示用户改用投屏码。
                val message = "免码直连被拒：${e.reason}，请重新输入投屏码或扫码"
                onStatus(message)
                onAuthRejected(message)
                running.set(false)
                onStopped(message)
                break
            } catch (e: Exception) {
                if (!running.get()) break
                abortedHandshakes = handleConnectFailure(e, abortedHandshakes)
            }
        }
    }

    private fun handleConnectFailure(e: Exception, abortedHandshakes: Int): Int {
        // 限流形态只能靠结构判据识别：TCP 连上了、却始终拿不到握手回执（对方不看码直接关链）。
        // 按异常文案匹配是脆的——对端在 HELLO 写出前就关链时抛的是 Connection reset。
        // 连不上/连超时属网络不通，不该被当成限流而退避。
        val connectPhase = e is java.net.ConnectException || e is java.net.SocketTimeoutException
        val shed = !handshakeAcked && !connectPhase
        val attempts = if (shed) abortedHandshakes + 1 else 0
        val delayMs = reconnectDelayMs(attempts)
        val hint = if (shed && attempts >= 3) "；疑似被接收端限流，已退避到 ${delayMs / 1000}s" else ""
        onStatus("连接中断：${e.message ?: e.javaClass.simpleName}；${delayMs / 1000} 秒后重连$hint")
        Thread.sleep(delayMs)
        return attempts
    }

    private fun connectAndRun() {
        val cfg = config
        val gen = generation.incrementAndGet()
        sessionFailed.set(false)
        handshakeAcked = false
        onStatus("连接 ${cfg.host}:${cfg.port} …")
        val socket = Socket()
        try {
            cfg.bindAddress?.let { socket.bind(InetSocketAddress(it, 0)) }
            socket.connect(InetSocketAddress(cfg.host, cfg.port), 5000)
            val conn = PcConnection(socket)
            connection = conn
            val ffmpeg = FfmpegLocator.resolve()
            val audioTool = ffmpeg?.takeIf { WasapiLoopbackCapture.isSupported() }
            val audioCapable = audioTool != null
            val ack = conn.connectAsClient(
                deviceName = cfg.deviceName,
                capabilities = advertisedCapabilities(audioCapable, cfg.allowControl),
            )
            handshakeAcked = true
            peerName = ack.deviceName.ifBlank { "手机" }
            onStatus("握手成功 v${ack.chosenVersion}，对方=${ack.deviceName}，${if (conn.secure) "已加密" else "明文"}")

            val credential = currentCode()
            val auth = conn.authorize(
                config.deviceId ?: PcIdentity.deviceId(),
                credential,
                identity = PcIdentity.deviceIdentity(),
            )
            if (!auth.accepted) {
                if (credential.isBlank() && cfg.allowEmptyCredential) {
                    throw AuthRejectedException(auth.reason.ifBlank { "denied" })
                }
                throw IOException("投屏码被拒：${auth.reason}")
            }
            onStatus("已授权，开始采集 ${cfg.width}x${cfg.height}@${cfg.fps}")

            mediaEpochNanos = System.nanoTime()
            // 文件任务独立于控制：PC 不作为被访问端（shareRoot=null），只做下载保存与主动上传。
            // 手机端没打开「允许文件访问」时 ack 里不会有 FILE_ACCESS，入口保持不可用。
            fileTransfer = FileTransferSession(
                shareRoot = null,
                downloadRoot = cfg.fileDownloadDir ?: defaultFileDownloadDir(),
                authorized = { false },
                send = { payload ->
                    // 双保险：即使 UI 判断失效，明文会话也不把文件内容送上线。
                    conn.secure && runCatching {
                        conn.send(Protocol.Frame(Protocol.Type.FILE, payload = payload))
                    }.isSuccess
                },
            )
            filePeerSupported = ack.capabilities and Handshake.Capability.FILE_TRANSFER != 0
            // FILE_ACCESS 是手机单方面授权，不能在交集里找；老端不带该字段时为 0。
            filePeerAuthorized = ack.serverCapabilities and Handshake.Capability.FILE_ACCESS != 0
            fileSessionSecure = conn.secure
            // 文件会话就绪后再通知 UI，保证「授权成功」那一刻文件入口能读到真实能力状态。
            onAuthorized(Session(ack.deviceName, cfg.host, cfg.port))
            startReader(conn, gen)
            if (audioTool != null && ack.capabilities and Handshake.Capability.AUDIO_AAC != 0) {
                startAudio(conn, audioTool)
            } else if (!audioCapable) {
                onStatus("未找到 FFmpeg 或 WASAPI 不可用，本次只投画面")
            } else {
                onStatus("接收端未接受 AAC 音频能力，本次只投画面")
            }
            if (ffmpeg != null) {
                val ok = runFfmpeg(conn, ffmpeg)
                if (!ok && running.get() && !sessionFailed.get()) {
                    runCatching { ffmpegEncoder?.stop() }
                    ffmpegEncoder = null
                    runLegacy(conn, ffmpegExitReason)
                }
            } else {
                runLegacy(conn, SenderFallback.NO_FFMPEG)
            }
            if (sessionFailed.get() && running.get()) throw IOException("接收端连接已断开")
        } finally {
            runCatching { connection?.close() }
            generation.incrementAndGet()
            sessionFailed.set(false)
            runCatching { fileTransfer?.close() }
            fileTransfer = null
            closeTextClipboardSession()
            filePeerSupported = false
            filePeerAuthorized = false
            fileSessionSecure = false
            peerName = "手机"
            runCatching { audioSender?.stop() }
            audioSender = null
            runCatching { ffmpegEncoder?.stop() }
            ffmpegEncoder = null
            capture?.close()
            capture = null
            encoder = null
            connection = null
            mediaEpochNanos = 0L
        }
    }

    private fun startAudio(conn: PcConnection, ffmpeg: java.io.File) {
        val sender = AudioSender(
            ffmpeg = ffmpeg,
            conn = conn,
            initialEnabled = config.audioEnabled,
            initialVolume = config.volumePercent,
            epochNanos = mediaEpochNanos,
            profile = config.audioProfile,
            onStatus = onStatus,
            onNotice = onStatus,
            onError = { message -> onStatus("音频：$message") },
        )
        audioSender = sender
        sender.start()
    }

    /** FFmpeg 采集上一次退出的原因，交给 runLegacy 印真实文案，不再由回退处猜测。 */
    private var ffmpegExitReason = SenderFallback.UNKNOWN

    private fun runFfmpeg(conn: PcConnection, ffmpeg: java.io.File): Boolean {
        val cfg = config
        ffmpegExitReason = SenderFallback.UNKNOWN
        onStatus("FFmpeg 原生采集：${ffmpeg.absolutePath}")
        val start = mediaEpochNanos.takeIf { it > 0L } ?: System.nanoTime()
        val noFrameTimeoutNs = ffmpegNoFrameTimeoutNs(cfg.captureMode)
        while (running.get() && !sessionFailed.get()) {
            if (!runFfmpegGeneration(conn, ffmpeg, cfg, start, noFrameTimeoutNs)) return false
        }
        return false
    }

    private fun ffmpegNoFrameTimeoutNs(mode: FfmpegCaptureEncoder.CaptureMode): Long =
        if (mode == FfmpegCaptureEncoder.CaptureMode.DDAGRAB ||
            mode == FfmpegCaptureEncoder.CaptureMode.AUTO
        ) {
            30_000_000_000L
        } else {
            5_000_000_000L
        }

    /** 按当前画质上限跑一代 FFmpeg 编码器；返回 true 表示代次变化需重建，false 表示会话结束或失败。 */
    private fun runFfmpegGeneration(
        conn: PcConnection,
        ffmpeg: java.io.File,
        cfg: Config,
        start: Long,
        noFrameTimeoutNs: Long,
    ): Boolean {
        // 接收端可在会话中下发新的画质上限；每次变化重建编码器，不重握手、不换投屏码。
        val generation = limitGeneration.get()
        val width = limitWidth.takeIf { it > 0 } ?: cfg.width
        val height = limitHeight.takeIf { it > 0 } ?: cfg.height
        val fps = limitFps.takeIf { it > 0 } ?: cfg.fps
        val bitrate = limitBitrate.takeIf { it > 0 } ?: cfg.bitrateKbps
        // T06908：压制方必须是显式状态，不能靠「生效档比请求小」反推。
        val gearSource = if (generation > 0L) "receiver" else "none"
        val reqGear = SenderFallback.Gear(cfg.width, cfg.height, cfg.fps, cfg.bitrateKbps)
        val effGear = SenderFallback.Gear(width, height, fps, bitrate)
        val gear = SenderFallback.gearSignal(reqGear, effGear, gearSource)
        onStatus("FFmpeg 采集 ${width}x$height@$fps ${bitrate}kbps（上限代次 $generation）")
        onStatus(
            SenderFallback.gearText(
                reqGear, effGear, generation,
                source = if (gearSource == "receiver") "接收端上限" else "无",
            ),
        )
        var statWindow = System.nanoTime()
        var statFrames = 0
        // 本次编码器绑定当时选中的显示器；切换后由外层代次比对重建。
        val activeDisplay = displayIndex
        val displayGen = displayGeneration.get()
        val encoder = FfmpegCaptureEncoder(
            ffmpeg = ffmpeg,
            width = width,
            height = height,
            fps = fps,
            bitrateKbps = bitrate,
            initialMode = cfg.captureMode,
            windowHwnd = cfg.windowHwnd,
            windowTitle = cfg.windowTitle,
            displayIndex = activeDisplay,
            displayBounds = if (activeDisplay >= 0) PcDisplayCatalog.boundsOf(activeDisplay) else null,
            onFrame = { encoded, ptsUs ->
                if (canSendFrames() && transmit(conn, encoded, ptsUs - start / 1000)) statFrames++
                val now = System.nanoTime()
                if (now - statWindow >= 1_000_000_000L) {
                    val currentFps = statFrames * 1e9 / (now - statWindow)
                    onStats(
                        Stats(
                            frames = frameCount.get(),
                            bytes = byteCount.get(),
                            // FFmpeg 子进程只回 H.264 码流，不暴露逐帧编码耗时；这里保持 -1，
                            // 由 stats 标签显示 encode=n/a，避免把「没测」写成「0ms」。
                            encodeMs = -1,
                            fps = currentFps,
                            backend = Backend.FFMPEG,
                            limitGeneration = generation.toInt(),
                            gear = gear,
                        ),
                    )
                    statWindow = now
                    statFrames = 0
                }
            },
            onError = { message ->
                onStatus(message)
            },
        )
        ffmpegEncoder = encoder
        encoder.start()
        val noFrameTimeoutSec = noFrameTimeoutNs / 1_000_000_000L
        onStatus("FFmpeg 等待首帧，最多 ${noFrameTimeoutSec} 秒")
        val keepGoing = waitFfmpegFrames(encoder, generation, displayGen, noFrameTimeoutNs)
        encoder.stop()
        return keepGoing && running.get() && !sessionFailed.get()
    }

    private enum class FfmpegWaitAction { CONTINUE, RESET, RESET_WITH_GRACE, FATAL }

    private fun waitFfmpegFrames(
        encoder: FfmpegCaptureEncoder,
        generation: Long,
        displayGen: Long,
        noFrameTimeoutNs: Long,
    ): Boolean {
        var startedAt = System.nanoTime()
        var graceUsed = false
        while (running.get() && !sessionFailed.get() &&
            limitGeneration.get() == generation && displayGeneration.get() == displayGen
        ) {
            when (checkFfmpegHealth(encoder, startedAt, graceUsed, noFrameTimeoutNs)) {
                FfmpegWaitAction.FATAL -> return false
                FfmpegWaitAction.RESET -> startedAt = System.nanoTime()
                FfmpegWaitAction.RESET_WITH_GRACE -> {
                    graceUsed = true
                    startedAt = System.nanoTime()
                }
                FfmpegWaitAction.CONTINUE -> Thread.sleep(100)
            }
        }
        return true
    }

    private fun checkFfmpegHealth(
        encoder: FfmpegCaptureEncoder,
        startedAt: Long,
        graceUsed: Boolean,
        noFrameTimeoutNs: Long,
    ): FfmpegWaitAction {
        if (encoder.hasInvalidConfig()) {
            ffmpegExitReason = SenderFallback.INVALID_CONFIG
            return FfmpegWaitAction.FATAL
        }
        if (!encoder.isAlive()) {
            // WGC/ddagrab 子进程提前退出时，编码器内部可能刚切到 GDI；
            // 给回退链一次重新出帧的宽限，避免外层过早掉到 JCodec。
            if (!graceUsed && canGraceAfterEarlyExit(encoder)) {
                return FfmpegWaitAction.RESET_WITH_GRACE
            }
            ffmpegExitReason = SenderFallback.CAPTURE_EXITED
            return FfmpegWaitAction.FATAL
        }
        val lastFrame = encoder.lastFrameNanos()
        val silentNs =
            if (lastFrame == 0L) System.nanoTime() - startedAt
            else System.nanoTime() - lastFrame
        if (silentNs < noFrameTimeoutNs) return FfmpegWaitAction.CONTINUE
        return handleFfmpegSilentTimeout(encoder, graceUsed, lastFrame, noFrameTimeoutNs)
    }

    private fun canGraceAfterEarlyExit(encoder: FfmpegCaptureEncoder): Boolean =
        encoder.fallbackFromDdagrab("FFmpeg 采集进程提前退出") ||
            encoder.fallbackFromWgc("FFmpeg 采集进程提前退出") ||
            encoder.isUsingGdiFallback()

    private fun handleFfmpegSilentTimeout(
        encoder: FfmpegCaptureEncoder,
        graceUsed: Boolean,
        lastFrame: Long,
        noFrameTimeoutNs: Long,
    ): FfmpegWaitAction {
        val noFrameTimeoutSec = noFrameTimeoutNs / 1_000_000_000L
        // ddagrab 先换安全编码器；WGC 再走自己的窗口 GDI 回退。
        if (encoder.fallbackFromDdagrab("FFmpeg ${noFrameTimeoutSec} 秒无帧")) {
            return FfmpegWaitAction.RESET
        }
        if (!graceUsed && canGraceAfterTimeout(encoder, noFrameTimeoutSec)) {
            return FfmpegWaitAction.RESET_WITH_GRACE
        }
        ffmpegExitReason = if (lastFrame == 0L) {
            SenderFallback.NO_FIRST_FRAME
        } else {
            SenderFallback.CAPTURE_STALLED
        }
        val stderrTail = encoder.stderrTailText()
        onStatus("FFmpeg ${noFrameTimeoutSec} 秒无帧，采集进程仍在运行")
        if (stderrTail.isNotBlank()) onStatus("FFmpeg stderr 尾部：" + stderrTail)
        return FfmpegWaitAction.FATAL
    }

    private fun canGraceAfterTimeout(encoder: FfmpegCaptureEncoder, noFrameTimeoutSec: Long): Boolean =
        encoder.fallbackFromWgc("FFmpeg ${noFrameTimeoutSec} 秒无帧") || encoder.isUsingGdiFallback()

    /** 暂停、退出、会话失败任一成立都不再发帧；抽出来让采集回调只留一层判断。 */
    private fun canSendFrames(): Boolean = !paused.get() && running.get() && !sessionFailed.get()

    /** 发一帧视频（可带 CONFIG）；返回是否真的发出负载，IO 失败只标记会话失败，不抛出。 */
    private fun transmit(conn: PcConnection, encoded: FfmpegCaptureEncoder.Encoded, ptsUs: Long): Boolean {
        try {
            encoded.config?.let {
                conn.send(Protocol.Frame(Protocol.Type.VIDEO, flags = Protocol.Flags.CONFIG, payload = it))
            }
            if (encoded.payload.isEmpty()) return false
            var flags = 0
            if (encoded.keyFrame) flags = flags or Protocol.Flags.KEY_FRAME
            conn.send(
                Protocol.Frame(
                    Protocol.Type.VIDEO,
                    flags = flags,
                    ptsUs = ptsUs,
                    payload = encoded.payload,
                ),
            )
            afterFrameSent()
            byteCount.addAndGet(encoded.payload.size.toLong())
            return true
        } catch (e: IOException) {
            releaseControl("error")
            sessionFailed.set(true)
            runCatching { conn.close() }
            return false
        }
    }

    private fun runLegacy(conn: PcConnection, reason: String) {
        val cfg = config
        onStatus(SenderFallback.legacyText(reason, cfg.width, cfg.height, cfg.fps))
        val capture = ScreenCapture(cfg.width, cfg.height) { PcDisplayCatalog.resolve(displayIndex) }
        this.capture = capture
        val encoder = H264VideoEncoder(cfg.width, cfg.height, keyInterval = cfg.fps * 2)
        this.encoder = encoder

        val frameNanos = 1_000_000_000L / cfg.fps.coerceAtLeast(1)
        val sameGear = SenderFallback.Gear(cfg.width, cfg.height, cfg.fps, cfg.bitrateKbps)
        val legacyGear = SenderFallback.gearSignal(sameGear, sameGear, "none")
        val start = mediaEpochNanos.takeIf { it > 0L } ?: System.nanoTime()
        var next = start
        var bytes = 0L
        var encodeTotal = 0L
        var statWindow = start
        var statFrames = 0

        while (running.get() && !sessionFailed.get()) {
            if (paused.get()) {
                Thread.sleep(30)
                next = System.nanoTime()
                continue
            }
            val frame = capture.capture()
            val began = System.nanoTime()
            val encoded = encoder.encode(frame)
            encodeTotal += System.nanoTime() - began
            encoded.config?.let {
                conn.send(Protocol.Frame(Protocol.Type.VIDEO, flags = Protocol.Flags.CONFIG, payload = it))
            }
            if (encoded.payload.isNotEmpty()) {
                var flags = 0
                if (encoded.keyFrame) flags = flags or Protocol.Flags.KEY_FRAME
                val ptsUs = (System.nanoTime() - start) / 1000
                conn.send(Protocol.Frame(Protocol.Type.VIDEO, flags = flags, ptsUs = ptsUs, payload = encoded.payload))
                afterFrameSent()
                bytes += encoded.payload.size
                statFrames++
            }
            val now = System.nanoTime()
            if (now - statWindow >= 1_000_000_000L) {
                val fps = statFrames * 1e9 / (now - statWindow)
                onStats(
                    Stats(
                        frames = frameCount.get(),
                        bytes = bytes,
                        encodeMs = encodeTotal / frameCount.get().coerceAtLeast(1) / 1_000_000,
                        fps = fps,
                        backend = Backend.JCODEC,
                        limitGeneration = limitGeneration.get().toInt(),
                        gear = legacyGear,
                    ),
                )
                statWindow = now
                statFrames = 0
            }
            next += frameNanos
            val waitMs = (next - System.nanoTime()) / 1_000_000
            if (waitMs > 0) Thread.sleep(waitMs) else next = System.nanoTime()
        }
    }

    private fun afterFrameSent() {
        frameCount.incrementAndGet()
        if (firstFrameNotified.compareAndSet(false, true)) onFirstFrame()
    }

    private fun startReader(conn: PcConnection, gen: Long) {
        reader = Thread({ readLoop(conn, gen) }, "airmirror-pc-reader").apply { isDaemon = true; start() }
    }

    private fun readLoop(conn: PcConnection, gen: Long) {
        try {
            while (running.get() && !sessionFailed.get()) {
                val frame = conn.receive() ?: break
                if (!handleReaderFrame(conn, frame)) break
            }
        } catch (_: Exception) {
            // 连接关闭/超时，交由发送循环收口并在 3 秒后重连
        } finally {
            releaseControl("error")
            if (running.get() && generation.get() == gen) sessionFailed.set(true)
        }
    }

    private fun handleReaderFrame(conn: PcConnection, frame: Protocol.Frame): Boolean {
        when (frame.type) {
            Protocol.Type.PING -> conn.send(Protocol.Frame(Protocol.Type.PONG, payload = frame.payload))
            Protocol.Type.PONG -> lastControlPongAt.set(System.nanoTime())
            Protocol.Type.CONTROL -> handleControlFrame(conn, frame.payload)
            // 文件帧独立会话处理：不经过控制状态机，未协商文件能力的老端不会收到这类帧。
            Protocol.Type.FILE -> fileTransfer?.onPayload(frame.payload)
            // 文本/剪贴板帧同样独立：不经过控制状态机，授权只看两个独立开关。
            Protocol.Type.TEXT -> handleTextPayload(conn, frame.payload)
            Protocol.Type.BYE -> return false
            else -> Unit
        }
        return true
    }

    private fun handleControlFrame(conn: PcConnection, payload: ByteArray) {
        // 接收端画质上限与暂停/恢复共用 CONTROL；上限载荷以 w= 开头，
        // 不能先按 SessionControl 解，否则会被当成未知操作静默丢弃。
        val payloadText = String(payload, Charsets.UTF_8)
        if (payloadText.startsWith("w=")) {
            applyQualityLimit(payloadText)
            return
        }
        val control = runCatching { ControlPacketCodec.decode(payload) }.getOrNull()
        if (control != null && control.direction == ControlPacketCodec.Direction.A2P) {
            handleA2PControl(conn, control)
            return
        }
        applySessionControl(conn, SessionControl.decode(payload))
    }

    private fun applySessionControl(conn: PcConnection, signal: SessionControl.Signal) {
        when (signal.op) {
            SessionControl.OP_PAUSE -> paused.set(true)
            SessionControl.OP_RESUME -> {
                paused.set(false)
                requestKeyFrames()
            }
            SessionControl.OP_SYNC -> requestKeyFrames()
            SessionControl.OP_AUDIO -> audioSender?.setEnabled(signal.allow)
            SessionControl.OP_TAKEOVER -> answerTakeover(conn, signal.from)
        }
    }

    /**
     * 接收端转来「另一台设备请求接管」：必须回一条 OP_TAKEOVER_RESULT，
     * 否则接收端要等满 60 秒才按超时保留旧会话（PRD FS-09）。
     */
    private fun answerTakeover(conn: PcConnection, from: String) {
        val who = from.trim().ifEmpty { "其他设备" }
        val allow = runCatching { takeoverDecider?.invoke(who) ?: false }.getOrDefault(false)
        val sent = runCatching {
            conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = SessionControl.takeoverResult(allow)))
        }.isSuccess
        if (!sent) {
            onStatus("「${who}」请求接管，但回执发送失败")
            return
        }
        if (allow) {
            onStatus("已同意「${who}」接管，结束本次投屏")
            // 当前就在读线程里，不能同步停掉自己；异步收口，让回执先落到对端。
            Thread({ stop() }, "airmirror-pc-takeover-stop").apply { isDaemon = true; start() }
        } else {
            onStatus("已拒绝「${who}」的接管请求，继续投屏")
        }
    }

    private fun requestKeyFrames() {
        ffmpegEncoder?.requestKeyFrame()
        encoder?.requestKeyFrame()
    }

    /**
     * A2P 控制帧：请求走异步授权，输入只在 ACTIVE 注入，停止与断线统一释放。
     * 未知 op 忽略，非法载荷已在 decode 处拒绝，不会走到这里。
     */
    private fun handleA2PControl(conn: PcConnection, packet: ControlPacketCodec.Packet) {
        when (packet.op) {
            ControlPacketCodec.OP_REQUEST -> handleControlRequest(conn, packet)
            ControlPacketCodec.OP_INPUT -> handleControlInput(packet)
            ControlPacketCodec.OP_STOP -> handleControlStop(packet)
            ControlPacketCodec.OP_DISPLAY_SWITCH -> handleDisplaySwitch(conn, packet)
            else -> Unit
        }
    }

    private fun handleControlRequest(conn: PcConnection, packet: ControlPacketCodec.Packet) {
        when (val decision = controlRouter.onRequest(packet, conn.secure)) {
            is PcControlRouter.Decision.Rejected -> {
                recordAudit(
                    ControlAuditLog.Kind.DENY,
                    packet.requestId,
                    decision.reply.reason,
                    decision.reply.reason,
                )
                sendControl(conn, decision.reply)
            }
            is PcControlRouter.Decision.Prompt -> promptControlRequest(conn, decision)
        }
    }

    private fun promptControlRequest(conn: PcConnection, decision: PcControlRouter.Decision.Prompt) {
        recordAudit(ControlAuditLog.Kind.REQUEST, decision.requestId)
        val handler = controlRequestHandler
        if (handler == null) {
            // 无授权处理器（CLI/headless）也必须走状态机：否则会话会停在 REQUESTED，
            // 后续请求变成 control_busy，且拒绝冷却不会生效。
            denyControlRequest(conn, decision)
            return
        }
        val request = PcControlRequest(
            requestId = decision.requestId,
            requesterName = decision.requesterName.ifBlank { "Android 设备" },
            source = "同一局域网会话",
        )
        handler(request, conn.secure) { choice ->
            completeControlRequest(conn, decision, request, choice)
        }
    }

    private fun denyControlRequest(conn: PcConnection, decision: PcControlRouter.Decision.Prompt) {
        val completed = controlRouter.complete(
            decision.requestId,
            decision.nonce,
            allow = false,
            reason = "denied",
        )
        recordAudit(
            ControlAuditLog.Kind.DENY,
            decision.requestId,
            completed.reply.reason.orEmpty(),
            completed.reply.reason.orEmpty(),
        )
        sendControl(conn, completed.reply)
    }

    private fun completeControlRequest(
        conn: PcConnection,
        decision: PcControlRouter.Decision.Prompt,
        request: PcControlRequest,
        choice: PcControlDecision,
    ) {
        val completed: PcControlRouter.Completed
        val reason: String
        synchronized(controlLock) {
            val desktopAvailable = WindowsInteractiveDesktop.isAvailable()
            val allow = choice == PcControlDecision.ALLOW && desktopAvailable
            reason = when {
                allow -> "ok"
                choice == PcControlDecision.DENY -> "denied"
                choice == PcControlDecision.TIMEOUT -> "timeout"
                else -> "desktop_locked"
            }
            completed = controlRouter.complete(
                decision.requestId,
                decision.nonce,
                allow,
                reason,
            )
            if (completed.activated) {
                // 新授权通过后才解除桌面中断闩锁：解锁不会让旧控制会话自动恢复注入。
                desktopLockWatch.markAuthorized()
                lastControlPongAt.set(System.nanoTime())
                // 必须在控制锁内发布“显示常驻条”，保证后续停止回调一定排在其后。
                controlActiveHandler?.invoke(decision.requestId, request.requesterName)
            }
        }
        recordAudit(
            if (completed.activated) ControlAuditLog.Kind.GRANT else ControlAuditLog.Kind.DENY,
            decision.requestId,
            reason,
            if (completed.activated) "" else reason,
        )
        sendControl(conn, completed.reply)
        if (!completed.activated) return
        // 授权后立即下发显示器列表，接收端据此决定是否展示切换入口。
        sendDisplayList(conn, decision.requestId)
    }

    private fun handleControlInput(packet: ControlPacketCodec.Packet) {
        if (controlRouter.acceptInput(packet)) {
            injectInput(packet)
        } else {
            // 未授权输入只计数，不注入；审计不写坐标。
            recordAudit(ControlAuditLog.Kind.INPUT_REJECTED, packet.requestId, "not_active")
        }
    }

    private fun handleControlStop(packet: ControlPacketCodec.Packet) {
        val stopped = synchronized(controlLock) { controlRouter.onStop(packet).isNotEmpty() }
        if (!stopped) return
        recordAudit(ControlAuditLog.Kind.STOP, packet.requestId, packet.reason)
        controlInjector.releaseAll()
        closeTextClipboardSession()
        controlStoppedHandler?.invoke(packet.reason)
    }

    private fun handleDisplaySwitch(conn: PcConnection, packet: ControlPacketCodec.Packet) {
        // 只在当前控制会话内接受切换；切换会递增采集代次并重建编码器。
        if (!controlRouter.session.canInject(ControlPacketCodec.Direction.A2P, packet.requestId)) return
        val index = packet.index ?: -1
        if (switchDisplay(index)) sendDisplayList(conn, packet.requestId)
    }

    /**
     * 文本/剪贴板帧入口（FR-17）。会话与控制状态机无关：控制已停止也不影响这里，
     * 但任何停止/断线/撤销路径都会先 [closeTextClipboardSession] 收口。
     */
    private fun handleTextPayload(conn: PcConnection, payload: ByteArray) {
        // 安全门（PRD §6.2）：文本/剪贴板属于控制类能力，明文会话一律拒绝——不建会话、不注入。
        if (!conn.secure) {
            rejectInsecureText(conn, payload)
            return
        }
        val session = synchronized(textClipboardLock) {
            textClipboardSession ?: newTextClipboardSession(conn).also { textClipboardSession = it }
        }
        session.onPayload(payload)
    }

    /** 明文会话拒绝：只回错误码与审计元数据，不回显任何正文。 */
    private fun rejectInsecureText(conn: PcConnection, payload: ByteArray) {
        val op: String
        val id: String
        when (val decoded = TextClipboardCodec.decode(payload)) {
            is TextClipboardCodec.Decoded.Ok -> when (val frame = decoded.frame) {
                is TextClipboardCodec.Frame.TextInput -> { op = TextClipboardCodec.OP_TEXT_INPUT; id = frame.id }
                is TextClipboardCodec.Frame.ClipboardSet -> { op = TextClipboardCodec.OP_CLIPBOARD_SET; id = frame.id }
                is TextClipboardCodec.Frame.Result -> { op = TextClipboardCodec.OP_RESULT; id = frame.id }
                is TextClipboardCodec.Frame.Clear -> { op = TextClipboardCodec.OP_CLEAR; id = frame.id }
            }
            is TextClipboardCodec.Decoded.Rejected -> { op = decoded.op; id = decoded.id }
            TextClipboardCodec.Decoded.Unknown -> { op = ""; id = "" }
        }
        val code = ControlErrorCode.INSECURE_SESSION.wire
        val kind = if (op == TextClipboardCodec.OP_CLIPBOARD_SET) {
            ControlAuditLog.Kind.CLIPBOARD_REJECTED
        } else {
            ControlAuditLog.Kind.TEXT_REJECTED
        }
        recordAudit(kind, TEXT_AUDIT_SESSION, "", code)
        val reply = TextClipboardCodec.encode(
            TextClipboardCodec.Frame.Result(id.ifEmpty { INSECURE_FALLBACK_ID }, false, code, 0)
        )
        runCatching { conn.send(Protocol.Frame(Protocol.Type.TEXT, payload = reply)) }
    }

    private fun newTextClipboardSession(conn: PcConnection): PcTextClipboardSession = PcTextClipboardSession(
        // 逐帧读取：会话中途关开关立即生效，不依赖握手时的快照。
        textAuthorized = { config.allowTextInput() },
        clipboardAuthorized = { config.allowClipboardSync() },
        send = { payload ->
            runCatching { conn.send(Protocol.Frame(Protocol.Type.TEXT, payload = payload)) }.isSuccess
        },
        injector = controlInjector,
        // 审计只带事件类型/计数/长度原因/结果码，正文与剪贴板内容不进日志。
        audit = { kind, count, reason, code ->
            recordAudit(kind, TEXT_AUDIT_SESSION, reason, code, count)
        },
    )

    /** 停止、断线、退出统一收口：清空去重缓存、限频窗口与已写入的剪贴板。 */
    private fun closeTextClipboardSession() {
        val session = synchronized(textClipboardLock) {
            textClipboardSession.also { textClipboardSession = null }
        }
        runCatching { session?.close() }
    }

    /** 用户关掉文本/剪贴板开关时调用：立即清空缓存与已写入的剪贴板。 */
    fun revokeTextClipboard() {
        val session = synchronized(textClipboardLock) { textClipboardSession }
        runCatching { session?.revoke() }
    }

    /** 归一化坐标直接交给注入器换算主屏像素，避免两端各算一遍。 */
    private fun injectInput(packet: ControlPacketCodec.Packet) {
        val direction = ControlPacketCodec.Direction.A2P
        val requestId = packet.requestId
        val button = if (packet.btn == "right") PcInputInjector.Button.RIGHT else PcInputInjector.Button.LEFT
        when (packet.kind) {
            ControlPacketCodec.InputKind.SCROLL -> {
                if (packet.action == ControlPacketCodec.InputAction.MOVE ||
                    packet.action == ControlPacketCodec.InputAction.DOWN
                ) {
                    val dy = packet.dy ?: 0
                    if (dy != 0) controlInjector.mouseWheel(direction, requestId, dy)
                }
            }
            ControlPacketCodec.InputKind.ZOOM -> {
                if (packet.action == ControlPacketCodec.InputAction.MOVE ||
                    packet.action == ControlPacketCodec.InputAction.DOWN
                ) {
                    val dy = packet.dy ?: 0
                    if (dy != 0) controlInjector.mouseZoom(direction, requestId, dy)
                }
            }
            ControlPacketCodec.InputKind.KEY -> {
                controlInjector.keyShortcut(direction, requestId, packet.btn)
            }
            else -> when (packet.action) {
                ControlPacketCodec.InputAction.DOWN -> {
                    packet.x?.let { x ->
                        packet.y?.let { y -> controlInjector.mouseMoveNormalized(direction, requestId, x, y) }
                    }
                    controlInjector.mousePress(direction, requestId, button)
                }
                ControlPacketCodec.InputAction.MOVE -> packet.x?.let { x ->
                    packet.y?.let { y -> controlInjector.mouseMoveNormalized(direction, requestId, x, y) }
                }
                ControlPacketCodec.InputAction.UP, ControlPacketCodec.InputAction.CANCEL ->
                    controlInjector.mouseRelease(direction, requestId, button)
                else -> Unit
            }
        }
    }

    private fun sendControl(conn: PcConnection, packet: ControlPacketCodec.Packet) {
        runCatching { conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = packet.encode())) }
            .onFailure { onStatus("控制应答发送失败") }
    }

    /** 下发显示器数量与当前索引；只有一台时接收端不应展示切换入口。 */
    private fun sendDisplayList(conn: PcConnection, requestId: String) {
        val packet = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_DISPLAY_LIST,
            direction = ControlPacketCodec.Direction.A2P,
            requestId = requestId,
            count = displayCount(),
            current = displayIndex.coerceAtLeast(0),
        )
        sendControl(conn, packet)
    }

    /** 控制审计只写元数据；未配置目录时整段跳过，CLI 与单测不落盘。 */
    private fun recordAudit(
        kind: ControlAuditLog.Kind,
        requestId: String,
        reason: String = "",
        errorCode: String = "",
        count: Long = 1,
    ) {
        val log = auditLog ?: return
        log.append(
            ControlAuditLog.Entry(
                timestampMs = System.currentTimeMillis(),
                sessionId = requestId,
                direction = "a2p",
                kind = kind,
                count = count,
                reason = reason,
                errorCode = errorCode,
            ),
        )
    }

    /** 停止、断线、退出统一入口：状态机收口 + 释放按键，避免卡键。 */
    private fun releaseControl(reason: String) {
        controlInjector.releaseAll()
        val requestId = synchronized(controlLock) { controlRouter.release(reason) }
        // 文本/剪贴板会话一并收口：缓存与已写入的剪贴板不得跨会话残留。
        closeTextClipboardSession()
        if (requestId.isNotEmpty()) {
            recordAudit(ControlAuditLog.Kind.STOP, requestId, reason)
            controlStoppedHandler?.invoke(reason)
        }
    }

    /**
     * 接收端画质上限（`w=...&h=...&fps=...&br=...`）。只接收有效宽高；
     * 变化时停掉当前 FFmpeg 编码器，runFfmpeg 外层会按新参数重建并重发 CONFIG。
     */
    private fun applyQualityLimit(text: String) {
        val fields = text.split('&').mapNotNull {
            val key = it.substringBefore('=', "")
            if (key.isEmpty() || !it.contains('=')) null else key to it.substringAfter('=')
        }.toMap()
        val width = fields["w"]?.toIntOrNull() ?: 0
        val height = fields["h"]?.toIntOrNull() ?: 0
        if (width <= 0 || height <= 0) return
        // 接收端上限只能往下压，不能把本机采集配置往上抬：本机 --fps 30 时
        // 接收端声明 1080p60 也仍按 30 发，避免为了“达标”反而超采。
        val cappedWidth = minOf(width, config.width)
        val cappedHeight = minOf(height, config.height)
        val fps = (fields["fps"]?.toIntOrNull() ?: 0).coerceIn(1, config.fps)
        val bitrate = (fields["br"]?.toIntOrNull() ?: 0).coerceIn(300, 100_000)
        if (cappedWidth == limitWidth && cappedHeight == limitHeight && fps == limitFps && bitrate == limitBitrate) return
        limitWidth = cappedWidth
        limitHeight = cappedHeight
        limitFps = fps
        limitBitrate = bitrate
        limitGeneration.incrementAndGet()
        onStatus("接收端画质上限 ${cappedWidth}x${cappedHeight}@$fps ${bitrate}kbps（降档来源=接收端上限），重建编码器")
        ffmpegEncoder?.stop()
    }
}
