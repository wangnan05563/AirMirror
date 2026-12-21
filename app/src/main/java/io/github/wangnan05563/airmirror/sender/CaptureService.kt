package io.github.wangnan05563.airmirror.sender

import android.annotation.TargetApi
import android.app.Notification
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.view.WindowManager
import io.github.wangnan05563.airmirror.crossnet.CrossNetLinkRegistry
import io.github.wangnan05563.airmirror.device.CodecProbe
import io.github.wangnan05563.airmirror.device.DeviceProbe
import io.github.wangnan05563.airmirror.device.EncodeProfile
import io.github.wangnan05563.airmirror.device.NetworkBand
import io.github.wangnan05563.airmirror.device.QualityNote
import io.github.wangnan05563.airmirror.device.QualityTier
import io.github.wangnan05563.airmirror.device.QualityTiers
import io.github.wangnan05563.airmirror.dlna.localIpv4
import io.github.wangnan05563.airmirror.error.ErrorNotice
import io.github.wangnan05563.airmirror.media.AudioEncoder
import io.github.wangnan05563.airmirror.media.AudioFormat
import io.github.wangnan05563.airmirror.media.CodecChoice
import io.github.wangnan05563.airmirror.media.VideoCodec
import io.github.wangnan05563.airmirror.media.VideoEncoder
import io.github.wangnan05563.airmirror.net.ServiceLocator
import io.github.wangnan05563.airmirror.net.StreamConnection
import io.github.wangnan05563.airmirror.p2a.P2ACaptureLifecycle
import io.github.wangnan05563.airmirror.p2a.P2ACaptureState
import io.github.wangnan05563.airmirror.p2a.P2AControlInbox
import io.github.wangnan05563.airmirror.p2a.P2AFgsPolicy
import io.github.wangnan05563.airmirror.p2a.P2AForegroundNotification
import io.github.wangnan05563.airmirror.p2a.P2APermissionWizard
import io.github.wangnan05563.airmirror.p2a.P2ARouteEvent
import io.github.wangnan05563.airmirror.perf.AvSync
import io.github.wangnan05563.airmirror.protocol.Auth
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Limit
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Resume
import io.github.wangnan05563.airmirror.protocol.SessionControl
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread
import io.github.wangnan05563.airmirror.privacy.Redactor

/** 发送端最近一次投屏的结论文案，界面轮询取用；空串表示没有异常。 */
object SenderReport {
    @Volatile
    var last: String = ""

    /** 成功建立会话后的画质说明（如「已按 1080p60 投屏 · 对方上限」）；会话结束即清空 */
    @Volatile
    var quality: String = ""
}

/** 发送端控制播放（PRD FS-09 步骤 1）：暂停只停送帧，编码器保持热态，恢复时补一个关键帧。 */
object SenderControl {
    @Volatile
    var paused: Boolean = false

    /** 镜像是否带声音（PRD FS-01 参数「音频」，默认开启）；关掉后只送画面 */
    @Volatile
    var audio: Boolean = true

    /** 当前发送端收到的接管请求（PRD FS-09 步骤 4）；空串表示没有待处理请求 */
    @Volatile
    var takeoverFrom: String = ""

    /** 界面展示倒计时用；到点仍未表态由接收端按 60 秒超时拒绝 */
    @Volatile
    var takeoverDeadline: Long = 0L

    private val takeoverAnswer = java.util.concurrent.atomic.AtomicReference<Boolean?>(null)

    fun requestTakeover(from: String, deadline: Long) {
        takeoverAnswer.set(null)
        takeoverDeadline = deadline
        takeoverFrom = from
    }

    /** 用户点了「让出」或「拒绝」；界面立即收起提示，由采集循环把回答发回接收端。 */
    fun answerTakeover(allow: Boolean) {
        takeoverFrom = ""
        takeoverDeadline = 0L
        takeoverAnswer.set(allow)
    }

    fun takeTakeoverAnswer(): Boolean? = takeoverAnswer.getAndSet(null)

    fun clearTakeover() {
        takeoverFrom = ""
        takeoverDeadline = 0L
        takeoverAnswer.set(null)
    }
}

/**
 * 发送端前台服务：MediaProjection 采集 → H.264 硬编码 → 私有通道发送。
 * 音频、触摸注入与弱网重连不在 M0 范围。
 *
 * MediaProjection 自 API 21 才有；入口 [io.github.wangnan05563.airmirror.ui.SenderActivity] 已按版本拦截，
 * 4.4 上不会走到这里。
 */
@TargetApi(Build.VERSION_CODES.LOLLIPOP)
class CaptureService : Service() {

    @Volatile
    private var running = false

    /** P2A 反向视频会话：通知文案/前台服务口径与 A2P 区分。 */
    @Volatile
    private var p2a = false

    private var captureLifecycle: P2ACaptureLifecycle? = null
    private var p2aControlListener: P2AControlInbox.Listener? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var worker: Thread? = null
    private var peerReader: Thread? = null
    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var encoder: VideoEncoder? = null

    /** 工作线程与主线程（ACTION_STOP / onDestroy）都会读写 */
    @Volatile
    private var connection: StreamConnection? = null
    private var p2aSendExecutor: java.util.concurrent.ExecutorService? = null

    /** 对端读线程发现断链后置位，主循环据此进入 30 秒恢复流程（PRD FS-10） */
    @Volatile
    private var peerGone = false

    /** 重连后的画质回档：先低一档，10 秒内回到协商档位 */
    private val recoveryQuality = RecoveryQuality()

    /** 主线程排程：通知文案的延迟重置要有个不会被服务停止丢掉的队列 */
    private val main = Handler(Looper.getMainLooper())

    /**
     * 通知文案的事件号：延迟把「已恢复投屏」重置回常态时用它确认期间没有新事件，
     * 否则会把刚写上的「连接中断」又盖回「传输中」。
     */
    private val noticeEpoch = java.util.concurrent.atomic.AtomicInteger(0)

    /** 发现时的服务名与本次会话的本地地址：切换 Wi-Fi 后要按服务名重新解析，不能用旧地址硬连 */
    private var serviceName = ""
    private var sessionLocalIp = ""

    /** 采集源尺寸与 dpi，重建编码器时要用，不能只在首次开流时记住 */
    private var sourceWidth = 0
    private var sourceHeight = 0
    private var densityDpi = 0

    @Volatile
    private var ownCeiling: QualityTier = QualityTier.FHD60

    @Volatile
    private var band: NetworkBand = NetworkBand.UNKNOWN

    @Volatile
    private var peerCeiling: Limit.Ceiling = Limit.empty()

    /**
     * 本次会话实际在用的编码（PRD 8.7）。默认 H.264：对端没上报过硬解能力时，
     * 任何一帧都不该用 H.265 发出去，否则老接收端只会收到一条解不出来的码流。
     */
    @Volatile
    private var videoCodec: VideoCodec = VideoCodec.AVC

    /** H.265 硬件编码器本次会话运行时报错后不再重选，后续协商固定回 H.264。 */
    private var hevcRuntimeFailed = false

    @Volatile
    private var yielded = false

    /** 系统声音采集线程与它的结论文案（PRD FS-01「持续发送画面与音频」） */
    private var audioThread: Thread? = null

    /** 录音句柄由服务持有释放：断线重连要能换一条新的采集流水线 */
    private var audioRecord: AudioRecord? = null

    @Volatile
    private var audioStop = false

    @Volatile
    private var audioNote = ""

    /** 对端握手时认了音频能力，才去开采集——老接收端不认就别白占一个录音权限 */
    @Volatile
    private var peerAcceptsAudio = false

    private var displayManager: DisplayManager? = null

    /** 本机的长期身份密钥（T06827）：每次 AUTH 都要用它对本次握手转录签名，首次用到时才生成落盘。 */
    private val identityKey: io.github.wangnan05563.airmirror.protocol.DeviceIdentity.Key by lazy {
        io.github.wangnan05563.airmirror.pairing.DeviceStore(this).deviceIdentity()
    }

    /** 有临时公钥可绑就带上持有证明；老接收端（没交换 keyShare）时 challenge 为 null，这一条按无身份发出。 */
    private fun authPayload(
        conn: StreamConnection,
        deviceId: String,
        credential: String,
        resume: Boolean,
    ): ByteArray = Auth.request(
        deviceId,
        credential,
        resume = resume,
        identity = identityKey,
        challenge = conn.identityChallenge(deviceId),
    )

    /** 手机旋转时交换采集宽高并重建编码器，大屏才能跟着换方向（PRD FS-08 步骤 2）。 */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != android.view.Display.DEFAULT_DISPLAY) return
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            val width = metrics.widthPixels and 0xFFFFFFFE.toInt()
            val height = metrics.heightPixels and 0xFFFFFFFE.toInt()
            if (width == sourceWidth && height == sourceHeight) return
            Log.i(TAG, "display rotated: ${sourceWidth}x$sourceHeight -> ${width}x$height")
            sourceWidth = width
            sourceHeight = height
            reconfigure.set(true)
        }
    }

    private val reconfigure = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 接收端换了解码器流水线时会请求关键帧；编码器只能在采集线程上操作，所以先置位再由循环消费。 */
    private val syncRequested = java.util.concurrent.atomic.AtomicBoolean(false)

    /** 会话收尾有「停止命令」和「cleanup」两条路，只让第一条把 BYE 发出去，免得第二条得到 Broken pipe。 */
    private val byeSent = java.util.concurrent.atomic.AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * BYE 必须离开主线程再发：主线程上的 socket 写会被系统拦成 NetworkOnMainThreadException，
     * 异常又被 runCatching 吞掉，对端只看到断链，于是把「用户主动停止」当成意外中断、白等 30 秒。
     * 停止命令与 onDestroy 都在主线程，这里统一切到后台并把发送等完，保证 BYE 先于 close 落地。
     */
    private fun sendBye(conn: StreamConnection) {
        if (!byeSent.compareAndSet(false, true)) return
        val send = Runnable {
            runCatching { conn.send(Protocol.Frame(Protocol.Type.BYE)) }
                .onFailure { Log.w(TAG, "bye failed: ${it.javaClass.simpleName}: ${Redactor.throwable(it)}") }
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            send.run()
            return
        }
        thread(name = "airmirror-bye") { send.run() }.join(BYE_JOIN_MS)
    }

    /** P2A 撤销/系统回收时广播 control_stop；主线程写 socket 会抛 NetworkOnMainThreadException，必须切后台。 */
    private fun broadcastControlStop(reason: String) {
        val conn = connection ?: return
        val payload = runCatching {
            ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_STOP,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = P2AControlInbox.activeRequestId.ifBlank { "projrevoked000001" },
                reason = reason,
            ).encode()
        }.getOrNull() ?: return
        val send = Runnable {
            runCatching { conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = payload)) }
                .onFailure { Log.w(TAG, "control_stop failed: ${Redactor.throwable(it)}") }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            thread(name = "airmirror-control-stop") { send.run() }.join(BYE_JOIN_MS)
        } else {
            send.run()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // 仅 debuggable 构建生效的验收注入：系统 UI 不提供录屏停止 chip 的设备上，
        // 由 adb 触发 MediaProjection.stop() 走真实的 MediaProjection.Callback.onStop 回调链路。
        if (intent?.action == ACTION_DEBUG_REVOKE_PROJECTION) {
            if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
                Log.i(TAG, "debug revoke projection requested")
                projection?.stop()
            }
            return START_NOT_STICKY
        }
        if (intent == null || intent.action == ACTION_STOP) {
            // 主动停止必须在这里把 BYE 写出去：走到 onDestroy 时工作线程可能已经把连接关了，
            // 大屏就会把「用户主动停止」误判成断线并进入 30 秒恢复窗口
            connection?.let(::sendBye)
            stopSelf()
            return START_NOT_STICKY
        }
        val host = intent.getStringExtra(EXTRA_HOST)
        val port = intent.getIntExtra(EXTRA_PORT, -1)
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        @Suppress("DEPRECATION")
        val resultData = intent.getParcelableExtra<Intent>(EXTRA_RESULT_DATA)
        val crossNetToken = intent.getStringExtra(EXTRA_CROSS_NET_TOKEN)
        // 跨网没有 host/port，只有一条已经在进程内打通的隧道；token 取不到就是链路已失效
        val tunnel = crossNetToken?.let { CrossNetLinkRegistry.take(it)?.link }
        if (crossNetToken != null && tunnel == null) {
            Log.w(TAG, "cross-net link expired before service start")
            SenderReport.last = "跨网连接已失效，请重新扫码"
            stopSelf()
            return START_NOT_STICKY
        }
        if (tunnel == null && (host == null || port <= 0)) {
            Log.w(TAG, "missing capture parameters")
            stopSelf()
            return START_NOT_STICKY
        }
        if (resultData == null) {
            Log.w(TAG, "missing capture permission")
            tunnel?.close()
            stopSelf()
            return START_NOT_STICKY
        }
        p2a = intent.getBooleanExtra(EXTRA_P2A, false)
        if (p2a) {
            P2AFgsPolicy.denial(this, projectionGranted = true)?.let { code ->
                Log.w(TAG, "P2A foreground service denied: $code")
                SenderReport.last = code
                stopSelf()
                return START_NOT_STICKY
            }
        }
        if (!startForegroundCompat()) {
            Log.w(TAG, "startForeground failed")
            SenderReport.last = P2AFgsPolicy.FOREGROUND_SERVICE_DENIED
            stopSelf()
            return START_NOT_STICKY
        }
        if (p2a) {
            val lifecycle = P2ACaptureLifecycle(object : P2ACaptureLifecycle.Listener {
                override fun onState(state: P2ACaptureState) = Unit

                override fun onStopCapture() {
                    running = false
                }

                override fun onStopBroadcast(reason: String) {
                    broadcastControlStop(reason)
                }
            })
            captureLifecycle = lifecycle
            val controlListener = object : P2AControlInbox.Listener {
                override fun onRequest(event: P2ARouteEvent.Request) = Unit
                override fun onResult(event: P2ARouteEvent.Result) = Unit

                override fun onStop(reason: String) = Unit

                override fun onRevoked(reason: String) {
                    lifecycle.stop(reason)
                }

                override fun onLock(reason: String) {
                    lifecycle.onBackgroundOrLock()
                }
            }
            p2aControlListener = controlListener
            P2AControlInbox.listener = controlListener
            registerP2AScreenReceiver()
            lifecycle.requestConsent(activityForeground = true)
            lifecycle.onForegroundReady()
        }
        running = true
        byeSent.set(false)
        val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID).orEmpty()
        val credential = intent.getStringExtra(EXTRA_CREDENTIAL).orEmpty()
        val serviceName = intent.getStringExtra(EXTRA_SERVICE_NAME).orEmpty()
        worker = thread(name = "airmirror-capture") {
            runSession(
                host = host.orEmpty(),
                port = port,
                grant = CaptureGrant(resultCode, resultData),
                deviceId = deviceId,
                credential = credential,
                serviceName = serviceName,
                tunnel = tunnel,
            )
        }
        return START_NOT_STICKY
    }

    /** 交凭据并等接收端表态；被拒时把原因回写界面，一帧都不推。 */
    private fun authorize(conn: StreamConnection, deviceId: String, credential: String): Boolean {
        // 14.1「投屏码校验：提交到结果 ≤1 秒」的取样点，含网络往返与接收端判定
        val sentAt = System.nanoTime()
        conn.send(Protocol.Frame(Protocol.Type.AUTH, payload = authPayload(conn, deviceId, credential, resume = false)))
        // 首次授权可能停在大屏的人工确认上（空凭据最长等 60 秒），不能套续会那 4 秒；
        // 但也必须有上限：大屏进程挂死时无限等会让这条采集线程永远卡在 receive 上，
        // 用户在界面上点停止也收不回来（worker.join 超时后线程仍挂着，只能杀进程）。
        conn.setReadTimeout(AUTH_TIMEOUT_MS)
        val reply = try {
            conn.receive()
        } catch (e: Exception) {
            Log.w(TAG, "credential check failed: ${Redactor.throwable(e)}")
            null
        } finally {
            runCatching { conn.setReadTimeout(0) }
        }
        if (reply == null || reply.type != Protocol.Type.AUTH_RESULT) {
            Log.w(TAG, "credential check timed out after ${(System.nanoTime() - sentAt) / 1_000_000}ms")
            SenderReport.last = "接收端未应答授权"
            return false
        }
        val result = Auth.parseResult(reply.payload)
        Log.i(
            TAG,
            "credential check ${(System.nanoTime() - sentAt) / 1_000_000}ms accepted=${result.accepted}",
        )
        SenderReport.last = when {
            result.accepted -> ""
            result.reason.isBlank() -> ErrorNotice.textFor(ErrorNotice.Cause.REFUSED_BY_USER)
            else -> ErrorNotice.textFor(ErrorNotice.causeOfLegacyReason(result.reason))
        }
        return result.accepted
    }

    private fun setupP2AControl(conn: StreamConnection) {
        if (!p2a) return
        // P2A 反向控制走同一条已加密的视频连接：授权结果/停止原因原路回 PC。
        // 授权按钮在 UI 线程，socket 写必须挪到控制线程，否则 NetworkOnMainThreadException。
        val executor = p2aSendExecutor ?: java.util.concurrent.Executors
            .newSingleThreadExecutor { r -> Thread(r, "airmirror-p2a-control").apply { isDaemon = true } }
            .also { p2aSendExecutor = it }
        P2AControlInbox.sender = { payload ->
            executor.execute {
                runCatching { conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = payload)) }
                    .onFailure { Log.w(TAG, "p2a control send failed: ${Redactor.throwable(it)}") }
            }
        }
    }

    private fun registerProjectionCallback(mediaProjection: MediaProjection, p2aMode: Boolean) {
        mediaProjection.registerCallback(
            object : MediaProjection.Callback() {
                override fun onStop() {
                    if (p2aMode && captureLifecycle?.onProjectionRevoked() == true) return
                    running = false
                }
            },
            // 必须显式给主线程 Looper：registerCallback 传 null 会用「当前线程」，
            // 而这条采集线程没有 Looper，运行到这一步会直接抛「Can't create handler」把投屏打断
            Handler(Looper.getMainLooper()),
        )
    }

    /** 录屏授权句柄：resultCode 与 data 必须成对使用，绑定成一个参数，调用方没法只传一半。 */
    private data class CaptureGrant(val resultCode: Int, val data: Intent)

    private fun runSession(
        host: String,
        port: Int,
        grant: CaptureGrant,
        deviceId: String,
        credential: String,
        serviceName: String,
        tunnel: io.github.wangnan05563.airmirror.crossnet.UdpTunnel?,
    ) {
        try {
            SenderReport.last = ""
            SenderReport.quality = ""
            SenderControl.paused = false
            SenderControl.clearTakeover()
            yielded = false
            hevcRuntimeFailed = false
            peerGone = false
            syncRequested.set(false)
            recoveryQuality.stop()
            this.serviceName = serviceName
            // 先握手、先授权，通过后才开始采集屏幕：被拒时不该已经在录屏（PRD 14.4 最小采集）
            val conn = openConnection(host, port, deviceId, credential, tunnel)
            connection = conn
            sessionLocalIp = localIpv4().orEmpty()
            setupP2AControl(conn)

            val manager = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val mediaProjection = manager.getMediaProjection(grant.resultCode, grant.data)
                ?: throw IllegalStateException("MediaProjection denied")
            projection = mediaProjection
            registerProjectionCallback(mediaProjection, p2a)

            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(metrics)
            sourceWidth = metrics.widthPixels and 0xFFFFFFFE.toInt()
            sourceHeight = metrics.heightPixels and 0xFFFFFFFE.toInt()
            densityDpi = metrics.densityDpi
            ownCeiling = DeviceProbe.policy(this).maxTier
            band = DeviceProbe.band(this)
            peerCeiling = awaitCeiling(conn)
            chooseCodec()
            if (!negotiatedTier().isUsable) {
                SenderReport.last = ErrorNotice.textFor(ErrorNotice.Cause.DECODE_UNSUPPORTED)
                return
            }
            SenderReport.quality = qualityText()
            watchPeer(conn)
            displayManager = (getSystemService(DISPLAY_SERVICE) as DisplayManager).also {
                // 采集线程没有 Looper：与 MediaProjection.Callback 一样显式切回主线程，
                // 否则旋转回调可能在无 Looper 的调用线程上注册失败或收不到。
                it.registerDisplayListener(displayListener, Handler(Looper.getMainLooper()))
            }

            openEncoder(mediaProjection, currentProfile())
            captureLifecycle?.markCapturing()
            startAudio(mediaProjection, conn)

            val live = LiveSession(conn, host, port, mediaProjection, tunnel, deviceId)
            while (running) {
                // 断链后先续会再继续送帧；续不上已经把结论文案写好，直接收尾
                if (peerGone) {
                    if (!resumeAfterGone(live)) break
                    continue
                }
                // 用户在大屏外的手机界面上选择了让出/拒绝（PRD FS-09 步骤 4）
                handleTakeoverAnswer(live.conn)
                handlePauseChange(live)
                handleAudioSwitch(live)
                handleRecoveryQuality()
                handleSyncRequest()
                if (reconfigure.getAndSet(false)) restartEncoder()
                try {
                    sendFrames(live)
                } catch (e: VideoEncoder.Failure) {
                    if (!fallbackFromHevc(e, live)) throw e
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "capture session ended: ${e.javaClass.simpleName}: ${Redactor.throwable(e)}")
            if (SenderReport.last.isEmpty()) {
                SenderReport.last = ErrorNotice.textFor(
                    if (e is VideoEncoder.Failure) ErrorNotice.Cause.DEVICE_UNSUPPORTED
                    else ErrorNotice.Cause.UNREACHABLE,
                )
            }
        } finally {
            cleanup()
            stopSelf()
        }
    }

    /** 会话中会换的连接、地址与计数：拆出去后每段逻辑只碰需要的那几项。 */
    private class LiveSession(
        var conn: StreamConnection,
        var host: String,
        var port: Int,
        val mediaProjection: MediaProjection,
        val tunnel: io.github.wangnan05563.airmirror.crossnet.UdpTunnel?,
        val deviceId: String,
    ) {
        var sentFrames = 0
        var lastOutputAt = System.currentTimeMillis()
        var pauseApplied = SenderControl.paused
        var audioWanted = SenderControl.audio
        var delivered = true
    }

    /** 断链后的续会；返回 false 表示续不上，调用方收尾退出。 */
    private fun resumeAfterGone(live: LiveSession): Boolean {
        if (live.tunnel != null) {
            // 跨网链路断开后旧 NAT 映射已失效，重新打洞需要新会话；让用户重新扫码，
            // 不用局域网那套「解析服务名」的续会逻辑，避免假装在恢复
            SenderReport.last = "跨网连接已断开，请重新扫码"
            return false
        }
        val resumed = recover(live.conn, live.host, live.port, live.deviceId) ?: return false
        live.conn = resumed.conn
        connection = resumed.conn
        live.host = resumed.host
        live.port = resumed.port
        watchPeer(live.conn)
        // 声音线程绑的是上一条连接，重连后不换过来就只剩哑巴画面
        restartAudio(live.mediaProjection, live.conn)
        live.pauseApplied = SenderControl.paused
        if (live.pauseApplied) {
            sendOrGone(live.conn, Protocol.Frame(Protocol.Type.CONTROL, payload = SessionControl.pause()))
        }
        return true
    }

    /** 用户在大屏外的手机界面上选择了让出/拒绝（PRD FS-09 步骤 4）。 */
    private fun handleTakeoverAnswer(conn: StreamConnection) {
        SenderControl.takeTakeoverAnswer()?.let { allow ->
            Log.i(TAG, "takeover answer allow=$allow")
            sendOrGone(conn, Protocol.Frame(Protocol.Type.CONTROL, payload = SessionControl.takeoverResult(allow)))
            if (allow) {
                yielded = true
                SenderReport.quality = "已让出投屏"
            } else {
                SenderReport.quality = qualityText()
            }
        }
    }

    /** 暂停开关变化：告知大屏并换文案；恢复后补一个关键帧，解码器才继续出画。 */
    private fun handlePauseChange(live: LiveSession) {
        if (SenderControl.paused == live.pauseApplied) return
        live.pauseApplied = SenderControl.paused
        val payload = if (live.pauseApplied) SessionControl.pause() else SessionControl.resume()
        sendOrGone(live.conn, Protocol.Frame(Protocol.Type.CONTROL, payload = payload))
        SenderReport.quality = if (live.pauseApplied) {
            "已暂停投屏 · 大屏保留最后一帧"
        } else {
            qualityText()
        }
        // 恢复后解码器需要关键帧才能继续出画，否则会等下一个自然 IDR
        if (!live.pauseApplied) runCatching { encoder?.requestKeyFrame() }
    }

    /** 投屏中拨声音开关（PRD FS-01 参数「音频」）：真的收放采集通道并告知大屏。 */
    private fun handleAudioSwitch(live: LiveSession) {
        if (SenderControl.audio == live.audioWanted) return
        // 只停发送会让大屏在 1 秒后误报「声音被占用」
        live.audioWanted = SenderControl.audio
        Log.i(TAG, "audio switch -> ${live.audioWanted}")
        sendOrGone(live.conn, Protocol.Frame(Protocol.Type.CONTROL, payload = SessionControl.audio(live.audioWanted)))
        if (live.audioWanted) {
            startAudio(live.mediaProjection, live.conn)
        } else {
            stopAudio()
            audioNote = "已按要求关闭声音投屏"
        }
        SenderReport.quality = qualityText()
    }

    /** 降档保底到期：恢复原档位并重开编码器。 */
    private fun handleRecoveryQuality() {
        if (!recoveryQuality.tick()) return
        Log.i(TAG, "recovery quality restored to ${recoveryQuality.fullTier().label}")
        SenderReport.quality = qualityText()
        reconfigure.set(true)
    }

    /** 对端要求补关键帧：只记「收到了」不够，真正的证据是随后这一帧 IDR 有没有出去。 */
    private fun handleSyncRequest() {
        if (!syncRequested.getAndSet(false)) return
        val encoderHere = encoder
        Log.i(TAG, "sync requested, encoder=${if (encoderHere == null) "null" else "alive"}")
        runCatching { encoderHere?.requestKeyFrame() }
            .onFailure { Log.w(TAG, "sync frame request failed: ${Redactor.throwable(it)}") }
    }

    /** 取一帧就发一帧；没有输出时空转等待，暂停期间取而不发，避免缓冲堆满。 */
    private fun sendFrames(live: LiveSession) {
        val videoEncoder = encoder
        if (videoEncoder == null) {
            Thread.sleep(20)
            return
        }
        val frames = videoEncoder.drain()
        if (frames.isEmpty()) {
            val now = System.currentTimeMillis()
            if (now - live.lastOutputAt >= 5_000) {
                Log.w(TAG, "no encoder output for ${now - live.lastOutputAt}ms (sent=${live.sentFrames})")
                live.lastOutputAt = now
            }
            Thread.sleep(4)
            return
        }
        live.lastOutputAt = System.currentTimeMillis()
        // 暂停期间继续取帧但丢弃，避免编码器缓冲堆满、恢复时一次性涌出
        if (live.pauseApplied) return
        live.delivered = true
        for (frame in frames) {
            if (!sendVideoFrame(live, videoEncoder, frame)) break
        }
    }

    private fun sendVideoFrame(live: LiveSession, videoEncoder: VideoEncoder, frame: VideoEncoder.Encoded): Boolean {
        val flags = when {
            frame.config -> Protocol.Flags.CONFIG or hevcFlag(videoEncoder.codec)
            frame.keyFrame -> Protocol.Flags.KEY_FRAME
            else -> 0
        }
        if (!sendOrGone(live.conn, Protocol.Frame(Protocol.Type.VIDEO, flags = flags, ptsUs = frame.ptsUs, payload = frame.data))) {
            live.delivered = false
            return false
        }
        live.sentFrames++
        if (live.sentFrames == 1 || live.sentFrames % 60 == 0) logSent(live, frame)
        return true
    }

    private fun logSent(live: LiveSession, frame: VideoEncoder.Encoded) {
        // 帧时间戳即采集时刻（nanoTime 基准），这里的差值就是「采集→编码出帧」。
        // 编码配置帧的 pts 是 0，不参与计算，否则报出一个假的上亿毫秒
        val lagText = if (frame.ptsUs > 0L) {
            " encode+${(System.nanoTime() / 1_000 - frame.ptsUs) / 1_000}ms"
        } else {
            ""
        }
        Log.i(
            TAG,
            "sent ${live.sentFrames} frames, last=${frame.data.size}B key=${frame.keyFrame} config=${frame.config}$lagText",
        )
    }

    /**
     * 系统声音采集（PRD FS-01「持续发送画面与音频」）。
     *
     * 采不到声音不终止会话：按 PRD 异常表「系统禁止采集内部音频 → 画面继续，不中断会话」收口，
     * 只把原因写在发送端界面上，让人知道现在投的是哑巴画面而不是链路坏了。
     */
    private fun startAudio(projection: MediaProjection, conn: StreamConnection) {
        if (!peerAcceptsAudio) {
            Log.i(TAG, "audio skipped: peer did not take the audio capability")
            return
        }
        if (!SenderControl.audio) {
            audioNote = "已按要求关闭声音投屏"
            SenderReport.quality = qualityText()
            return
        }
        when (val opened = SystemAudio.open(projection, SystemAudio.hasPermission(this))) {
            is SystemAudio.Opened.NoPermission -> {
                audioNote = ErrorNotice.textFor(ErrorNotice.Cause.PERMISSION_AUDIO)
                Log.w(TAG, "audio skipped: RECORD_AUDIO not granted")
            }

            is SystemAudio.Opened.Unsupported -> {
                audioNote = ErrorNotice.textFor(ErrorNotice.Cause.AUDIO_UNAVAILABLE)
                Log.i(TAG, "audio unsupported: ${opened.reason}")
            }

            is SystemAudio.Opened.Failed -> {
                audioNote = ErrorNotice.textFor(ErrorNotice.Cause.AUDIO_UNAVAILABLE)
                Log.w(TAG, "audio open failed: ${opened.reason}")
            }

            is SystemAudio.Opened.Ready -> {
                audioNote = ""
                val record = opened.record
                val spec = opened.spec
                val via = opened.via
                audioStop = false
                audioRecord = record
                audioThread = thread(name = "airmirror-audio") { runAudio(record, spec, via, conn) }
            }
        }
        SenderReport.quality = qualityText()
    }

    /**
     * 停掉声音采集：断线重连（连接已换）与收尾都要先停这一路。
     * 录音句柄在这里统一释放，采集线程只负责不再往外发。
     */
    private fun stopAudio() {
        audioStop = true
        audioThread?.let {
            runCatching { it.interrupt() }
            runCatching { it.join(500) }
        }
        audioThread = null
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    /** 重连后连接换了新的，旧线程绑在死连接上，必须换一条采集流水线（PRD FS-10 恢复后画面与音频都要回来）。 */
    private fun restartAudio(projection: MediaProjection, conn: StreamConnection) {
        stopAudio()
        startAudio(projection, conn)
    }

    /**
     * 采集 → AAC 编码 → AUDIO 帧。时间戳起点取当前 nanoTime，与画面编码器同一基准，
     * 大屏才可能拿音频主时钟给画面对表（PRD FR-09）。
     */
    /** 音频循环的可变状态：编码器可能被重新对表替换，sent 与静默判定也随之推进。 */
    private class AudioLoop(
        var encoder: AudioEncoder,
        var sent: Int,
        var lastSampleAt: Long,
        var interrupted: Boolean,
    )

    private fun runAudio(record: AudioRecord, spec: AudioFormat.Spec, via: String, conn: StreamConnection) {
        val loop = AudioLoop(AudioEncoder(spec, System.nanoTime() / 1_000), 0, System.currentTimeMillis(), false)
        if (!sendAudioConfig(conn, spec)) {
            runCatching { loop.encoder.release() }
            return
        }
        Log.i(TAG, "audio capture started via $via ${spec.sampleRate}Hz/${spec.channels}ch")
        val buffer = ByteArray(SystemAudio.READ_BYTES)
        while (running && !audioStop) {
            val read = runCatching { record.read(buffer, 0, buffer.size) }.getOrDefault(0)
            if (read <= 0) {
                noteSilence(loop)
                continue
            }
            loop.lastSampleAt = System.currentTimeMillis()
            if (loop.interrupted) {
                // 声音回来了要重新对表：旧基准已经把缺口算进样本数里，继续用会一路追帧
                loop.interrupted = false
                loop.encoder = reanchorAudio(loop.encoder, spec, conn) ?: return
            }
            // 关掉声音开关或被暂停时继续把采集读干净，只是不发，免得缓冲区堆满
            if (!SenderControl.audio || SenderControl.paused) continue
            val next = sendAudioChunk(loop.encoder, conn, buffer, read, loop.sent)
            if (next < 0) {
                runCatching { loop.encoder.release() }
                return
            }
            loop.sent = next
        }
        runCatching { loop.encoder.release() }
        Log.i(TAG, "audio capture stopped after ${loop.sent} frames")
    }

    /** 采不到样本：超过 1 秒按「声音被占用」写结论（PRD FS-06 异常表），并歇一拍避免空转。 */
    private fun noteSilence(loop: AudioLoop) {
        if (!loop.interrupted && System.currentTimeMillis() - loop.lastSampleAt > AUDIO_GAP_MS) {
            loop.interrupted = true
            noteAudioGap()
        }
        sleepQuietly(AUDIO_IDLE_MS)
    }

    /** 采不到样本超过 1 秒：写一句可执行的结论，不把「声音被占用」误报成链路坏了。 */
    private fun noteAudioGap() {
        audioNote = ErrorNotice.textFor(ErrorNotice.Cause.AUDIO_INTERRUPTED)
        SenderReport.quality = qualityText()
        Log.w(TAG, "audio stalled for ${AUDIO_GAP_MS}ms, keeping video only")
    }

    /** 声音恢复：换一个新时间基准的编码器并补发配置；配置发不出去就返回 null 让调用方收尾。 */
    private fun reanchorAudio(old: AudioEncoder, spec: AudioFormat.Spec, conn: StreamConnection): AudioEncoder? {
        audioNote = ""
        SenderReport.quality = qualityText()
        runCatching { old.release() }
        val fresh = AudioEncoder(spec, System.nanoTime() / 1_000)
        if (!sendAudioConfig(conn, spec)) return null
        Log.i(TAG, "audio resumed, clock re-anchored")
        return fresh
    }

    /** 发完这一批编码帧；返回累计发送数，-1 表示链路已断。 */
    private fun sendAudioChunk(
        encoder: AudioEncoder,
        conn: StreamConnection,
        buffer: ByteArray,
        read: Int,
        sentBefore: Int,
    ): Int {
        var count = sentBefore
        for (frame in encoder.feed(buffer.copyOf(read))) {
            val ok = sendOrGone(
                conn,
                Protocol.Frame(Protocol.Type.AUDIO, ptsUs = frame.ptsUs, payload = frame.data),
            )
            if (!ok) return -1
            count++
            if (count == 1 || count % 150 == 0) {
                Log.i(TAG, "sent $count audio frames, pts=${frame.ptsUs}")
            }
        }
        return count
    }

    /** 音频描述帧：接收端靠它建解码器与声卡，重新锚定时间戳时要再发一次。 */
    private fun sendAudioConfig(conn: StreamConnection, spec: AudioFormat.Spec): Boolean =
        sendOrGone(conn, Protocol.Frame(Protocol.Type.AUDIO, flags = Protocol.Flags.CONFIG, payload = AudioFormat.encode(spec)))

    private fun sleepQuietly(millis: Long) {
        try {
            Thread.sleep(millis)
        } catch (e: InterruptedException) {
            // 只影响这一路声音：停它靠 audioStop，不能顺手把整个会话判死
            Thread.currentThread().interrupt()
        }
    }

    /** 首次接入：握手 + 授权。被拒时 [authorize] 已把原因写进界面。 */
    private fun openConnection(
        host: String,
        port: Int,
        deviceId: String,
        credential: String,
        tunnel: io.github.wangnan05563.airmirror.crossnet.UdpTunnel? = null,
    ): StreamConnection {
        val conn = if (tunnel != null) {
            StreamConnection.overTunnel(tunnel)
        } else {
            val socket = Socket()
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            StreamConnection(socket)
        }
        // 投屏码不进 HELLO 明文（T06828）：握手只交换临时公钥，码的持有证明走加密通道内的 AUTH。
        // 老接收端仍会在 HELLO 阶段因码错回 ERROR，那条文案要原样传给用户。
        // 握手也要有读超时：对端 accept 之后不发 HELLO_ACK（进程挂死、半开连接、包被吞）时，
        // 无超时的 read 会把这条采集线程永久挂住，用户点停止也收不回来。
        conn.setReadTimeout(HANDSHAKE_TIMEOUT_MS)
        val ack = try {
            conn.connectAsClient(Build.MODEL, mirrorCapabilities(this, p2a))
        } catch (e: Exception) {
            conn.close()
            // 锚校验失败的真实原因（码错/链路被替换）必须原样传给界面，不能落成一句「连不上」
            if (e is Handshake.HandshakeException && e.message.orEmpty().contains("不正确")) {
                SenderReport.last = ErrorNotice.textFor(ErrorNotice.Cause.CODE_WRONG)
            }
            throw e
        } finally {
            runCatching { conn.setReadTimeout(0) }
        }
        peerAcceptsAudio = ack.capabilities and Handshake.Capability.AUDIO_AAC != 0
        Log.i(
            TAG,
            "connected to $host:$port version=${ack.chosenVersion} audio=$peerAcceptsAudio " +
                "media=${if (conn.secure) "encrypted" else "in clear, legacy peer"}",
        )
        if (!authorize(conn, deviceId, credential)) {
            conn.close()
            throw IllegalStateException("authorization refused")
        }
        return conn
    }

    private class ResumedLink(val conn: StreamConnection, val host: String, val port: Int)

    private data class Address(val host: String, val port: Int)

    /**
     * 切 Wi-Fi 后旧地址不可达：按设备标识所在的服务名重新解析（PRD FS-10 场景「切换 Wi-Fi」）。
     * 本地 IP 没变就返回 null，沿用原地址——否则每次续会都要多播一次发现，纯属拖慢恢复。
     */
    private fun relocatedAddress(): Address? {
        val currentIp = localIpv4().orEmpty()
        if (sessionLocalIp.isEmpty() || currentIp.isEmpty() || currentIp == sessionLocalIp) return null
        Log.i(TAG, "local ip $sessionLocalIp -> $currentIp, relocating $serviceName")
        SenderReport.quality = "网络已切换，正在重新连接"
        updateNotification("网络已切换，正在重新连接")
        val located = ServiceLocator(this).locate(serviceName) ?: return null
        return Address(located.host, located.port)
    }

    private sealed interface ResumeAttempt {
        class Ok(val conn: StreamConnection) : ResumeAttempt
        object Failed : ResumeAttempt

        /** 接收端会话已丢失（重启 / 保留窗口过期），再试也没用，要让用户重新连接 */
        object Restarted : ResumeAttempt
    }

    /**
     * PRD FS-10 断线恢复：保留窗口内最多 3 次续会，凭设备标识重新握手、不重走投屏码。
     * 切换 Wi-Fi 后旧地址不可达，先按服务名重新解析；失败给出可执行结论，不无限转圈。
     */
    private fun recover(
        dead: StreamConnection,
        host: String,
        port: Int,
        deviceId: String,
    ): ResumedLink? {
        val lostAt = System.currentTimeMillis()
        if (connection === dead) connection = null
        runCatching { dead.close() }
        peerReader?.join(500)
        peerReader = null
        peerGone = false
        Log.i(TAG, "link lost, entering ${RecoverySchedule.WINDOW_MS}ms recovery window")
        SenderReport.quality = "连接中断，正在恢复"
        updateNotification("连接中断，正在恢复")

        var targetHost = host
        var targetPort = port
        val relocated = relocatedAddress()
        if (relocated != null) {
            targetHost = relocated.host
            targetPort = relocated.port
        }

        var attempt = 0
        while (running && attempt < RecoverySchedule.ATTEMPTS) {
            val wait = lostAt + RecoverySchedule.delayFor(attempt) - System.currentTimeMillis()
            if (wait > 0) idle(wait)
            if (!running) return null
            attempt++
            SenderReport.quality = "正在恢复连接（$attempt/${RecoverySchedule.ATTEMPTS}）"
            updateNotification("正在恢复连接（$attempt/${RecoverySchedule.ATTEMPTS}）")
            when (val result = tryResume(targetHost, targetPort, deviceId)) {
                is ResumeAttempt.Ok -> return onResumed(result, targetHost, targetPort)
                ResumeAttempt.Restarted -> {
                    Log.i(TAG, "receiver session lost, resume refused")
                    SenderReport.quality = ""
                    SenderReport.last = ErrorNotice.textFor(ErrorNotice.Cause.PEER_RESTARTED)
                    return null
                }
                ResumeAttempt.Failed -> Log.w(TAG, "resume attempt $attempt failed")
            }
        }
        if (running) {
            val elapsed = System.currentTimeMillis() - lostAt
            SenderReport.quality = ""
            SenderReport.last = ErrorNotice.textFor(RecoverySchedule.exhaustedCause(elapsed))
            Log.i(TAG, "recovery gave up after $attempt attempts (elapsed=${elapsed}ms)")
        }
        return null
    }

    /** 续会成功后收尾：重置画质窗口、通知栏回常态（3 秒后由 epoch 校验防脏）、按低一档重开编码器。 */
    private fun onResumed(result: ResumeAttempt.Ok, host: String, port: Int): ResumedLink {
        sessionLocalIp = localIpv4().orEmpty()
        recoveryQuality.start(negotiatedTier())
        Log.i(
            TAG,
            "resumed at $host:$port, quality ${recoveryQuality.tier().label} until ${recoveryQuality.fullTier().label}",
        )
        SenderReport.quality = recoveryQuality.text()
        updateNotification("已恢复投屏")
        // 通知栏不该长期挂着一次早已过去的事件：3 秒后回常态文案。
        // 期间若有新状态（再次断线等），其 epoch 已变，这次重置自动作废。
        val epoch = noticeEpoch.get()
        main.postDelayed({ if (running && noticeEpoch.get() == epoch) updateNotification() }, 3_000)
        restartEncoder()
        return ResumedLink(result.conn, host, port)
    }

    /** 续会握手：HELLO → AUTH(resume=1)，接收端认保留窗口里的设备标识，不再弹授权。 */
    private fun tryResume(host: String, port: Int, deviceId: String): ResumeAttempt {
        val socket = Socket()
        return try {
            socket.tcpNoDelay = true
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            val conn = StreamConnection(socket)
            // 续会同样要有握手超时：这条路径在断线后自动重试，卡住比首次连接更难被用户发现
            conn.setReadTimeout(HANDSHAKE_TIMEOUT_MS)
            val ack = try {
                conn.connectAsClient(Build.MODEL, MIRROR_CAPABILITIES)
            } finally {
                runCatching { conn.setReadTimeout(0) }
            }
            peerAcceptsAudio = ack.capabilities and Handshake.Capability.AUDIO_AAC != 0
            conn.send(Protocol.Frame(Protocol.Type.AUTH, payload = authPayload(conn, deviceId, "", resume = true)))
            conn.setReadTimeout(AUTH_WAIT_MS)
            val reply = try {
                conn.receive()
            } finally {
                runCatching { conn.setReadTimeout(0) }
            }
            if (reply == null || reply.type != Protocol.Type.AUTH_RESULT) {
                conn.close()
                return ResumeAttempt.Failed
            }
            val result = Auth.parseResult(reply.payload)
            if (!result.accepted) {
                conn.close()
                return if (result.reason == Resume.REASON_LOST) ResumeAttempt.Restarted else ResumeAttempt.Failed
            }
            peerCeiling = awaitCeiling(conn)
            chooseCodec()
            ResumeAttempt.Ok(conn)
        } catch (e: Exception) {
            Log.w(TAG, "resume failed: ${Redactor.throwable(e)}")
            runCatching { socket.close() }
            ResumeAttempt.Failed
        }
    }

    /** 恢复等待期间编码器还在出帧，持续取走丢弃，避免输入 Surface 堆满后卡住屏幕采集。 */
    private fun idle(millis: Long) {
        val until = System.currentTimeMillis() + millis
        while (running && System.currentTimeMillis() < until) {
            runCatching { encoder?.drain() }
            try {
                Thread.sleep(RECOVERY_IDLE_STEP_MS)
            } catch (e: InterruptedException) {
                return
            }
        }
    }

    private fun sendOrGone(conn: StreamConnection, frame: Protocol.Frame): Boolean = try {
        conn.send(frame)
        true
    } catch (e: IOException) {
        Log.w(TAG, "send failed: ${Redactor.throwable(e)}")
        if (connection === conn) peerGone = true
        false
    }

    /**
     * 等接收端把画质上限发过来（PRD 8.4 协商）。老版本不发或发得慢就按本机分级投，
     * 不能因为缺一条控制帧把整个投屏卡住。
     */
    private fun awaitCeiling(conn: StreamConnection): Limit.Ceiling {
        val deadline = System.currentTimeMillis() + CEILING_WAIT_MS
        return try {
            conn.setReadTimeout(CEILING_WAIT_MS)
            while (System.currentTimeMillis() < deadline) {
                val frame = try {
                    conn.receive()
                } catch (e: InterruptedIOException) {
                    Log.i(TAG, "no ceiling in time, using local grade")
                    return Limit.empty()
                } ?: return Limit.empty()
                Log.i(TAG, "ceiling wait frame=${frame.type}")
                if (frame.type == Protocol.Type.CONTROL) return Limit.decode(frame.payload)
            }
            Limit.empty()
        } catch (e: Exception) {
            Log.w(TAG, "ceiling wait failed: ${Redactor.throwable(e)}")
            Limit.empty()
        } finally {
            runCatching { conn.setReadTimeout(0) }
        }
    }

    /** 对端的控制帧在这里落地：降档指令换一个更低的档重开编码器 */
    private fun watchPeer(conn: StreamConnection) {
        peerReader = thread(name = "airmirror-sender-rx") {
            Log.i(TAG, "peer reader started p2a=$p2a")
            try {
                readPeerLoop(conn)
                // 读不出来且没有收过 BYE：属于意外断链，交给主循环进入恢复流程
                if (running && connection === conn) peerGone = true
            } catch (e: Exception) {
                if (running) {
                    Log.i(TAG, "peer reader ended: ${Redactor.throwable(e)}")
                    if (connection === conn) peerGone = true
                }
            }
        }
    }

    /** 逐帧读对端消息，直到断链或对端 BYE；是否算意外断链由调用方判定。 */
    private fun readPeerLoop(conn: StreamConnection) {
        while (running) {
            val frame = conn.receive() ?: break
            Log.i(TAG, "peer frame ${frame.type}")
            when (frame.type) {
                Protocol.Type.CONTROL -> handlePeerControl(frame)
                Protocol.Type.BYE -> {
                    handlePeerBye()
                    break
                }
                else -> Unit
            }
        }
    }

    /** 对端 CONTROL：接管请求、要求补关键帧、画质上限（没有 op 的 CONTROL 仍是本机上限，PRD 8.4）。 */
    private fun handlePeerControl(frame: Protocol.Frame) {
        if (p2a) {
            val control = runCatching { ControlPacketCodec.decode(frame.payload) }
                .onFailure { Log.w(TAG, "p2a decode failed: ${it.javaClass.simpleName} ${Redactor.throwable(it)}") }
                .getOrNull()
            if (control != null && control.direction == ControlPacketCodec.Direction.P2A) {
                val secure = connection?.secure == true
                val error = P2AControlInbox.receive(frame.payload, secure)
                Log.i(TAG, "p2a control op=${control.op} secure=$secure error=${error.ifEmpty { "none" }}")
                if (error.isNotEmpty() && control.op == ControlPacketCodec.OP_REQUEST) {
                    // 无障碍未连接/被撤销时必须立刻回拒绝，不能让 PC 等 35 秒超时
                    val payload = runCatching {
                        ControlPacketCodec.Packet(
                            op = ControlPacketCodec.OP_RESULT,
                            direction = ControlPacketCodec.Direction.P2A,
                            requestId = control.requestId,
                            nonce = control.nonce,
                            allow = false,
                            reason = error,
                        ).encode()
                    }.getOrNull()
                    if (payload != null) {
                        runCatching { connection?.send(Protocol.Frame(Protocol.Type.CONTROL, payload = payload)) }
                    }
                }
                return
            }
        }
        val signal = SessionControl.decode(frame.payload)
        when (signal.op) {
            SessionControl.OP_TAKEOVER -> {
                Log.i(TAG, "takeover requested by ${signal.from}")
                SenderControl.requestTakeover(
                    signal.from,
                    System.currentTimeMillis() + TAKEOVER_WINDOW_MS,
                )
                SenderReport.quality = "${signal.from} 请求接管投屏"
            }
            SessionControl.OP_SYNC -> {
                Log.i(TAG, "peer restarted its decoder, sending a key frame")
                syncRequested.set(true)
            }
            "" -> applyCeiling(Limit.decode(frame.payload))
            else -> Unit
        }
    }

    /** 大屏按了「结束投屏」：有序收尾，不进恢复窗口。 */
    private fun handlePeerBye() {
        Log.i(TAG, "peer ended session (bye), yielded=$yielded")
        // 对端先结束并会在读完 BYE 后关连接，本端锚着同一条连接再发一次
        // 只会得到 Broken pipe；标记成已发，让 cleanup 跳过这一步
        byeSent.set(true)
        SenderReport.last = if (yielded) {
            "已让出投屏"
        } else {
            ErrorNotice.textFor(ErrorNotice.Cause.SESSION_ENDED)
        }
        running = false
    }

    private fun applyCeiling(newCeiling: Limit.Ceiling) {
        if (newCeiling.isEmpty) return
        val before = negotiatedPlan()
        peerCeiling = newCeiling
        chooseCodec()
        val after = negotiatedPlan()
        if (after != before) {
            Log.i(TAG, "plan ${before.first.label}@${before.second}/${before.third.display} -> " +
                "${after.first.label}@${after.second}/${after.third.display}")
            SenderReport.quality = qualityText()
            // 恢复期收到新上限，回档目标也跟着改，但计时从头算，仍然是「先低一档」
            if (recoveryQuality.active) recoveryQuality.start(after.first)
            reconfigure.set(true)
        }
    }

    /**
     * 按对端声明的硬解能力重选编码（PRD 8.7 编码选择顺序）。
     *
     * 每次收到上限都要重算，而不是只在连上时算一次：接收端「解不动 H.265」的回复
     * 就是把 H.265 从声明里去掉的下一条上限，本机要立刻换回 H.264 重开编码器。
     */
    private fun chooseCodec(): VideoCodec {
        val local = CodecProbe.hardwareEncoders()
        val usable = if (hevcRuntimeFailed) local - VideoCodec.HEVC else local
        val chosen = CodecChoice.select(peerCeiling.codecs, usable, band)
        val reason = if (hevcRuntimeFailed && chosen == VideoCodec.AVC) {
            "本机 H.265 编码器运行失败，改用 H.264"
        } else {
            CodecChoice.reason(chosen, peerCeiling.codecs, usable, band)
        }
        if (chosen != videoCodec) {
            Log.i(TAG, "codec ${videoCodec.display} -> ${chosen.display} · $reason")
            videoCodec = chosen
        } else {
            // 首次选定（默认值就是 H.264）也要留一句成因，否则「为什么没用 H.265」只能靠猜
            Log.i(TAG, "codec ${chosen.display} · $reason")
        }
        return chosen
    }

    /** 只有 H.265 需要额外标记位；H.264 保持老接收端的默认解读路径。 */
    private fun hevcFlag(codec: VideoCodec): Int =
        if (codec == VideoCodec.HEVC) Protocol.Flags.CODEC_HEVC else 0

    /** 协商档位 = 本机分级上限 ∩ 对端上限 ∩ 网络频段（PRD 8.7 三档适用条件） */
    private fun negotiatedTier(): QualityTier {
        val ceiling = peerCeiling
        val peer = if (ceiling.isEmpty) QualityTier.UHD60 else QualityTiers.tierWithin(ceiling.width, ceiling.height)
        return QualityTiers.negotiate(ownCeiling, peer, band)
    }

    /**
     * 协商到的「档位 + 帧率 + 编码」组合：接收端按延迟降级时只改帧率、档位标签不变（PRD REQ-077），
     * 只看档位会漏掉这次变更，编码器就永远停在原帧率上。编码也在比较里——
     * 接收端解不动 H.265 后去掉声明，画面尺寸可能一档没变，但流水线必须换。
     */
    private fun negotiatedPlan(): Triple<QualityTier, Int, VideoCodec> =
        Triple(negotiatedTier(), QualityTiers.effectiveFps(negotiatedTier(), peerCeiling.fps), videoCodec)

    /** 界面只展示真正可达的档位，并说明被谁压下来（PRD 13.1、T03939 4K 协商） */
    private fun qualityNote(): QualityNote {
        val ceiling = peerCeiling
        val peer = if (ceiling.isEmpty) null else QualityTiers.tierWithin(ceiling.width, ceiling.height)
        return QualityTiers.note(negotiatedTier(), ownCeiling, peer, band)
    }

    private fun qualityText(): String {
        val base = if (recoveryQuality.active) recoveryQuality.text() else qualityNote().text()
        val tier = currentTier()
        val fps = QualityTiers.effectiveFps(tier, peerCeiling.fps)
        val withFps = if (fps in 1 until tier.fps) "$base · ${fps}fps" else base
        // 编码写在档位后面（PRD 13.1「说清用的什么编码」）：省带宽换成 H.265 时用户要能看出来
        val withCodec = "$withFps · ${videoCodec.display}"
        // 声音的结论跟在画质后面同一条展示：投屏中界面不额外弹窗，但「现在有没有声音」必须看得见
        return if (audioNote.isEmpty()) withCodec else "$withCodec · $audioNote"
    }

    /**
     * 当前该用的档位：恢复期用降一档，其余时候用协商档。
     * 按 OFF 建编码器会得到 0x0，整条链路起流即失败。
     */
    private fun currentTier(): QualityTier = recoveryQuality.tierOr(negotiatedTier())

    private fun currentProfile(): EncodeProfile {
        val tier = currentTier()
        val profile = QualityTiers.profile(tier, sourceWidth, sourceHeight)
        val fps = QualityTiers.effectiveFps(tier, peerCeiling.fps)
        val capped = if (fps == profile.fps) profile else profile.copy(fps = fps)
        Log.i(TAG, "encode ${capped.width}x${capped.height}@${capped.fps} tier=${capped.tier.label} br=${capped.bitRateKbps}kbps codec=${videoCodec.wire}")
        return capped
    }

    private fun openEncoder(mediaProjection: MediaProjection, profile: EncodeProfile): VideoEncoder {
        val videoEncoder = newEncoder(profile)
        encoder = videoEncoder
        virtualDisplay = mediaProjection.createVirtualDisplay(
            "AirMirror",
            profile.width,
            profile.height,
            densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            videoEncoder.inputSurface,
            null,
            null,
        )
        videoEncoder.requestKeyFrame()
        return videoEncoder
    }

    /**
     * 换档：编码尺寸/帧率变了，旧编码器的输入面不能复用，要换一条新的。
     *
     * 但虚拟屏不能重建：Android 14 起一个 MediaProjection 只允许调用一次
     * `createVirtualDisplay`（「一次授权 = 一次采集会话」），release 之后再建会抛
     * SecurityException，整条流当场断掉（模拟器取证时降档就是这样把投屏弄没的）。
     * 所以这里保留同一条虚拟屏，只把它的输出面切到新编码器（API 21+ 的 setSurface/resize），
     * 用户不需要重新授权，画面也不会因为会话重建而黑掉。
     */
    private fun restartEncoder() {
        val profile = currentProfile()
        if (profile.width <= 0 || profile.height <= 0) {
            Log.w(TAG, "reconfigure skipped: unusable tier ${profile.tier.label}")
            return
        }
        val display = virtualDisplay
        if (display == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            val mediaProjection = projection ?: return
            runCatching { display?.release() }
            virtualDisplay = null
            runCatching { encoder?.release() }
            encoder = null
            runCatching { openEncoder(mediaProjection, profile) }
                .onFailure { failReconfigure(it) }
            return
        }
        runCatching {
            val previous = encoder
            val videoEncoder = newEncoder(profile)
            encoder = videoEncoder
            display.setSurface(videoEncoder.inputSurface)
            display.resize(profile.width, profile.height, densityDpi)
            // 新编码器手上没有 IDR，切面之后第一帧必须是关键帧，否则接收端只能等下一个 GOP
            videoEncoder.requestKeyFrame()
            runCatching { previous?.release() }
        }.onFailure { failReconfigure(it) }
    }

    /**
     * 按当前协商编码建编码器。
     *
     * H.265 建不起来时换回 H.264 重试，而不是直接判死整场投屏：能力表在某些机型上会把
     * 「有 HEVC 编码器实例」写成「能配这个尺寸」，尤其分辨率换档时更容易踩到。
     * 编码是可选优化，档位是底线——宁可多耗带宽，也不能让画面断掉（PRD 8.7「否则使用 H.264」）。
     */
    private fun newEncoder(profile: EncodeProfile): VideoEncoder {
        val codec = videoCodec
        if (codec == VideoCodec.AVC) {
            return VideoEncoder(profile.width, profile.height, profile.fps, profile.bitRate, codec)
        }
        return try {
            VideoEncoder(profile.width, profile.height, profile.fps, profile.bitRate, codec)
        } catch (e: Exception) {
            Log.w(TAG, "no working ${codec.display} encoder at ${profile.width}x${profile.height}" +
                "@${profile.fps}, fall back to ${VideoCodec.AVC.display}: ${e.javaClass.simpleName}: ${Redactor.throwable(e)}")
            hevcRuntimeFailed = true
            videoCodec = VideoCodec.AVC
            SenderReport.quality = qualityText()
            VideoEncoder(profile.width, profile.height, profile.fps, profile.bitRate, VideoCodec.AVC)
        }
    }

    /**
     * 有的盒子（如 Amlogic Android 9）H.265 编码器 configure/start 都返回成功，
     * 但第一帧输出前才异步报 0x80001001。此时仍复用同一条虚拟屏，把输出面切到
     * H.264 编码器并重发关键帧，避免整场投屏被误判成「连不上对方设备」。
     */
    private fun fallbackFromHevc(error: VideoEncoder.Failure, live: LiveSession): Boolean {
        if (videoCodec != VideoCodec.HEVC) return false
        val display = virtualDisplay
        if (display == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) return false
        Log.w(TAG, "HEVC encoder failed (${Redactor.throwable(error)}), fall back to H.264")
        hevcRuntimeFailed = true
        videoCodec = VideoCodec.AVC
        val profile = currentProfile()
        return runCatching {
            runCatching { display.setSurface(null) }
            runCatching { encoder?.release() }
            encoder = null
            val next = newEncoder(profile)
            encoder = next
            display.setSurface(next.inputSurface)
            display.resize(profile.width, profile.height, densityDpi)
            next.requestKeyFrame()
            live.lastOutputAt = System.currentTimeMillis()
            SenderReport.quality = qualityText()
            Log.i(TAG, "encoder switched to ${next.codec.display} ${profile.width}x${profile.height}@${profile.fps}")
        }.onFailure {
            Log.w(TAG, "H.264 fallback failed: ${it.javaClass.simpleName}: ${Redactor.throwable(it)}")
        }.isSuccess
    }

    private fun failReconfigure(error: Throwable) {
        Log.w(TAG, "reconfigure failed: ${error.message}")
        SenderReport.last = ErrorNotice.textFor(ErrorNotice.Cause.DECODE_UNSUPPORTED)
        running = false
    }

    private fun cleanup() {
        running = false
        peerGone = false
        recoveryQuality.stop()
        SenderReport.quality = ""
        SenderControl.paused = false
        SenderControl.clearTakeover()
        if (p2a) {
            P2AControlInbox.sender = null
            p2aSendExecutor?.shutdownNow()
            p2aSendExecutor = null
        }
        displayManager?.unregisterDisplayListener(displayListener)
        displayManager = null
        peerReader?.join(500)
        peerReader = null
        // 声音线程也在往同一个连接写，先停它再关连接，否则收尾期会往已关的 socket 上丢帧
        stopAudio()
        audioNote = ""
        peerAcceptsAudio = false
        // 主动停止（界面按钮 / 通知按钮 / 服务销毁）要先发 BYE 再关连接：
        // 不发就会被大屏当成意外断链，进入 30 秒恢复窗口并显示「连接中断，正在恢复」。
        // 先取走再置空：cleanup 会在主线程与 worker 各跑一次，重复发只会得到 Broken pipe。
        val byeConn = connection
        connection = null
        if (byeConn != null) {
            sendBye(byeConn)
            runCatching { byeConn.close() }
        }
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { encoder?.release() }
        encoder = null
        runCatching { projection?.stop() }
        projection = null
    }

    /** 采集端自己监听息屏：即使无障碍服务未连接，也必须在 1 秒内暂停采集。 */
    private fun registerP2AScreenReceiver() {
        if (screenReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action == Intent.ACTION_SCREEN_OFF) {
                    captureLifecycle?.onBackgroundOrLock()
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF)
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(receiver, filter)
            }
            screenReceiver = receiver
        } catch (error: Throwable) {
            Log.w(TAG, "P2A screen receiver register failed: ${error.javaClass.simpleName}")
        }
    }

    private fun unregisterP2AScreenReceiver() {
        val receiver = screenReceiver ?: return
        screenReceiver = null
        runCatching { unregisterReceiver(receiver) }
            .onFailure { Log.w(TAG, "P2A screen receiver unregister failed: ${it.javaClass.simpleName}") }
    }

    override fun onDestroy() {
        running = false
        unregisterP2AScreenReceiver()
        val joined = worker?.let { it.join(1_000); !it.isAlive } ?: true
        // 收不住说明 worker 卡在音频/编码初始化里，收尾只能由主线程代劳；BYE 仍在后台线程发
        if (!joined) Log.w(TAG, "worker still running after stop")
        cleanup()
        captureLifecycle?.let { lifecycle ->
            if (lifecycle.state != P2ACaptureState.RELEASED) lifecycle.stop("user")
        }
        if (P2AControlInbox.listener === p2aControlListener) P2AControlInbox.listener = null
        p2aControlListener = null
        P2AForegroundNotification.stop(this)
        super.onDestroy()
    }

    private fun startForegroundCompat(): Boolean =
        P2AForegroundNotification.start(this, P2AFgsPolicy.text(p2a), p2a)

    private fun buildNotification(text: String = P2AFgsPolicy.text(p2a)): Notification =
        P2AForegroundNotification.build(this, text, p2a)

    /** 断线恢复期间通知栏也要能看出状态（PRD FS-10 步骤 2：切后台保留控制条）。 */
    private fun updateNotification(text: String = P2AFgsPolicy.text(p2a)) {
        noticeEpoch.incrementAndGet()
        val manager = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        runCatching { manager.notify(NOTIFICATION_ID, buildNotification(text)) }
    }

    companion object {
        const val EXTRA_HOST = "host"
        const val EXTRA_PORT = "port"
        const val EXTRA_RESULT_CODE = "resultCode"
        const val EXTRA_RESULT_DATA = "resultData"
        const val EXTRA_DEVICE_ID = "deviceId"
        const val EXTRA_CREDENTIAL = "credential"
        const val EXTRA_SERVICE_NAME = "serviceName"

        /** true 表示本次是 P2A 反向视频会话，通知文案与前台服务口径按 P2A 处理。 */
        const val EXTRA_P2A = "p2a"

        /** 同进程内已打通的跨网隧道 token；与 host/port 互斥。 */
        const val EXTRA_CROSS_NET_TOKEN = "crossNetToken"
        const val ACTION_STOP = "io.github.wangnan05563.airmirror.STOP_CAPTURE"
        const val ACTION_DEBUG_REVOKE_PROJECTION = "io.github.wangnan05563.airmirror.DEBUG_REVOKE_PROJECTION"
        private const val TAG = "AirMirrorCapture"
        private const val NOTIFICATION_ID = P2AForegroundNotification.NOTIFICATION_ID
        private const val CONNECT_TIMEOUT_MS = 5_000

        /** 握手读超时，与接收端的同名上限对齐：连上却迟迟等不到 HELLO_ACK 时不能无限占用采集线程。 */
        private const val HANDSHAKE_TIMEOUT_MS = 10_000

        /**
         * 首次授权的读超时：覆盖接收端 60 秒人工确认窗口再留网络余量。
         * 比它更短会误杀「人还在走向大屏」的正常场景，更长则挂死时收不回来。
         */
        private const val AUTH_TIMEOUT_MS = 70_000
        private const val AUTH_WAIT_MS = 4_000
        private const val CEILING_WAIT_MS = 1_500
        private const val TAKEOVER_WINDOW_MS = 60_000L
        private const val RECOVERY_IDLE_STEP_MS = 50L

        /** 镜像一路带画面与声音（PRD FS-01 状态「STREAMING 持续发送画面与音频」），能力位按两样报 */
        private const val MIRROR_CAPABILITIES = Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC

        /**
         * P2A 被控能力按本机权限门实时计算：未开总开关、未开无障碍或 API 过低时一个位也不发。
         * 只在本次会话确实按 P2A 口径采集（`p2a=true`）时才声明，避免普通投屏也招来控制请求。
         * 媒体位保持常量，避免能力声明反过来影响既有投屏协商。
         */
        private fun mirrorCapabilities(context: android.content.Context, p2a: Boolean): Int =
            MIRROR_CAPABILITIES or if (p2a) P2APermissionWizard.state(context).capabilityBits else 0

        /** 采不到样本超过这个时长判为「声音被占用」（PRD FS-06 异常表 1 秒） */
        private const val AUDIO_GAP_MS = AvSync.INTERRUPT_MS

        /** 空转时的取样间隔：太密是白耗 CPU，太疏会让 1 秒判定迟一拍 */
        private const val AUDIO_IDLE_MS = 10L

        /** 等后台发 BYE 的上限：局域网一个空帧就几十微秒，留足余量是为了卡顿链路也不至于把收尾拖住 */
        private const val BYE_JOIN_MS = 500L
    }
}
