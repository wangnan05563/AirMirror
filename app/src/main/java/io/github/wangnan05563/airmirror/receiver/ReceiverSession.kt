package io.github.wangnan05563.airmirror.receiver

import android.content.Context
import android.os.Build
import android.util.Log
import android.view.Surface
import io.github.wangnan05563.airmirror.device.CodecProbe
import io.github.wangnan05563.airmirror.device.DeviceFacts
import io.github.wangnan05563.airmirror.device.DeviceGrading
import io.github.wangnan05563.airmirror.device.DeviceProbe
import io.github.wangnan05563.airmirror.device.FourGates
import io.github.wangnan05563.airmirror.device.GateInputs
import io.github.wangnan05563.airmirror.device.GateReport
import io.github.wangnan05563.airmirror.device.GradePolicy
import io.github.wangnan05563.airmirror.device.QualityTier
import io.github.wangnan05563.airmirror.device.QualityTiers
import io.github.wangnan05563.airmirror.device.TransportMedium
import io.github.wangnan05563.airmirror.error.ErrorNotice
import io.github.wangnan05563.airmirror.media.AudioDevices
import io.github.wangnan05563.airmirror.media.AudioFormat
import io.github.wangnan05563.airmirror.media.AudioOut
import io.github.wangnan05563.airmirror.media.H264
import io.github.wangnan05563.airmirror.media.VideoCodec
import io.github.wangnan05563.airmirror.media.VideoDecoder
import io.github.wangnan05563.airmirror.net.ServiceAdvertiser
import io.github.wangnan05563.airmirror.net.StreamConnection
import io.github.wangnan05563.airmirror.p2a.P2AControlInbox
import io.github.wangnan05563.airmirror.p2a.P2APermissionWizard
import io.github.wangnan05563.airmirror.pairing.AuthGate
import io.github.wangnan05563.airmirror.pairing.Pairing
import io.github.wangnan05563.airmirror.pairing.PeerMask
import io.github.wangnan05563.airmirror.perf.AvSync
import io.github.wangnan05563.airmirror.perf.BandwidthGauge
import io.github.wangnan05563.airmirror.perf.LatencyLadder
import io.github.wangnan05563.airmirror.perf.LatencyMove
import io.github.wangnan05563.airmirror.perf.LatencyPolicy
import io.github.wangnan05563.airmirror.perf.PerfHudSnapshot
import io.github.wangnan05563.airmirror.perf.PerfLog
import io.github.wangnan05563.airmirror.perf.PerfTrace
import io.github.wangnan05563.airmirror.perf.VideoHold
import io.github.wangnan05563.airmirror.protocol.Auth
import io.github.wangnan05563.airmirror.protocol.ControlAuditLog
import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.DeviceIdentity
import io.github.wangnan05563.airmirror.protocol.FileTransferSession
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Limit
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Resume
import io.github.wangnan05563.airmirror.protocol.SessionControl
import io.github.wangnan05563.airmirror.protocol.TextClipboardCodec
import io.github.wangnan05563.airmirror.protocol.TextClipboardSession
import io.github.wangnan05563.airmirror.text.TextSendGate
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import io.github.wangnan05563.airmirror.privacy.Redactor

/**
 * 接收端会话：固定端口 TCP 服务（占用则退回随机端口）+ NSD 广播 + 版本握手 + 授权门禁 + H.264/H.265 解码渲染。
 *
 * 会话生命周期与 Activity 的 Surface 解耦：界面切到后台时继续收流，
 * 有 Surface 才建解码器；回到前台重新挂 Surface 后用缓存的编码配置重建解码器。
 */
class ReceiverSession(
    private val context: Context,
    private val pairing: Pairing,
    private val onStatus: (String) -> Unit,
    private val onPrompt: (Prompt) -> Unit,
    /** 确认请求已失效（超时无人表态）：界面要把提示收起来，否则会一直问一个早已断开的设备 */
    private val onPromptDismissed: () -> Unit = {},
    private val onCasting: (Boolean, String) -> Unit,
    /** 投屏中待连接页不可见：暂停、接管这类一次性事件单独走浮层，周期性统计不进来。 */
    private val onNotice: (String) -> Unit = onStatus,
    /** 新编码配置的宽高：大屏据此等比摆放画面并跟随手机旋转（PRD FS-08）。 */
    private val onVideoSize: (Int, Int) -> Unit = { _, _ -> },
    /** 断线保留窗口的开关：true 显示「连接中断，正在恢复」，恢复或收口后收起（PRD FS-10）。 */
    private val onRecovery: (Boolean) -> Unit = {},
    /** 画面角标的读数：真实在跑的画幅与实测码率（PRD FS-05「用户可开启角标查看当前分辨率与码率」）。 */
    private val onQualityReadout: (Int, Int, Int) -> Unit = { _, _, _ -> },
    /** TV 只读 HUD 的 1 秒快照（REQ-018）：帧率、首帧、丢帧、端到端延迟；默认关闭由界面决定。 */
    private val onPerfHud: (PerfHudSnapshot) -> Unit = {},
) {
    /** 首次连接的大屏确认请求；界面必须在 [autoAllowAt] 之前调用 [ReceiverSession.resolve]。 */
    data class Prompt(val deviceId: String, val deviceName: String, val autoAllowAt: Long)

    // 固定端口优先：mDNS 被路由器屏蔽时，手机端手动输 IP 也要能连上；占用则退回随机端口
    private val server: ServerSocket = try {
        ServerSocket(PREFERRED_PORT)
    } catch (e: Exception) {
        ServerSocket(0)
    }
    val port: Int = server.localPort
    private var advertiser: ServiceAdvertiser? = null
    private var worker: Thread? = null

    /** 每个连接跑在自己的线程上，拒绝第二个设备时要能立刻答复，不能等前一个会话结束。 */
    private val clients: MutableSet<Socket> = java.util.Collections.synchronizedSet(HashSet())

    /** 跨网隧道不经过 server.accept，单独登记以便 stop 时一并收口。 */
    private val tunnels: MutableSet<io.github.wangnan05563.airmirror.crossnet.UdpTunnel> =
        java.util.Collections.synchronizedSet(HashSet())
    private val decision = LinkedBlockingQueue<Boolean>(1)

    /** 当前发送端对「让出投屏」的回答；新设备连接线程在此等待（PRD FS-09 步骤 4） */
    private val takeoverAnswers = LinkedBlockingQueue<Boolean>(1)

    @Volatile
    private var running = false

    @Volatile
    private var decoder: VideoDecoder? = null

    @Volatile
    private var pendingConfig: ByteArray? = null

    /** 缓存的配置帧是不是 H.265：Surface 比配置后到时，重建解码器要用同一个编码 */
    @Volatile
    private var pendingHevc = false

    /**
     * 音频输出流水线（PRD FS-01「持续发送画面与音频」）。它就是音画同步的主时钟：
     * 画面按它给出的播放时刻对齐，而不是各放各的。
     */
    @Volatile
    private var audioOut: AudioOut? = null

    @Volatile
    private var lastAudioAtMs = 0L

    /** 声音轨是否已被判为中断（超 1 秒没帧），恢复时要把提示收掉并重新对表 */
    @Volatile
    private var audioGone = false

    /** 最近一次采到的音画偏差（毫秒，正=声音比画面晚），打点与大屏状态栏都用它 */
    @Volatile
    private var lastDriftMs = 0

    private var avLoggedAtMs = 0L
    private var avDowngrades = 0

    /** 本次连接的本地埋点会话；只写本机 JSONL，不上传（REQ-009 / REQ-026）。 */
    private val perf = PerfLog.get(context)
    private var perfSessionId = ""
    private var perfDroppedUntilKey = 0
    private var perfDroppedLate = 0
    /** 诊断看板的采样节拍：只写最近一秒的 P90/P95/丢帧，不对每 30 帧都落一行。 */
    private var perfMetricsAtMs = 0L

    /** 同步状态机与调整节拍器按会话重建：上一场留下的次数不该影响新一场（PRD「连续三次」的口径） */
    private var avSync = AvSync.Tracker()
    private var pacer = AvSync.Pacer()
    /** 早到帧的等待队列（PRD FR-09「早到的帧等待」）：画面按音频主时钟的节奏放行 */
    private val videoHold = VideoHold<HeldFrame>()
    /** 当前这路推流的计数实例：主时钟换基准时要就地放行扣着的帧，够得着同一份统计 */
    private var activeStats: FlowStats? = null

    /** 本机分级与画质上限，扫能力表有开销，放到首次真正用到时才算（PRD FS-12 步骤 1） */
    private val gradeFacts: DeviceFacts by lazy { DeviceProbe.facts(context) }
    private val gradePolicy: GradePolicy by lazy { DeviceGrading.policyFor(gradeFacts) }

    /**
     * 4K 四道门的输入（PRD FS-05）。建连时还没实测带宽，网络那一道只看频段，
     * 运行中的「带宽骤降」由 [bandwidth] 接管——两者合起来才是需求里那句「稳定可用带宽」。
     * adb forward 的对端是 loopback，此时 [transportOverride] 把介质改成 USB，避免被
     * 手机当前连着的 2.4GHz Wi-Fi 误封（T06907）。
     */
    private val gateInputs: GateInputs by lazy { DeviceProbe.gates(context) }

    @Volatile
    private var transportOverride: TransportMedium? = null

    private fun gateReport(): GateReport =
        FourGates.evaluate(transportOverride?.let { gateInputs.copy(transport = it) } ?: gateInputs)

    /** 会话内实测的媒体入流速率，用于「带宽骤降直接跳到可维持档位」（PRD FS-05 异常表） */
    private val bandwidth = BandwidthGauge()

    /** 上一次做带宽判决的墙钟时刻（判决按时间跑，见 [BANDWIDTH_POLL_MS]） */
    private var lastBandwidthPollAtMs = 0L

    /**
     * 大屏手动锁定的画质档位；null = 自动。锁定后本机上报的上限就是这一档，
     * 且延迟策略只提示不动画质（PRD FS-05「手动锁定 | 锁定后不再自动升降」）。
     */
    @Volatile
    private var qualityLock: QualityTier? = null

    /** 当前会话的画质上限：协商结果，解不动时逐档下调并回写对端 */
    @Volatile
    private var ceiling: QualityTier = QualityTier.FHD60

    /** 发给对端的上限里有没有声明 H.265 硬解（PRD 8.7 编码选择只看硬解） */
    @Volatile
    private var hevcDeclared = false

    /** 解码器为 H.265 建不起来过一次就不再声明：换个尺寸重新声明只会反复踩同一个坑 */
    @Volatile
    private var hevcBanned = false

    /**
     * 延迟降级用的档位序列与策略（PRD REQ-077「不达标时先降帧率再降分辨率，不出现黑屏」）。
     * 序列按本机上限生成，上限变了（新会话、或解不动降档）就重建并把当前档夹回来。
     */
    @Volatile
    private var ladder = LatencyLadder(QualityTier.FHD60)

    private val latencyPolicy = LatencyPolicy()

    @Volatile
    private var activeConn: StreamConnection? = null

    /**
     * 当前连接的文件任务会话；对端未声明 FILE_TRANSFER 或未连接时为 null。
     * 每个连接单独创建、断线即关闭，不跨会话复用任务或临时文件。
     */
    @Volatile
    var fileTransfer: FileTransferSession? = null
        private set

    /**
     * 当前连接的文本/剪贴板会话（T08577 / FR-17）。
     * 本机本轮只做**发送端**：不声明 TEXT_INPUT / CLIPBOARD_SYNC 能力位，也不做被控端注入，
     * 因此对端没声明对应能力位时根本不建这个会话——不会出现一个永远失败的假入口。
     */
    @Volatile
    var textClipboard: TextClipboardSession? = null
        private set

    /** 发送侧门禁：授权实时读落盘值 + 对端能力位；任何一条不成立都不放行。 */
    @Volatile
    private var textGate: TextSendGate? = null

    /** 对端握手是否声明了「支持接收文本」；只影响入口可见性，不等于已授权。 */
    @Volatile
    var peerTextInputSupported: Boolean = false
        private set

    /** 对端握手是否声明了「支持接收剪贴板内容」。 */
    @Volatile
    var peerClipboardSyncSupported: Boolean = false
        private set

    /** 文本/剪贴板结果帧回调：只带 id、是否成功、结果码与长度，绝不带正文。 */
    fun interface TextClipboardListener {
        fun onTextResult(id: String, ok: Boolean, code: String, length: Int)
    }

    @Volatile
    var textClipboardListener: TextClipboardListener? = null

    /** 审计回调：只写事件类型、计数、长度原因与结果码，不写任何正文或剪贴板内容。 */
    @Volatile
    var textClipboardAudit: ((ControlAuditLog.Kind, Long, String, String) -> Unit)? = null

    @Volatile
    private var activeDeviceId: String? = null

    /**
     * 当前会话验签通过的发送端长期公钥（十六进制），没验到就是空串。
     * 断线时随保留窗口一起冻结，续会必须重新证明持有同一把私钥（T06827）。
     */
    @Volatile
    private var activeDeviceKey: String = ""

    /** 接管进行中时，旧会话的「连接结束」状态不覆盖大屏上的换人提示 */
    @Volatile
    private var handoverInProgress = false

    /** 旧会话处理线程结束的信号，换人时先等它彻底收尾再授权新设备 */
    @Volatile
    private var sessionDone: CountDownLatch? = null

    /** 发送端暂停后不再解码，Surface 上保留最后一帧（PRD FS-09 步骤 1） */
    @Volatile
    private var paused = false

    /** 断线后的 30 秒保留窗口（PRD FS-10）：其间拒绝新设备，只接受原设备续会 */
    private val recovery = RecoveryWindow()

    /** 大屏按「结束投屏」时置位：随后的断开属于主动收尾，不能进保留窗口 */
    @Volatile
    private var endRequested = false

    /** 是否真的上过屏（收到过 CONFIG）：没出过画面的连接断开不该弹恢复提示 */
    @Volatile
    private var hasCast = false

    /** 授权通过与编码配置到达的时刻，用来算首帧时延（PRD FS-01「首帧时延」、14.1 起播） */
    @Volatile
    private var grantedAtNano = 0L

    @Volatile
    private var configAtNano = 0L

    /** 已打点的首帧时刻：换配置后解码器会重置首帧，这里按新时刻再打一次（降档后的首帧同样要量） */
    @Volatile
    private var loggedFirstRenderNano = 0L

    /** HUD 的首帧时延（授权起），由 [logFirstFrame] 写入；没有出画前保持 UNKNOWN。 */
    private var hudFirstFrameAuthMs = PerfHudSnapshot.UNKNOWN_LONG

    /** 上一次 HUD 采样的墙钟与渲染帧数，用来在 1 秒窗口里算实际 fps。 */
    private var hudLastMetricsAtMs = 0L
    private var hudLastRendered = 0L

    /** 新解码器流水线要先拿到 IDR 才能喂帧；置位后 P 帧只丢不解。 */
    @Volatile
    private var awaitKeyFrame = false

    /** 界面当前挂着的 Surface；会话可能在它之后才建立，所以两边都要记住。 */
    @Volatile
    private var surface: Surface? = null

    fun start(advertisedName: String) {
        if (running) return
        running = true
        // 服务名给用户看，指纹给发送端认人：同机双端时靠它把回环到自己那条广播丢掉
        advertiser = ServiceAdvertiser(context, advertisedName, port, pairing.deviceId).also { it.start() }
        onStatus("等待连接 · $advertisedName")
        worker = thread(name = "airmirror-receiver") {
            while (running) {
                val socket = acceptSocket()
                if (socket == null) {
                    // 真正被关掉（stop 或系统回收）就没法再 accept，交给宿主重启
                    if (!running || server.isClosed) return@thread
                    continue
                }
                // 每个连接一条线程：不设上限就等于把「开几千个空连接」当成合法的拒绝服务手法。
                // 正常家里/会议室同时投屏的设备远少于这个数，超出的直接关掉，连线程都不起。
                if (clients.size >= MAX_CLIENTS) {
                    Log.w(TAG, "connection shed: ${clients.size} connections already active")
                    runCatching { socket.close() }
                    continue
                }
                serveClient(socket)
            }
        }
    }

    /** accept 一次；失败时退避，返回 null 让调用方决定「重试还是收工」。 */
    private fun acceptSocket(): Socket? {
        return try {
            server.accept()
        } catch (e: Exception) {
            // 一次 accept 失败不该把整个监听线程带走：界面还停在「等待连接」，
            // 但从此再也收不到任何投屏请求，用户只能杀进程重启。退避后继续听。
            if (!running) return null
            Log.w(TAG, "accept failed: ${Redactor.throwable(e)}")
            runCatching { Thread.sleep(ACCEPT_RETRY_MS) }
            null
        }
    }

    /** 每个连接一条线程；连接结束后按保留窗口决定要不要提示「连接结束」。 */
    private fun serveClient(socket: Socket) {
        clients.add(socket)
        thread(name = "airmirror-conn") {
            val served = runCatching { handle(socket) }
                .onFailure { if (running) Log.w(TAG, "connection failed: ${Redactor.throwable(it)}") }
                .getOrNull()
            clients.remove(socket)
            // 保留窗口内不提示「连接结束」，大屏该显示「正在恢复」
            if (served != null && !handoverInProgress && recovery.active() == null) {
                onStatus("$served 连接结束，继续等待")
            }
        }
    }

    /** 用户在屏幕上点了允许/拒绝，或 5 秒无操作由界面代为默认放行。 */
    fun resolve(allowed: Boolean) {
        decision.offer(allowed)
    }

    /**
     * 接收端主动结束当前会话（PRD FS-09 步骤 2/3）：先告知对端再断开，
     * 对端应立即回设备列表，而不是等心跳超时。
     * 大屏按键在主线程上，主线程不能收发网络，所以整段挪到一次性线程里，
     * 并保证「先写完 BYE 再关连接」的顺序，否则对端只会看到意外断链而进入恢复窗口。
     */
    fun endActiveSession() {
        val conn = activeConn ?: return
        Log.i(TAG, "end requested on screen")
        endRequested = true
        recovery.close()
        onRecovery(false)
        thread(name = "airmirror-end") {
            runCatching { conn.send(Protocol.Frame(Protocol.Type.BYE)) }
                .onFailure { Log.w(TAG, "bye not delivered: ${Redactor.throwable(it)}") }
            // 接收缓冲里还有对端正在推的帧时直接 close 会发 RST，RST 会把刚写的 BYE 一并丢掉，
            // 对端于是把「大屏结束投屏」误判成断线、白等 30 秒。先半关发 FIN，等对端读到 BYE
            // 自己关（本端读到 EOF）再回收；等不到就超时强关，不为此拖住一条坏连接。
            conn.shutdownOutput()
            conn.setReadTimeout(END_GRACE_MS)
            runCatching { while (conn.receive() != null) Unit }
            conn.close()
        }
    }

    /** Surface 就绪：若已有缓存的编码配置，立刻建解码器。 */
    fun attachSurface(surface: Surface) {
        this.surface = surface
        startPipeline(pendingConfig)
    }

    /**
     * 用当前 Surface 起一条解码流水线。Surface 可能比会话先到（页面一直在前台），
     * 也可能比编码配置后到（回前台重挂），两个方向都要能接上。
     */
    private fun startPipeline(config: ByteArray?) {
        val holder = surface ?: return
        val codec = VideoDecoder(holder)
        if (config != null) {
            runCatching { codec.configure(config, if (pendingHevc) VideoCodec.HEVC else VideoCodec.AVC) }
                .onFailure { fallBackToOneTierLower(it) }
        }
        decoder = codec
        // 新起的解码器手上没有 IDR，直接喂后续 P 帧会永远不出画（回前台黑屏就是这么来的）：
        // 先只等关键帧，同时请发送端立刻补一个
        awaitKeyFrame = true
        requestKeyFrame()
    }

    /** 请发送端补一个关键帧（新解码器流水线要用）。 */
    private fun requestKeyFrame() = sendControl(SessionControl.sync(), "key frame request")

    /** A2P 控制端回调：本机作为控制方时使用；P2A 仍走 P2AControlInbox。 */
    interface A2PListener {
        fun onResult(packet: ControlPacketCodec.Packet)
        fun onStop(packet: ControlPacketCodec.Packet)
        /** 被控 PC 下发显示器数量与当前索引；未实现时按单屏处理。 */
        fun onDisplayList(packet: ControlPacketCodec.Packet) { /* 默认空实现：未实现该回调的监听者按单屏处理。 */ }
    }

    @Volatile
    var a2pListener: A2PListener? = null

    /**
     * T08698：文本/剪贴板帧的发送线程。
     *
     * 这三个入口过去从弹窗按钮里同步写 socket，Android 直接抛 NetworkOnMainThreadException；
     * 异常被 send 闭包里的 runCatching 吞掉后统一退回 session_ended，界面上看起来像「会话已结束」，
     * 实际上一帧都没发出去。发送必须离开主线程，结果用回调交还界面。
     *
     * 队列有界：对端卡死时 socket 写会长时间不返回，无界队列会把待发内容一直堆在内存里。
     * 满了直接按「会话忙」拒绝，比静默爆内存更可预期。
     */
    private val textSender: ExecutorService = java.util.concurrent.ThreadPoolExecutor(
        1,
        1,
        0L,
        TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(TEXT_SEND_QUEUE),
        { runnable -> Thread(runnable, "airmirror-a2p-text").apply { isDaemon = true } },
        java.util.concurrent.ThreadPoolExecutor.AbortPolicy(),
    )

    /** 结果统一回主线程的落点：界面不必再自己切，提交被拒时也不会在调用线程里跑业务。 */
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    /** 发送批次：结束控制时自增，排队中的帧据此作废（clear 不参与，见 [clearTextClipboard]）。 */
    @Volatile
    private var textEpoch = 0

    /**
     * 发送在工作线程跑；[onResult] 统一回主线程。
     *
     * [guarded] 为 true 的帧会在执行前比对批次：结束控制时自增的 [endTextSending] 能让
     * 还排在队列里的文本/剪贴板帧一帧都不发出去。clear 必须传 false——它就是结束控制时
     * 要发给对端做清理的那一帧。
     */
    private fun sendOffMain(
        onResult: (String) -> Unit,
        guarded: Boolean = true,
        block: () -> String,
    ) {
        val epoch = textEpoch
        val deliver: (String) -> Unit = { code -> mainHandler.post { runCatching { onResult(code) } } }
        val task = Runnable {
            val code = if (guarded && epoch != textEpoch) {
                ControlErrorCode.SESSION_ENDED.wire
            } else {
                runCatching(block).getOrElse {
                    Log.w(TAG, "a2p text send threw: ${it.javaClass.name} msg=${Redactor.throwable(it)}")
                    ControlErrorCode.SEND_FAILED.wire
                }
            }
            deliver(code)
        }
        try {
            textSender.execute(task)
        } catch (e: java.util.concurrent.RejectedExecutionException) {
            Log.w(TAG, "a2p text send rejected: queue full or session stopped")
            deliver(ControlErrorCode.SESSION_ENDED.wire)
        }
    }

    /**
     * 结束控制：作废所有还在排队的文本/剪贴板帧。
     * 必须在投递 clear 之前调用——clear 走 [clearTextClipboard] 的非 guard 路径，不受影响。
     */
    fun endTextSending() {
        textEpoch++
    }

    /** 界面发起的 A2P 控制帧；没有活动连接时返回 false，由界面提示重连而不是静默丢弃。 */
    fun sendA2PControl(payload: ByteArray): Boolean {
        if (activeConn == null) return false
        sendControl(payload, "a2p control")
        return true
    }

    /**
     * T08577 / FR-17：文本输入入口是否可用。
     * 只有「本机已授权发送文本」且「对端握手声明支持接收文本」才为 true——
     * 未授权或对端不支持时界面不得出现可点击入口。
     */
    fun canSendText(): Boolean = textGate?.canSendText() == true

    /** T08577 / FR-17：发送剪贴板入口是否可用；口径同 [canSendText]。 */
    fun canSendClipboard(): Boolean = textGate?.canSendClipboard() == true

    /**
     * 发送一段文本给对端；返回空串表示已发出，否则是 [ControlErrorCode] 的 wire 码。
     * 未授权 / 对端不支持 / 超长都在本地直接拒绝，一帧都不会发出去。
     */
    fun sendTextInput(id: String, text: String, onResult: (String) -> Unit) {
        sendOffMain(onResult) {
            val gate = textGate ?: return@sendOffMain ControlErrorCode.SESSION_ENDED.wire
            val blocked = gate.blockCodeForText()
            if (blocked.isNotEmpty()) return@sendOffMain blocked
            val session = textClipboard ?: return@sendOffMain ControlErrorCode.SESSION_ENDED.wire
            session.sendText(id, text)
        }
    }

    /** 发送本机剪贴板内容给对端；口径同 [sendTextInput]。本机只读自己的剪贴板。 */
    fun sendClipboardContent(id: String, text: String, onResult: (String) -> Unit) {
        sendOffMain(onResult) {
            val gate = textGate ?: return@sendOffMain ControlErrorCode.SESSION_ENDED.wire
            val blocked = gate.blockCodeForClipboard()
            if (blocked.isNotEmpty()) return@sendOffMain blocked
            val session = textClipboard ?: return@sendOffMain ControlErrorCode.SESSION_ENDED.wire
            session.sendClipboard(id, text)
        }
    }

    /**
     * 请对端清空会话缓存与已写入的剪贴板；会话结束、权限撤销、断线都要走一次。
     * 与文本帧不同，这一帧不受 [endTextSending] 的批次作废影响：它正是收口时要发出去的那一帧。
     */
    fun clearTextClipboard(id: String, onResult: (String) -> Unit = {}) {
        sendOffMain(onResult, guarded = false) {
            val session = textClipboard ?: return@sendOffMain ControlErrorCode.SESSION_ENDED.wire
            session.sendClear(id)
        }
    }

    /** 权限撤销：立即清空本地会话缓存；后续请求仍按实时授权判定。 */
    fun revokeTextClipboard() {
        textClipboard?.revoke()
    }

    /**
     * 发给对端的信令统一走一次性线程：挂 Surface、降档这类调用点来自主线程，
     * 而主线程收发网络会直接被系统拦掉——写在线程外的信令只会静默丢掉，
     * 表现成新解码器等不到 IDR、或降档通知发不出去。
     */
    private fun sendControl(payload: ByteArray, label: String) {
        val conn = activeConn
        if (conn == null) {
            Log.i(TAG, "$label skipped: no active connection")
            return
        }
        thread(name = "airmirror-peer-tx") {
            runCatching { conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = payload)) }
                .onSuccess { Log.i(TAG, "$label sent") }
                .onFailure { Log.w(TAG, "$label not sent: ${Redactor.throwable(it)}") }
        }
    }

    fun detachSurface() {
        // 先摘引用再释放：收流线程拿到已释放的解码器时只会静默丢帧，不会抛异常
        surface = null
        val codec = decoder
        decoder = null
        codec?.release()
    }

    /** @return 真正被放行并服务的发送端名称；未授权的连接返回 null，不打扰界面上的推流状态。 */
    private fun handle(socket: Socket): String? {
        val peer = peerAddress(socket)
        // 对端是 127.0.0.1/::1 说明走的是 adb forward（或同机回环），不是 Wi-Fi 空口；
        // 不覆盖的话，手机恰好连着 2.4GHz 时四道门会把 USB 链路也封到 720p（T06907）。
        transportOverride = if (runCatching { socket.inetAddress.isLoopbackAddress }.getOrDefault(false)) {
            TransportMedium.USB_ADB
        } else {
            null
        }
        // 握手也要有读超时：连上却不发 HELLO 是最省事的占线程方式，
        // 不给超时这条线程就永远卡在 Protocol.read 上。鉴权阶段会另设 AUTH_TIMEOUT_MS，
        // 收流阶段由 readAuth 的 finally 恢复成 0（无限），所以这里的超时不会误杀正常投屏。
        socket.soTimeout = HANDSHAKE_TIMEOUT_MS
        pairing.throttle.prune()
        // 拒绝静默期表也要按连接节拍剪枝：它的过期条目没有别处会清，长期开机 + 反复被拒会一直涨
        pairing.trust.prune()
        // PRD 8.9 防滥用：这个来源还在静默期里，连握手都不做，直接关门
        if (pairing.throttle.blockedFor(peer) > 0L) {
            Log.i(TAG, "connection shed: peer in silent window ${pairing.throttle.secondsLeft(peer)}s left")
            // 这条路径连 StreamConnection 都不建，socket 得自己关：留着不放就等于让刷子用连接数拖垮服务
            runCatching { socket.close() }
            return null
        }
        return StreamConnection(socket).use { conn -> handleConnection(conn, peer) }
    }

    /**
     * 跨网：打洞成功后把隧道当连接交给同一套握手、鉴权与收流。
     * 与局域网唯一的差别是记账键固定为 [CROSS_NET_PEER]：
     * 公网映射地址会随 NAT 变，拿它做防滥用键既拦不住刷子，还可能把无关用户捆在一起。
     */
    fun offerTunnel(tunnel: io.github.wangnan05563.airmirror.crossnet.UdpTunnel, credential: String? = null) {
        tunnels += tunnel
        thread(name = "airmirror-crossnet-rx") {
            try {
                StreamConnection.overTunnel(tunnel).use { conn -> handleConnection(conn, CROSS_NET_PEER, credential) }
            } catch (e: Exception) {
                Log.w(TAG, "cross-net session ended: ${Redactor.throwable(e)}")
            } finally {
                tunnels -= tunnel
                runCatching { tunnel.close() }
            }
        }
    }

    /** 一条连接内的收流计数：只服务日志与判决，跨帧累计。 */
    private class FlowStats {
        var received = 0
        var decoded = 0
        var decodeFailures = 0
        var droppedUntilKey = 0
        var droppedLate = 0
        /** 累计被扣住等待主时钟的早到帧数（当前排队数看 videoHold.size()） */
        var held = 0
        var audioFrames = 0L
    }

    /** 扣在等待队列里的一帧画面，连同到点要用的到达时刻，放行时保持原样喂给解码器。 */
    /** [holdStartUs] 是进扣帧队列的本机时刻，放行时用它算出「主动等待」多久。 */
    private class HeldFrame(val frame: Protocol.Frame, val arrivedAtUs: Long, val holdStartUs: Long)

    /** 传输层安全门：默认拒明文，只有用户显式打开兼容才放行并留告警。 */
    private fun checkTransportSecurity(conn: StreamConnection, peer: String): Boolean {
        // PRD 8.9 + T06828：没交换公钥就是整段明文，投屏码也裸奔在 AUTH 里，默认拒掉。
        // 要接没升级的老发送端，得由用户在大屏显式打开「明文兼容」；打开后每次命中都留一行告警。
        if (!conn.secure && !pairing.plainLegacyEnabled()) {
            Log.w(TAG, "plain session refused: $peer (no keyShare, legacy 兼容已关闭)")
            refuse(conn, "该大屏已关闭明文兼容，请把发送端升级到支持加密的版本")
            pairing.throttle.refuse(peer)
            return false
        }
        if (conn.secure) {
            Log.i(TAG, "media encrypted (ECDH-P256/AES-GCM)")
        } else {
            Log.w(TAG, "media in clear, legacy peer（明文兼容已开启：画面与投屏码未加密）")
        }
        return true
    }

    private fun handleConnection(conn: StreamConnection, peer: String, tunnelCredential: String? = null): String? {
        val hello = acceptHello(conn, peer, tunnelCredential)
        perfSessionId = PerfTrace.sessionId()
        perf.mark(
            PerfTrace.Event.SESSION_START,
            perfSessionId,
            mapOf("encrypted" to conn.secure, "resume" to false),
        )
        if (!checkTransportSecurity(conn, peer)) return null
        resetSessionGauges()
        val request = readAuth(conn) ?: run {
            refuse(conn, "缺少授权")
            // 连 AUTH 都不发的空连接正是刷子最爱，这类一次都不会记进投屏码的失败账，只能在这里拦
            pairing.throttle.refuse(peer)
            return null
        }
        val senderKey = verifiedKey(conn, request)
        val deviceId = admit(conn, request, hello.deviceName, peer, senderKey) ?: return null
        val done = CountDownLatch(1)
        sessionDone = done
        activeConn = conn
        activeDeviceId = deviceId
        activeDeviceKey = senderKey
        endRequested = false
        P2AControlInbox.sender = { payload -> sendControl(payload, "p2a control") }
        val stats = FlowStats()
        activeStats = stats
        val fileSession = createFileSession(conn, hello)
        peerTextInputSupported = hello.capabilities and Handshake.Capability.TEXT_INPUT != 0
        peerClipboardSyncSupported = hello.capabilities and Handshake.Capability.CLIPBOARD_SYNC != 0
        textGate = TextSendGate(
            textAuthorized = { pairing.textInputEnabled() },
            clipboardAuthorized = { pairing.clipboardSyncEnabled() },
            peerTextInput = { peerTextInputSupported },
            peerClipboardSync = { peerClipboardSyncSupported },
        )
        val textSession = createTextSession(conn)
        var byeReceived = false
        try {
            byeReceived = pumpFrames(conn, hello, stats)
        } catch (e: IOException) {
            if (running) Log.w(TAG, "connection dropped: ${Redactor.throwable(e)}")
        } finally {
            // 先收文件任务再收会话：取消、关句柄、删临时文件必须在连接还活着时完成，
            // 否则 close 后再发 cancel 只会把异常写进日志。
            closeFileSession(fileSession)
            // 文本会话同理：先请对端清空会话缓存与已写入的剪贴板，再本地 close 清摘要与限频窗口。
            closeTextSession(textSession)
            textGate = null
            peerTextInputSupported = false
            peerClipboardSyncSupported = false
            perfEvent(
                PerfTrace.Event.SESSION_END,
                mapOf(
                    "bye" to byeReceived,
                    "received" to stats.received,
                    "decoded" to stats.decoded,
                    "audio_frames" to stats.audioFrames,
                ),
            )
            finishSession(conn, done, deviceId, hello.deviceName, byeReceived)
            perfSessionId = ""
        }
        return hello.deviceName
    }

    /** 文件会话按连接创建：对端未声明文件任务能力时不建立，避免出现一个永远拒绝的假入口。 */
    private fun createFileSession(conn: StreamConnection, hello: Handshake.Hello): FileTransferSession? {
        // 共享根固定为应用外部专属目录，不需要额外存储权限，也不会把用户其他目录暴露出去。
        if (hello.capabilities and Handshake.Capability.FILE_TRANSFER == 0) return null
        val shareRoot = java.io.File(
            context.getExternalFilesDir(null) ?: context.filesDir,
            FILE_SHARE_DIR,
        ).apply { if (!exists()) mkdirs() }
        return FileTransferSession(
            shareRoot = shareRoot,
            downloadRoot = shareRoot,
            authorized = { pairing.fileAccessEnabled() },
            send = { payload ->
                // 与 PC 端同口径：明文会话不发送文件内容。
                conn.secure && runCatching {
                    conn.send(Protocol.Frame(Protocol.Type.FILE, payload = payload))
                }.isSuccess
            },
        ).also { fileTransfer = it }
    }

    /** T08577 / FR-17：文本与剪贴板会话按连接创建，且只有对端声明了对应能力位才建。 */
    private fun createTextSession(conn: StreamConnection): TextClipboardSession? {
        // 能力位含义是「本端支持接收」；本机本轮只做发送端，所以自己**不**声明这两个位，
        // 也不做被控端注入——入站除结果帧外一律忽略，不回包、不读被控端剪贴板。
        if (!peerTextInputSupported && !peerClipboardSyncSupported) return null
        return TextClipboardSession(
            textAuthorized = { pairing.textInputEnabled() },
            clipboardAuthorized = { pairing.clipboardSyncEnabled() },
            send = { payload ->
                // 与文件同口径：明文会话不发送文本/剪贴板内容。
                if (!conn.secure) {
                    Log.w(TAG, "text frame send skipped: insecure session")
                    false
                } else {
                    runCatching { conn.send(Protocol.Frame(Protocol.Type.TEXT, payload = payload)) }
                        // T08698：发送失败过去被 runCatching 吞掉，界面只能拿到一个 session_ended，
                        // 现场没有任何线索。这里只记异常类型与栈，正文一律不进日志。
                        .onFailure {
                            Log.w(
                                TAG,
                                "text frame send failed: ${it.javaClass.name} " +
                                    "msg=${Redactor.throwable(it)} size=${payload.size} secure=${conn.secure}",
                                it,
                            )
                        }
                        .isSuccess
                }
            },
            // 本轮 Android 只做发送端：注入回调恒定拒绝，绝不写被控端系统剪贴板或窗口内容。
            injectText = { ControlErrorCode.UNSUPPORTED.wire },
            injectClipboard = { ControlErrorCode.UNSUPPORTED.wire },
            audit = { kind, count, reason, code -> textClipboardAudit?.invoke(kind, count, reason, code) },
            direction = "a2p",
        ).also { textClipboard = it }
    }

    private fun closeFileSession(fileSession: FileTransferSession?) {
        fileSession?.close()
        if (fileTransfer === fileSession) fileTransfer = null
    }

    private fun closeTextSession(textSession: TextClipboardSession?) {
        textSession?.let { session ->
            val cleared = runCatching { session.sendClear(TEXT_CLEAR_ID) }.getOrDefault("not_sent")
            session.close()
            if (cleared.isEmpty()) {
                textClipboardAudit?.invoke(ControlAuditLog.Kind.CLIPBOARD_CLEARED, 1, "", "")
            }
        }
        if (textClipboard === textSession) textClipboard = null
    }

    /** 握手失败也算一次被拒：不记这笔的话，「发半个 HELLO 就撤」就是绕过闸门最省事的写法。 */
    private fun acceptHello(conn: StreamConnection, peer: String, tunnelCredential: String?): Handshake.Hello =
        try {
            conn.acceptAsServer(
                Build.MODEL,
                // A2P 控制端能力无条件声明：本机只是“支持发起控制”，是否放行仍由对端开关与授权决定。
                // 文件任务能力始终声明（本机支持文件任务）；FILE_ACCESS 只在本机允许文件访问时声明，
                // 与控制开关完全独立。
                P2APermissionWizard.advertisedCapabilities(
                    Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC or
                        Handshake.Capability.CONTROL_A2P or
                        Handshake.Capability.FILE_TRANSFER or
                        (if (pairing.fileAccessEnabled()) Handshake.Capability.FILE_ACCESS else 0),
                    P2APermissionWizard.state(context, pairing.controlEnabled()),
                ),
                // 当前码/令牌 + 宽限期内的上一组：发送端的握手签名要能对上任一受理中的凭据（T04493）。
                // 跨网还要额外带上「这条隧道建连时用的码」：打洞过去后还隔着录屏授权，
                // 用户点完可能已跨过 10 秒宽限，只按屏幕上的当前码判就会把刚建好的链路误拒。
                credentials = (pairing.code.candidates() + listOfNotNull(tunnelCredential)).distinct(),
            )
        } catch (e: Exception) {
            // 握手没走完就断（半帧、乱码、版本谈不拢、写完就撤）也算一次被拒
            pairing.throttle.refuse(peer)
            throw e
        }

    /** 新会话的度量与音画同步一律从零开始，避免沿用上一条连接的偏差。 */
    private fun resetSessionGauges() {
        avSync = AvSync.Tracker()
        pacer = AvSync.Pacer()
        videoHold.drain()
        bandwidth.reset()
        lastBandwidthPollAtMs = 0L
        lastAudioAtMs = 0L
        audioGone = false
        lastDriftMs = 0
        avDowngrades = 0
        perfDroppedUntilKey = 0
        perfDroppedLate = 0
        perfMetricsAtMs = 0L
        hudFirstFrameAuthMs = PerfHudSnapshot.UNKNOWN_LONG
        hudLastMetricsAtMs = 0L
        hudLastRendered = 0L
        loggedFirstRenderNano = 0L
    }

    /** 收流主循环；返回 true 表示对端发了 BYE（正常收尾）。 */
    private fun pumpFrames(conn: StreamConnection, hello: Handshake.Hello, stats: FlowStats): Boolean {
        while (running) {
            val frame = conn.receive()
            if (frame == null) {
                Log.i(TAG, "peer closed after received=${stats.received} decoded=${stats.decoded}")
                return false
            }
            when (frame.type) {
                Protocol.Type.VIDEO ->
                    if (frame.flags and Protocol.Flags.CONFIG != 0) {
                        acceptVideoConfig(frame, hello)
                    } else {
                        onVideoData(frame, hello, stats)
                    }
                Protocol.Type.AUDIO ->
                    if (frame.flags and Protocol.Flags.CONFIG != 0) {
                        openAudio(frame.payload, hello.deviceName)
                    } else {
                        onAudioData(frame, hello, stats)
                    }
                Protocol.Type.PING -> conn.send(Protocol.Frame(Protocol.Type.PONG, payload = frame.payload))
                Protocol.Type.CONTROL -> onControl(frame, hello, conn.secure)
                Protocol.Type.FILE -> fileTransfer?.onPayload(frame.payload)
                Protocol.Type.TEXT -> onTextFrame(frame)
                Protocol.Type.BYE -> return true
                else -> Unit
            }
        }
        return false
    }

    /** 编码配置：尺寸变了就重建档位阶梯；解码器已在就重配，没在就等 Surface 到了再起流水线。 */
    private fun acceptVideoConfig(frame: Protocol.Frame, hello: Handshake.Hello) {
        hasCast = true
        configAtNano = System.nanoTime()
        val hevc = frame.flags and Protocol.Flags.CODEC_HEVC != 0
        pendingConfig = frame.payload
        pendingHevc = hevc
        runCatching { H264.unpackConfig(frame.payload) }
            .onSuccess {
                onVideoSize(it.width, it.height)
                rebuildLadder(QualityTiers.tierWithin(it.width, it.height))
                perfEvent(
                    PerfTrace.Event.CONFIG,
                    mapOf(
                        "codec" to if (hevc) "hevc" else "h264",
                        "width" to it.width,
                        "height" to it.height,
                        "bytes" to frame.payload.size,
                    ),
                )
            }
        val existing = decoder
        if (existing == null) {
            // Surface 可能早就在前台等着了，配置到了才建流水线
            startPipeline(frame.payload)
        } else {
            val videoCodec = if (hevc) VideoCodec.HEVC else VideoCodec.AVC
            runCatching { existing.configure(frame.payload, videoCodec) }
                .onFailure { error -> fallBackToOneTierLower(error) }
            // 配置后面紧跟着的就是 IDR，从 IDR 起才算新流水线的第一帧
            awaitKeyFrame = true
        }
        Log.i(TAG, "config received: ${frame.payload.size}B codec=${if (hevc) VideoCodec.HEVC.display else VideoCodec.AVC.display} decoder=${decoder != null}")
        onStatus("${hello.deviceName} 推流中")
        onCasting(true, hello.deviceName)
    }

    /** 一帧画面：先记带宽，再按「等 IDR」与暂停态决定是喂解码器还是只计数。 */
    private fun onVideoData(frame: Protocol.Frame, hello: Handshake.Hello, stats: FlowStats) {
        stats.received++
        // 实测带宽只数画面字节：档位码率表写的就是视频，掺进声音会把「撑不住」读成撑得住
        val arrivedAtMs = System.currentTimeMillis()
        val arrivedAtUs = System.nanoTime() / 1_000
        bandwidth.add(frame.payload.size, frame.ptsUs, arrivedAtMs)
        // 判决按墙钟时间跑，不按帧数：拥塞时帧数自己就先掉了，
        // 借「每 30 帧查一次」的班车会让最该快的时候反而拖到十几秒
        if (arrivedAtMs - lastBandwidthPollAtMs >= BANDWIDTH_POLL_MS) {
            lastBandwidthPollAtMs = arrivedAtMs
            pollBandwidth(hello.deviceName)
        }
        val codec = decoder
        val key = frame.flags and Protocol.Flags.KEY_FRAME != 0
        if (awaitKeyFrame && !key) {
            // 新流水线没拿到 IDR 前喂 P 帧，解码器会一直不出画，只会把延迟样本拖没
            stats.droppedUntilKey++
        } else {
            if (awaitKeyFrame) Log.i(TAG, "key frame after ${stats.droppedUntilKey} drops")
            awaitKeyFrame = false
            if (codec == null) {
                if (stats.received == 1) Log.w(TAG, "video frame without surface decoder")
            } else if (!paused) {
                feedFrame(codec, frame, key, stats, arrivedAtUs)
            }
        }
        logFirstFrame(codec)
        maybeEmitMetrics(stats, codec)
        if (stats.received % 30 == 0) logProgress(hello, stats, codec)
    }

    /** 正常喂帧：先放行扣着的早到帧，晚到超容忍区的丢到下一个 IDR，早到的按主时钟扣住，其余交给解码器。 */
    private fun feedFrame(
        codec: VideoDecoder,
        frame: Protocol.Frame,
        key: Boolean,
        stats: FlowStats,
        arrivedAtUs: Long,
    ) {
        val clock = audioOut?.clockUs() ?: 0L
        releaseHeld(codec, stats, System.currentTimeMillis())
        if (clock > 0L && AvSync.videoAction(frame.ptsUs, clock, key) == AvSync.VideoAction.DROP) {
            // 晚到超容忍区只能「丢到下一个 IDR」：单独抽掉一个中间帧会断参考链、画面发花，
            // 关键帧不参与丢弃（PRD FR-09「丢非关键帧，避免花屏」）
            awaitKeyFrame = true
            requestKeyFrame()
            stats.droppedLate++
            Log.i(TAG, "video late beyond tolerance, dropping until key frame")
            return
        }
        // 画面比声音早：扣到主时钟追上来再喂，喂解码器就是上屏，没有第二次机会
        val holdMs = AvSync.holdMs(frame.ptsUs, clock)
        if (holdMs > 0) {
            stats.held++
            // 上限跟着当前档位帧率走：队列按墙钟时长封顶，不按帧数封顶（T06821）
            videoHold.capFps(ladder.step(latencyPolicy.stepIndex).fps)
            videoHold.add(HeldFrame(frame, arrivedAtUs, System.nanoTime() / 1_000), System.currentTimeMillis() + holdMs)
            return
        }
        runCatching { codec.decode(frame.payload, frame.ptsUs, arrivedAtUs) }
            .onSuccess {
                stats.decoded++
                stats.decodeFailures = 0
            }
            .onFailure { error -> onDecodeFailure(codec, error, stats) }
    }

    /** 到点的早到帧按入队顺序补喂；队列空时什么都不做。 */
    private fun releaseHeld(codec: VideoDecoder, stats: FlowStats, nowMs: Long) {
        if (videoHold.isEmpty()) return
        val handoffUs = System.nanoTime() / 1_000
        for (held in videoHold.takeDue(nowMs)) {
            // 扣帧等待从延迟样本里减掉：它衡量的是同步选择，不是这一档画质跑不跑得动
            val heldUs = handoffUs - held.holdStartUs
            runCatching { codec.decode(held.frame.payload, held.frame.ptsUs, held.arrivedAtUs, heldUs) }
                .onSuccess {
                    stats.decoded++
                    stats.decodeFailures = 0
                }
                .onFailure { error -> onDecodeFailure(codec, error, stats) }
        }
    }

    /** 主时钟换基准（硬对齐/重新对齐）：扣着的帧不能再等旧基准，立即按序放行。 */
    private fun flushHeld() {
        // 一次性放行扣着的帧会形成一小段突发，这几窗读数偏高是等待的账、不是这一档跑不动
        if (!videoHold.isEmpty()) latencyPolicy.notePipelineChange()
        val codec = decoder ?: return
        val stats = activeStats ?: return
        val handoffUs = System.nanoTime() / 1_000
        for (held in videoHold.drain()) {
            val heldUs = handoffUs - held.holdStartUs
            runCatching { codec.decode(held.frame.payload, held.frame.ptsUs, held.arrivedAtUs, heldUs) }
                .onSuccess {
                    stats.decoded++
                    stats.decodeFailures = 0
                }
                .onFailure { error -> onDecodeFailure(codec, error, stats) }
        }
    }

    /**
     * 解码失败计数：IllegalStateException 表示实例已不在执行态，当场判死；
     * 其余异常（单帧码流问题）连着几次才算解不动，避免瞬时抖动触发重谈。
     */
    private fun onDecodeFailure(codec: VideoDecoder, error: Throwable, stats: FlowStats) {
        stats.decodeFailures = if (error is IllegalStateException) DECODE_FAILURE_LIMIT else stats.decodeFailures + 1
        Log.w(TAG, "decode failed (${stats.decodeFailures}/$DECODE_FAILURE_LIMIT): ${Redactor.throwable(error)}")
        if (stats.decodeFailures < DECODE_FAILURE_LIMIT) return
        stats.decodeFailures = 0
        // 先摘掉 H.265 声明（PRD 8.7 异常表「改用 H.264 并降档」）：
        // 只要还在声明，发端就一直按 H.265 推，光降尺寸救不回来
        codec.discardUnusable()
        awaitKeyFrame = true
        fallBackToOneTierLower(error)
    }

    /** 每 30 帧打一次进度：日志、状态行与延迟/带宽/音画的例行采样。 */
    private fun logProgress(hello: Handshake.Hello, stats: FlowStats, codec: VideoDecoder?) {
        val rendered = codec?.renderedFrames ?: 0L
        logFirstFrame(codec)
        val latency = codec?.latency
        Log.i(
            TAG,
            "received=${stats.received} decoded=${stats.decoded} rendered=$rendered " +
                "等关键帧丢 ${stats.droppedUntilKey} 晚到丢 ${stats.droppedLate} 音画偏差 ${lastDriftMs}ms " +
                "音帧 ${stats.audioFrames}/已播 ${audioOut?.playedFrames ?: 0} " +
                "${latency?.summary() ?: ""}",
        )
        onStatus(
            "${hello.deviceName} · 收 ${stats.received} / 解码 ${stats.decoded} / 渲染 $rendered 帧" +
                // 状态行过去只有一个 P90，被同时当成「档位跑不跑得动」和「画面慢不慢」读（T06823）：
                // 这里固定写成「管线/含扣帧」两个数，谁看都知道主语是哪个口径。
                " · 延迟 ${latency?.percentile(90) ?: 0}/${latency?.percentileWithHold(90) ?: 0}ms" +
                "(管线/含扣帧) · 偏差 ${lastDriftMs}ms" +
                qualitySuffix(),
        )
        pollLatency(codec, hello.deviceName)
        reportQuality(codec)
        watchAudioInterrupt(hello.deviceName)
        if (stats.droppedUntilKey > perfDroppedUntilKey || stats.droppedLate > perfDroppedLate) {
            perfDroppedUntilKey = stats.droppedUntilKey
            perfDroppedLate = stats.droppedLate
            perfEvent(
                PerfTrace.Event.DROP,
                mapOf(
                    "until_key" to stats.droppedUntilKey,
                    "late" to stats.droppedLate,
                    "received" to stats.received,
                    "decoded" to stats.decoded,
                ),
            )
        }
    }

    /**
     * 每秒落一条最近窗口的 SLO 采样，供设置页「诊断指标看板」汇总。
     * 只存数字与编码名，不写设备名/地址；P90/P95 无有效样本时记 -1，界面显示「未采集」。
     *
     * 不能放在 [logProgress] 里：那里每 30 帧才跑一次，慢编码时 30 帧可能超过整个回归采样窗口，
     * 诊断看板和回归脚本都会误判成「没有收到画面」。
     */
    private fun maybeEmitMetrics(stats: FlowStats, codec: VideoDecoder?) {
        val now = System.currentTimeMillis()
        if (!PerfTrace.dueMetrics(now, perfMetricsAtMs)) return
        perfMetricsAtMs = now
        val sampled = codec?.latency?.takeIf { it.samples > 0 }
        val rendered = codec?.renderedFrames ?: 0L
        val deltaMs = now - hudLastMetricsAtMs
        val deltaFrames = rendered - hudLastRendered
        val fpsX100 = if (hudLastMetricsAtMs > 0L && deltaMs >= HUD_FPS_MIN_WINDOW_MS && deltaFrames >= 0L) {
            ((deltaFrames * 100_000L) / deltaMs).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        } else {
            PerfHudSnapshot.UNKNOWN
        }
        perfEvent(
            PerfTrace.Event.METRICS,
            mapOf(
                "p90_ms" to (sampled?.percentile(90) ?: -1L),
                "p95_ms" to (sampled?.percentile(95) ?: -1L),
                "drift_ms" to lastDriftMs,
                "received" to stats.received,
                "decoded" to stats.decoded,
                "rendered" to rendered,
                "dropped" to (stats.droppedUntilKey + stats.droppedLate),
                "audio_frames" to stats.audioFrames,
            ),
        )
        hudLastMetricsAtMs = now
        hudLastRendered = rendered
        onPerfHud(
            PerfHudSnapshot(
                fpsX100 = fpsX100,
                firstFrameAuthMs = hudFirstFrameAuthMs,
                dropped = (stats.droppedUntilKey + stats.droppedLate).toLong(),
                received = stats.received.toLong(),
                p90Ms = sampled?.percentile(90) ?: PerfHudSnapshot.UNKNOWN_LONG,
                p95Ms = sampled?.percentile(95) ?: PerfHudSnapshot.UNKNOWN_LONG,
            ),
        )
    }

    /** 一帧声音：配置帧由 [openAudio] 处理，这里只写采样并按节拍采样音画偏差。 */
    private fun onAudioData(frame: Protocol.Frame, hello: Handshake.Hello, stats: FlowStats) {
        stats.audioFrames++
        lastAudioAtMs = System.currentTimeMillis()
        val out = audioOut
        if (out == null) {
            if (stats.audioFrames == 1L) Log.i(TAG, "audio data before a usable config, ignored")
            return
        }
        if (paused) return
        runCatching { out.write(frame.payload, frame.ptsUs) }
            .onFailure {
                Log.w(TAG, "audio output failed: ${Redactor.throwable(it)}")
                closeAudio()
            }
        // 音频每 21ms 一拍，比画面还密：扣住的早到帧借这一拍放行，画面才不会卡在队列里
        decoder?.let { releaseHeld(it, stats, System.currentTimeMillis()) }
        if (stats.audioFrames % AV_SAMPLE_FRAMES == 0L) sampleAvSync(hello.deviceName)
    }

    /**
     * T08577 / FR-17 入站文本帧：只认结果帧。
     * 本轮 Android 不做被控端注入，因此文本/剪贴板/清空帧与非法帧一律忽略且不回包——
     * 免得给一个不该收到的对端回一个它读不懂的帧。
     */
    private fun onTextFrame(frame: Protocol.Frame) {
        val decoded = runCatching { TextClipboardCodec.decode(frame.payload) }.getOrNull() ?: return
        val ok = decoded as? TextClipboardCodec.Decoded.Ok ?: return
        val result = ok.frame as? TextClipboardCodec.Frame.Result ?: return
        textClipboardListener?.onTextResult(result.id, result.ok, result.code, result.length)
    }

    /** 对端控制帧：暂停/恢复/接管答复/声音开关。 */
    private fun onControl(frame: Protocol.Frame, hello: Handshake.Hello, secure: Boolean) {
        // P2A 控制是独立 CONTROL op 族；先按严格编解码分流，旧 pause/resume 仍走 SessionControl。
        val controlPacket = runCatching { ControlPacketCodec.decode(frame.payload) }.getOrNull()
        if (controlPacket != null && controlPacket.direction == ControlPacketCodec.Direction.P2A) {
            val error = P2AControlInbox.receive(frame.payload, secure)
            if (error.isNotEmpty()) {
                Log.w(TAG, "p2a control rejected: $error")
                // 门禁拒绝的 control_request 也要回 control_result(allow=false)，与 CaptureService 同口径，
                // 否则请求方要干等 35s 超时才知道被拒。
                P2AControlInbox.rejectResultPayload(controlPacket, error)?.let { payload ->
                    sendControl(payload, "p2a control reject")
                }
            }
            return
        }
        // A2P 方向此时本机是控制端：只接结果与远端停止，输入帧不应从被控端上行。
        if (controlPacket != null && controlPacket.direction == ControlPacketCodec.Direction.A2P) {
            when (controlPacket.op) {
                ControlPacketCodec.OP_RESULT -> a2pListener?.onResult(controlPacket)
                ControlPacketCodec.OP_STOP -> a2pListener?.onStop(controlPacket)
                ControlPacketCodec.OP_DISPLAY_LIST -> a2pListener?.onDisplayList(controlPacket)
                else -> Unit
            }
            return
        }
        val signal = SessionControl.decode(frame.payload)
        when (signal.op) {
            SessionControl.OP_PAUSE -> {
                paused = true
                Log.i(TAG, "paused by peer")
                onStatus("${hello.deviceName} 已暂停")
                onNotice("${hello.deviceName} 已暂停")
            }
            SessionControl.OP_RESUME -> {
                paused = false
                lastAudioAtMs = System.currentTimeMillis()
                audioGone = false
                // 暂停期间两条流各自停了一段，恢复即重新对齐，1 秒内要回到容忍区（PRD FR-09 状态迁移）
                resyncAvClock("${hello.deviceName} 恢复投屏")
                Log.i(TAG, "resumed by peer")
                onStatus("${hello.deviceName} 推流中")
                onNotice("${hello.deviceName} 推流中")
            }
            SessionControl.OP_TAKEOVER_RESULT -> {
                Log.i(TAG, "takeover answer allow=${signal.allow}")
                takeoverAnswers.offer(signal.allow)
            }
            SessionControl.OP_AUDIO -> {
                perfEvent(PerfTrace.Event.AUDIO_SWITCH, mapOf("on" to signal.allow))
                // 对方主动关了声音：这是选择，不是故障，不能等到 1 秒后弹「被占用」
                if (!signal.allow) {
                    closeAudio()
                    Log.i(TAG, "peer switched audio off")
                    onNotice("${hello.deviceName} 已关闭声音")
                } else {
                    Log.i(TAG, "peer switched audio on, waiting for its config frame")
                    onNotice("${hello.deviceName} 已打开声音")
                }
            }
            SessionControl.OP_AUDIO_SILENT -> {
                // 发送端只报「连续静音」这一事实，是否 DRM 由用户结合片源判断：
                // 接收端不把条件提示说成已检测到受保护内容。
                perfEvent(PerfTrace.Event.AUDIO_GAP, mapOf("reason" to "silent"))
                Log.w(TAG, "peer reports continuous silent audio, possible DRM or exclusive mode")
                onNotice("${hello.deviceName} · ${ErrorNotice.textFor(ErrorNotice.Cause.AUDIO_PROTECTED)}")
            }
            else -> Unit
        }
    }

    /** 收尾：只有仍属于自己才清共享状态；意外断线进恢复窗口，正常结束就撤回投屏态。 */
    private fun finishSession(
        conn: StreamConnection,
        done: CountDownLatch,
        deviceId: String,
        deviceName: String,
        byeReceived: Boolean,
    ) {
        // 接管时旧线程可能晚于新会话收尾，只有仍属于自己才清空共享状态并撤回投屏态
        val owns = activeConn === conn
        if (owns) {
            activeConn = null
            P2AControlInbox.sender = null
            paused = false
            // 声音跟着会话走：留着会让断线后的主时钟继续往前跑，续会时按假偏差乱抽帧
            closeAudio()
        }
        if (isDropped(owns, byeReceived)) {
            // PRD FS-10：短暂中断不重来，保留最后一帧并等原设备在 30 秒内回来
            startRecovery(activeDeviceId ?: deviceId, deviceName, activeDeviceKey)
        } else {
            if (owns) {
                activeDeviceId = null
                activeDeviceKey = ""
                endRequested = false
                hasCast = false
            }
            pairing.trust.releaseSession(deviceId)
            if (owns) onCasting(false, "")
        }
        done.countDown()
        if (sessionDone === done) sessionDone = null
    }

    /** 意外断线：仍持有会话、没收到 BYE、没主动结束，也没在接管，且确实推过画面。 */
    private fun isDropped(owns: Boolean, byeReceived: Boolean): Boolean =
        owns && running && !byeReceived && !endRequested && !handoverInProgress &&
            activeDeviceId != null && hasCast

    /**
     * 这条 AUTH 是否真的来自那台设备：验 [Auth.Request] 里的持有证明，只认**验签通过**的公钥。
     * 返回空串表示「这一端没证明身份」（没带公钥/签名、签名不对、或这条连接没交换过临时公钥），
     * 调用方按未锚定处理，不能当成攻击者来处理成静默期。
     */
    private fun verifiedKey(
        conn: StreamConnection,
        request: Auth.Request,
    ): String {
        val identity = request.identity() ?: return ""
        val challenge = conn.identityChallenge(request.deviceId) ?: return ""
        if (!DeviceIdentity.verify(identity.first, challenge, identity.second)) return ""
        return DeviceIdentity.toHex(identity.first)
    }

    /**
     * HELLO 之后的第一道判定（PRD FS-10）：恢复请求只认保留窗口内的原设备；
     * 窗口期内其他设备一律「正在恢复中，请稍候」，避免断线一瞬被抢占。
     * [deviceKey] 是这条连接验签通过的发送端公钥。
     */
    private fun admit(
        conn: StreamConnection,
        request: Auth.Request,
        senderName: String,
        peer: String,
        deviceKey: String,
    ): String? {
        val window = recovery.active()
        if (request.resume) {
            if (window == null || window.deviceId != request.deviceId) {
                Log.i(TAG, "resume refused for ${idHint(request.deviceId)}, window=${idHint(window?.deviceId)}")
                refuse(conn, Resume.REASON_LOST)
                onStatus("$senderName 恢复失败，需要重新连接")
                // 恢复失败不记账：FS-10 本来就是短时间内重试三次，拦它等于自己掐自己的恢复路径
                return null
            }
            // T06827：续会不认「一句自报的 deviceId + resume 标记」。公钥和被切断那次不一致，
            // 就等于有人趁断线窗口顶替原设备接走这块屏，按恢复失败收口、回到正常授权。
            if (!recovery.resumable(request.deviceId, deviceKey)) {
                Log.w(TAG, "resume identity mismatch, refused: peer=${PeerMask.mask(peer)}")
                refuse(conn, Resume.REASON_LOST)
                onStatus("$senderName 恢复失败，需要重新连接")
                return null
            }
            return resumeSession(conn, window, senderName, peer)
        }
        if (window != null && window.deviceId != request.deviceId) {
            Log.i(TAG, "recovery busy, ${idHint(request.deviceId)} denied")
            refuse(conn, Resume.REASON_BUSY)
            onStatus("$senderName 连接被拒绝：正在恢复中")
            return null
        }
        return authorize(conn, request, senderName, peer, deviceKey)
    }

    /** 原设备在保留窗口内回来：不弹授权、不重发投屏码，直接续上会话。 */
    private fun resumeSession(conn: StreamConnection, window: RecoveryWindow.Holder, senderName: String, peer: String): String {
        Log.i(TAG, "session resumed by ${idHint(window.deviceId)}")
        grant(conn, senderName, permanent = false, window.deviceId, peer)
        onStatus("$senderName 已恢复投屏")
        onNotice("$senderName 已恢复投屏")
        return window.deviceId
    }

    /** 日志里的设备标识只留尾 4 位：够对上同一次连接，不够拼出可关联的完整身份。 */
    private fun idHint(deviceId: String?): String = when {
        deviceId.isNullOrEmpty() -> "无"
        deviceId.length <= 4 -> "…" + deviceId
        else -> "…" + deviceId.takeLast(4)
    }

    /**
     * 连接意外中断：开 30 秒保留窗口，期间大屏保持最后一帧、拒绝新设备；
     * 到点仍未续会则收口并给出结论（PRD FS-10 步骤 4）。
     */
    private fun startRecovery(
        deviceId: String,
        deviceName: String,
        deviceKey: String,
    ) {
        val window = recovery.open(deviceId, deviceName, deviceKey)
        Log.i(TAG, "link lost, holding ${window.deadline - System.currentTimeMillis()}ms for ${idHint(deviceId)}")
        onRecovery(true)
        onStatus("连接中断，正在恢复")
        thread(name = "airmirror-recovery") {
            while (running) {
                val entry = recovery.peek() ?: return@thread
                if (entry.deviceId != deviceId) return@thread
                val left = entry.deadline - System.currentTimeMillis()
                if (left <= 0) break
                Thread.sleep(minOf(left, RECOVERY_POLL_MS))
            }
            if (!running) return@thread
            // 已被续会或主动收尾时 expire 返回 false，不能误判成超时
            if (!recovery.expire(deviceId)) return@thread
            Log.i(TAG, "recovery window expired for ${idHint(deviceId)}")
            activeDeviceId = null
            activeDeviceKey = ""
            hasCast = false
            pairing.trust.releaseSession(deviceId)
            onRecovery(false)
            onCasting(false, "")
            onStatus("断线超过 30 秒，已结束投屏")
        }
    }

    /** 未授权设备不上屏：HELLO 之后必须先过 AUTH，过不了就直接回错误并断开。 @return 放行后的设备标识 */
    private fun authorize(
        conn: StreamConnection,
        request: Auth.Request,
        senderName: String,
        peer: String,
        deviceKey: String,
    ): String? {
        // 来源维度拦「换 IP 重来的同一台设备」，设备维度拦「换设备标识重来的同一个来源」，两道门各挡一半
        val secondsLeft = pairing.throttle.secondsLeft(request.deviceId)
        if (secondsLeft > 0) {
            val reason = throttledText(secondsLeft)
            refuse(conn, reason)
            Log.i(TAG, "device throttled: $secondsLeft left")
            onStatus("$senderName 连接过于频繁，请 $secondsLeft 秒后再试")
            return null
        }
        // 递了公钥却验不过签名 = 有人拿别人的 deviceId 冒充已信任设备，这必须留一行
        if (deviceKey.isEmpty() && request.identity() != null) {
            Log.w(TAG, "identity proof refused: peer=${PeerMask.mask(peer)} device=${idHint(request.deviceId)}")
        }
        val verdict = pairing.gate.authorize(request.deviceId, senderName, request.credential, peer, deviceKey)
        return when (verdict) {
            is AuthGate.Verdict.Authorized -> {
                grant(conn, verdict.deviceName, verdict.permanent, request.deviceId, peer)
                request.deviceId
            }
            is AuthGate.Verdict.PendingPrompt -> {
                onPrompt(Prompt(verdict.deviceId, verdict.deviceName, verdict.autoAllowAt))
                val allowed = awaitDecision(verdict.autoAllowAt)
                if (allowed) {
                    val confirmed = pairing.gate.confirm(
                        verdict.deviceId,
                        verdict.deviceName,
                        permanent = true,
                        deviceKey = verdict.deviceKey,
                    )
                    grant(conn, confirmed.deviceName, confirmed.permanent, verdict.deviceId, peer)
                    verdict.deviceId
                } else {
                    // 用户点「拒绝」时界面已自行收起；超时无人表态时界面还挂着这条请求，
                    // 不通知它收起，大屏就会一直问一个已经断开的设备
                    onPromptDismissed()
                    pairing.gate.decline(verdict.deviceId)
                    refuse(conn, "已拒绝")
                    onStatus("已拒绝 $senderName 的投屏请求")
                    countRefusal(peer, verdict.deviceId)
                    null
                }
            }
            is AuthGate.Verdict.TakeoverRequired -> handOver(conn, verdict, peer)
            is AuthGate.Verdict.Rejected -> {
                val reason = when (verdict.reason) {
                    AuthGate.Refused.TOO_MANY_ATTEMPTS -> "投屏码错误次数过多"
                    AuthGate.Refused.ALREADY_USED -> "投屏码已用过"
                    AuthGate.Refused.SESSION_BUSY -> SESSION_BUSY_TEXT
                    // 静默期内连输码的机会都没有（authorize 判码之前就返回了），
                    // 说「投屏码不正确」会让用户白跑一轮重新读码
                    AuthGate.Refused.NOT_TRUSTED -> "大屏已拒绝"
                    AuthGate.Refused.PIN_REQUIRED -> "电视要求输入 4 位 PIN"
                    AuthGate.Refused.PIN_WRONG -> "PIN 不正确"
                    AuthGate.Refused.PIN_LOCKED -> "PIN 已锁定，${verdict.secondsLeft} 秒后可重试"
                    AuthGate.Refused.TRUSTED_ONLY -> "仅允许已信任设备连接"
                    else -> "投屏码不正确"
                }
                if (verdict.reason == AuthGate.Refused.TOO_MANY_ATTEMPTS) {
                    onStatus("有设备正在尝试连接，已临时锁定投屏码")
                }
                if (verdict.reason == AuthGate.Refused.PIN_LOCKED) {
                    onStatus("有设备 PIN 连续输错，已锁定 ${verdict.secondsLeft} 秒")
                    Log.i(TAG, "pin lock engaged: peer=${PeerMask.mask(peer)} for ${verdict.secondsLeft}s")
                }
                refuse(conn, reason)
                onStatus("$senderName 连接被拒绝：$reason")
                blockedOut(verdict.reason, peer, request.deviceId)
                null
            }
        }
    }

    /** 被拒连接记账。会话被占用属正常产品状态（FS-09 走接管），不计进来，否则正常用户多点几次就被自己拦死。 */
    private fun blockedOut(refused: AuthGate.Refused, peer: String, deviceId: String) {
        if (refused != AuthGate.Refused.SESSION_BUSY) countRefusal(peer, deviceId)
    }

    /** 来源与设备各记一笔，任一维度撞满阈值就进静默期。 */
    private fun countRefusal(peer: String, deviceId: String) {
        val peerBlock = pairing.throttle.refuse(peer)
        val deviceBlock = pairing.throttle.refuse(deviceId)
        val secondsLeft = maxOf(pairing.throttle.secondsLeft(peer), pairing.throttle.secondsLeft(deviceId))
        if (secondsLeft > 0) {
            Log.i(TAG, "abuse guard on: peer=${peerBlock / 1000}s device=${deviceBlock / 1000}s silent")
        }
    }

    /**
     * 第二台设备凭据有效但已有会话（PRD FS-09 步骤 4/5）：先请当前发送端表态；
     * 允许则「先停旧会话，再让新设备上屏」，拒绝或 60 秒无响应则保留原会话。
     */
    private fun handOver(conn: StreamConnection, verdict: AuthGate.Verdict.TakeoverRequired, peer: String): String? {
        val old = activeConn
        val oldId = activeDeviceId
        if (old == null || oldId == null) return promoteDirectly(conn, verdict, peer)
        handoverInProgress = true
        try {
            Log.i(TAG, "takeover: ${verdict.deviceName} requests, current=$oldId")
            onStatus("${verdict.deviceName} 请求接管")
            onNotice("${verdict.deviceName} 请求接管")
            takeoverAnswers.clear()
            val notified = runCatching {
                old.send(Protocol.Frame(Protocol.Type.CONTROL, payload = SessionControl.takeover(verdict.deviceName)))
            }.isSuccess
            if (!notified) {
                // 旧连接已经写不进去：按等价于旧会话结束处理，释放后再放行新设备
                Log.w(TAG, "takeover request not delivered, dropping dead session $oldId")
                runCatching { old.close() }
                val stopped = sessionDone?.await(TAKEOVER_STOP_WAIT_MS, TimeUnit.MILLISECONDS) ?: false
                if (!stopped) Log.w(TAG, "takeover: dead session $oldId did not stop within ${TAKEOVER_STOP_WAIT_MS}ms")
                pairing.trust.releaseSession(oldId)
                return promoteDirectly(conn, verdict, peer)
            }
            when (awaitTakeoverAnswer(old)) {
                false -> {
                    Log.i(TAG, "takeover refused by $oldId")
                    onStatus("已拒绝 ${verdict.deviceName} 的接管请求，继续投屏")
                    onNotice("已拒绝 ${verdict.deviceName} 的接管请求")
                    refuse(conn, SESSION_BUSY_TEXT)
                    return null
                }
                null -> {
                    // PRD FS-09「接管超时」：60 秒无响应按拒绝处理，原会话不动
                    Log.i(TAG, "takeover timed out, keeping $oldId")
                    onStatus("对方未响应，已保留当前会话")
                    onNotice("对方未响应，已保留当前会话")
                    refuse(conn, SESSION_BUSY_TEXT)
                    return null
                }
                true -> Unit
            }
            Log.i(TAG, "takeover approved by $oldId")
            // 先执行停止：旧会话彻底结束并释放占用后才给新设备授权（PRD「先执行停止，再处理接管请求」）
            runCatching { old.send(Protocol.Frame(Protocol.Type.BYE)) }
            old.close()
            val stopped = sessionDone?.await(TAKEOVER_STOP_WAIT_MS, TimeUnit.MILLISECONDS) ?: false
            if (!stopped) Log.w(TAG, "takeover: session $oldId did not stop within ${TAKEOVER_STOP_WAIT_MS}ms")
            pairing.trust.releaseSession(oldId)
            return promoteDirectly(conn, verdict, peer)
        } finally {
            handoverInProgress = false
        }
    }

    /** 没有可通知的旧发送端（会话刚好结束）或旧会话已释放时，直接按接管结果建立新会话。 */
    private fun promoteDirectly(conn: StreamConnection, verdict: AuthGate.Verdict.TakeoverRequired, peer: String): String? {
        val promoted = pairing.gate.promote(verdict.deviceId, verdict.deviceName, verdict.permanent)
        if (promoted == null) {
            refuse(conn, SESSION_BUSY_TEXT)
            onStatus("${verdict.deviceName} 接管失败，已保留当前会话")
            onNotice("${verdict.deviceName} 接管失败，已保留当前会话")
            return null
        }
        Log.i(TAG, "takeover complete: ${promoted.deviceName}")
        grant(conn, promoted.deviceName, promoted.permanent, verdict.deviceId, peer)
        onCasting(true, promoted.deviceName)
        return verdict.deviceId
    }

    /**
     * 等当前发送端的回答：true=让出，false=明确拒绝，null=60 秒超时。
     * 期间旧会话自行结束（网络断开或大屏按了结束）也视为可以换人。
     */
    private fun awaitTakeoverAnswer(old: StreamConnection): Boolean? {
        val deadline = System.currentTimeMillis() + TAKEOVER_TIMEOUT_MS
        while (running && System.currentTimeMillis() < deadline) {
            takeoverAnswers.poll(TAKEOVER_POLL_MS, TimeUnit.MILLISECONDS)?.let { return it }
            if (activeConn !== old) return true
        }
        return null
    }

    private fun grant(conn: StreamConnection, deviceName: String, permanent: Boolean, deviceId: String, peer: String) {
        grantedAtNano = System.nanoTime()
        configAtNano = 0L
        perfEvent(PerfTrace.Event.AUTH, mapOf("result" to "allow", "permanent" to permanent))
        if (permanent) pairing.persistTrusted()
        // 授权成功是这个闸门唯一的清零点：之前打错几次码的正常用户，不该继续背着静默期
        pairing.throttle.allow(peer)
        pairing.throttle.allow(deviceId)
        // 正常授权 / 恢复成功都代表窗口结束，收掉大屏上的恢复提示
        recovery.close()
        onRecovery(false)
        endRequested = false
        conn.send(Protocol.Frame(Protocol.Type.AUTH_RESULT, payload = Auth.result(true, if (permanent) "trusted" else "")))
        sendCeiling(conn)
        onStatus("$deviceName 已连接")
    }

    /**
     * 授权通过后立刻把本机画质上限告诉发端（PRD 8.4 能力协商）：
     * 发端原来按自己屏幕原样编码，1080x2400 这种尺寸老盒子根本解不动。
     *
     * 上限取三者中最低的一档：分级 ∩ 硬解、4K 四道门、用户锁定的档位（PRD FS-05）。
     * 四道门没过就不上报 4K，设置页里也不出现那一档——承诺了放不出来才是问题。
     */
    private fun sendCeiling(conn: StreamConnection) {
        val capability = QualityTiers.receiverCeiling(gradePolicy, gradeFacts)
        val report = gateReport()
        val tier = QualityTiers.lockWithin(QualityTiers.lower(capability, report.maxTier), qualityLock)
        ceiling = tier
        hevcDeclared = !hevcBanned && CodecProbe.hardwareDecoder(VideoCodec.HEVC, tier.width, tier.height)
        latencyPolicy.locked = qualityLock != null
        Log.i(TAG, "ceiling ${tier.label} decode ${if (hevcDeclared) "H.264+H.265" else VideoCodec.AVC.display}" +
            " gates=${report.maxTier.label} transport=${transportOverride ?: gateInputs.transport} lock=${qualityLock?.label ?: "auto"}")
        latencyPolicy.reset()
        rebuildLadder(tier)
        runCatching { conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = Limit.encode(ceilingOf(tier)))) }
            .onFailure { Log.w(TAG, "ceiling not delivered: ${Redactor.throwable(it)}") }
    }

    /**
     * 大屏改了画质锁定（设置页 → 自动/某一档）：重新谈一次上限。
     * 没有活动连接时只记下锁定值，等下次授权建会话时 [sendCeiling] 自然带上。
     * 重谈会把延迟降级状态带回新基线：用户刚做过选择，从这一格重新观察才是对的。
     */
    fun applyQualityLock(lock: QualityTier?) {
        if (lock == qualityLock) return
        qualityLock = lock
        latencyPolicy.locked = lock != null
        Log.i(TAG, "quality lock -> ${lock?.label ?: "auto"}")
        val conn = activeConn ?: return
        // 设置页在主线程调用：枚举解码器与写 socket 都不能留在这里。主线程写 socket 会被系统
        // 拦成 NetworkOnMainThreadException，而 sendCeiling 内的 runCatching 会把它当成一次
        // 「上限没送到」吞掉——用户改了锁定档位，发送端却一直按旧档位推流。
        thread(name = "airmirror-quality-lock") { sendCeiling(conn) }
    }

    /**
     * 解不动就降一档重谈（PRD FS-12「已切换到兼容模式」）：不弹窗，
     * 状态栏提示一次并把新的上限回写对端，对端下一个 CONFIG 会按低档发来。
     *
     * 建解码器失败和跑着跑着一直解不出画面都走这里，因为对用户是同一件事：画面回不来。
     *
     * 先摘编码再降档（PRD 8.7 异常表「不支持 H.265 硬解 → 改用 H.264 并降档」）：
     * 只要本机声明过 H.265，发端就会一直按 H.265 推流，光降尺寸救不回来——
     * 每来一个 CONFIG 都会在同一处失败。所以第一步是把 H.265 从声明里去掉、
     * 按同一档重谈（发端换回 H.264），仍然解不动才继续降档。
     */
    private fun fallBackToOneTierLower(error: Throwable) {
        Log.w(TAG, "decoder unusable: ${error.message}")
        if (hevcDeclared) {
            hevcBanned = true
            hevcDeclared = false
            val notice = ErrorNotice.textFor(ErrorNotice.Cause.CODEC_FALLBACK)
            sendControl(Limit.encode(ceilingOf(ceiling)), "drop H.265 declaration")
            onStatus(notice)
            onNotice(notice)
            return
        }
        val lower = QualityTiers.downgrade(ceiling)
        if (lower == ceiling) {
            onStatus(ErrorNotice.textFor(ErrorNotice.Cause.DECODE_UNSUPPORTED))
            onNotice(ErrorNotice.textFor(ErrorNotice.Cause.DECODE_UNSUPPORTED))
            return
        }
        ceiling = lower
        rebuildLadder(lower)
        sendControl(Limit.encode(ceilingOf(lower)), "ceiling ${lower.label}")
        onStatus("已切换到兼容模式 · ${lower.label}")
        onNotice("已切换到兼容模式 · ${lower.label}")
    }

    private fun ceilingOf(tier: QualityTier, fps: Int = tier.fps) = Limit.Ceiling(
        tier.width,
        tier.height,
        fps,
        tier.maxBitRateKbps,
        tier.label,
        // 只声明真探测到的硬解；没 H.265 硬解时发出去的上限和老版本逐字节一致
        if (hevcDeclared) setOf(VideoCodec.AVC, VideoCodec.HEVC) else setOf(VideoCodec.AVC),
    )

    /**
     * 降档序列的基线取「本机上限 ∩ 对端实际推流档位」中更低的一档：
     * 手机自己只编到 720p 时，从本机 1080p 上限起步的阶梯第一刀砍下去还是 720p，
     * 等于发了个不动画质的通知，延迟永远不会好转。
     */
    private fun rebuildLadder(base: QualityTier) {
        val start = if (base.rank > ceiling.rank) base else ceiling
        if (!start.isUsable || ladder.step(0).tier == start) return
        val current = ladder.step(latencyPolicy.stepIndex)
        ladder = LatencyLadder(start)
        latencyPolicy.anchorAt(ladder.indexNearest(current.tier, current.fps))
        // 阶梯重建 = 发送端要换档重建编码器，头几窗的成串帧不能当成新档位跑不动
        latencyPolicy.notePipelineChange()
        Log.i(TAG, "latency ladder: ${ladder.steps.joinToString(" → ") { it.text() }} 当前第 ${latencyPolicy.stepIndex} 档")
    }

    /** 周期性统计里带上当前画质档，降过档后大屏不会以为还在原档位跑（PRD 13.1） */
    private fun qualitySuffix(): String {
        val index = latencyPolicy.stepIndex
        return if (index == 0) "" else " · ${ladder.step(index).text()}"
    }

    /**
     * 每个统计窗口判一次延迟，超标就按 REQ-077 的顺序动画质：先降帧率、帧率到底再降分辨率。
     * 只改上限、绝不停流——PRD 写明降级过程「不出现黑屏」，所以到最低档后原地保持。
     * 提示走一次性浮层（REQ-295「角标提示，不弹窗」）。
     */
    private fun pollLatency(codec: VideoDecoder?, deviceName: String) {
        val window = codec?.takeLatencyWindow() ?: return
        val decision = latencyPolicy.onWindow(window, ladder.steps.size)
        Log.i(TAG, "latency ${window.text()} ${decision.move} ${decision.reason}")
        if (decision.move == LatencyMove.KEEP) return
        if (decision.move == LatencyMove.NOTIFY) {
            // 用户锁了档位：一格画质都不动，只把「这一档放不稳」说清楚（PRD FS-05 手动锁定）
            val text = ErrorNotice.tierUnstable(ladder.step(decision.stepIndex).tier.label)
            onNotice("$deviceName · $text")
            onStatus("$deviceName · $text")
            return
        }
        val step = ladder.step(decision.stepIndex)
        sendControl(Limit.encode(ceilingOf(step.tier, step.fps)), "latency ${step.text()}")
        val text = when (decision.move) {
            LatencyMove.DEGRADE -> "延迟偏高，画质已降到 ${step.text()}"
            else -> "延迟恢复，画质升回 ${step.text()}"
        }
        onNotice("$deviceName · $text")
        onStatus("$deviceName · $text")
    }

    /**
     * 带宽骤降直跳（PRD FS-05 异常表「可用带宽低于当前档位下限 → 不弹窗，直接跳到可维持档位」）。
     * 与延迟降级分开看：延迟超标是「体验不达标」，逐级试探有意义；
     * 实测带宽撑不住这一档是「根本放不下」，逐级降等于把同一个失败重复好几遍，每遍还要等 IDR。
     * 锁定时不跳，只提示——PRD 写明锁定后不自动升降。
     * 调用节奏由墙钟时间决定（[BANDWIDTH_POLL_MS]），不搭「每 30 帧」那趟车：
     * 拥塞时帧数先掉，搭车的判决会在最需要快的时候拖到十几秒（实测 10.8 秒）。
     *
     * 「撑不住」的证据分两种，取用顺序不能反：
     * ① 发送端给了可用 pts → 只看媒体时钟是否被压住。这与内容无关，静止画面字节再少也不会被误判成骤降；
     * ② 老发送端 pts 恒为 0（无从判断）→ 只能退回字节速率低于档位下限，此时静止画面会误判，
     *    但代价只是降一档画质，比链路真崩了却不动要好。
     */
    private fun pollBandwidth(deviceName: String) {
        val sustained = bandwidth.sustainedKbps()
        val current = ladder.step(latencyPolicy.stepIndex)
        val collapse = if (bandwidth.hasMediaClock) {
            bandwidth.isStarved()
        } else {
            sustained in 1 until current.tier.minBitRateKbps
        }
        if (!collapse) return
        val byRate = QualityTiers.tierWithinBandwidth(sustained)
        // 媒体时钟已经压住了：这一档既然放不下，至少让出一档，
        // 哪怕到达速率读数看着还踩着下限（时钟堵 = 编码器想发的比链路给的多）
        val byClock = if (bandwidth.isStarved()) QualityTiers.downgrade(current.tier) else QualityTier.UHD60
        val fit = QualityTiers.lower(byRate, byClock)
        if (fit.rank <= current.tier.rank) return
        val index = ladder.indexOfTierAtOrBelow(fit)
        if (index < 0 || index <= latencyPolicy.stepIndex) return
        val step = ladder.step(index)
        val cause = if (bandwidth.isStarved()) "媒体时间落后墙钟" else "仅到达 ${sustained}kbps"
        Log.i(TAG, "bandwidth $cause cannot hold ${current.tier.label}, jump to ${step.text()} (step $index)")
        if (latencyPolicy.locked) {
            val text = ErrorNotice.tierUnstable(current.tier.label)
            onNotice("$deviceName · $text")
            onStatus("$deviceName · $text")
            return
        }
        latencyPolicy.anchorAt(index)
        latencyPolicy.notePipelineChange()
        sendControl(Limit.encode(ceilingOf(step.tier, step.fps)), "bandwidth ${sustained}kbps")
        val headline = ErrorNotice.noticeFor(ErrorNotice.Cause.BANDWIDTH_JUMP).headline
        onNotice("$deviceName · $headline · 现在 ${step.text()}")
        onStatus("$deviceName · $headline · 现在 ${step.text()}")
    }

    /**
     * 画面角标的读数（PRD FS-05「用户可开启角标查看当前分辨率与码率」）：
     * 分辨率取编码器真正送来的画幅，码率取本窗实测的入流速率——都来自链路事实，不报协商意图。
     * 传 kbps：镜像静止画面约 50kbps，换成 Mbps 取整角标就会写「0 Mbps」。
     */
    private fun reportQuality(codec: VideoDecoder?) {
        val decoder = codec ?: return
        val width = decoder.codedWidth
        if (width <= 0) return
        onQualityReadout(width, decoder.codedHeight, bandwidth.liveKbps(System.currentTimeMillis()))
    }

    /**
     * 收到音频描述帧：按它建一条 AAC → 声卡的输出流水线（PRD FR-09「以音频为主时钟」）。
     *
     * 建不起来也不许动画面：PRD 的口径是声音出问题只提示，会话不中断。
     */
    private fun openAudio(payload: ByteArray, deviceName: String) {
        val spec = AudioFormat.decode(payload)
        if (spec == null) {
            Log.w(TAG, "audio config unusable: ${String(payload, Charsets.UTF_8)}")
            onNotice(ErrorNotice.textFor(ErrorNotice.Cause.DECODE_UNSUPPORTED))
            return
        }
        if (!AudioDevices.hasOutput(context)) {
            Log.w(TAG, "no audio output device, keep video only")
            onNotice(ErrorNotice.textFor(ErrorNotice.Cause.NO_SPEAKER))
            onStatus("$deviceName · ${ErrorNotice.noticeFor(ErrorNotice.Cause.NO_SPEAKER).headline}")
            return
        }
        closeAudio()
        val opened = runCatching { AudioOut(spec) }
        val out = opened.getOrNull()
        if (out == null) {
            Log.w(TAG, "audio pipeline unavailable: ${Redactor.throwable(opened.exceptionOrNull())}")
            onNotice(ErrorNotice.textFor(ErrorNotice.Cause.DECODE_UNSUPPORTED))
            return
        }
        audioOut = out
        audioGone = false
        lastAudioAtMs = System.currentTimeMillis()
        resyncAvClock("$deviceName 投屏中")
        perfEvent(
            PerfTrace.Event.AUDIO_OPEN,
            mapOf("sr" to spec.sampleRate, "ch" to spec.channels, "codec" to spec.codec),
        )
        Log.i(TAG, "audio pipeline up: ${spec.sampleRate}Hz/${spec.channels}ch ${spec.codec}")
    }

    private fun closeAudio() {
        val out = audioOut
        audioOut = null
        audioGone = false
        lastDriftMs = 0
        out?.release()
    }

    /**
     * 主时钟重新对齐（暂停恢复、音频重新出现、换流水线都走这里）：
     * 清掉缓冲里的旧声音，画面与新基准从这一拍起算，1 秒的回到容忍区窗口从头计。
     */
    private fun resyncAvClock(statusText: String) {
        val now = System.currentTimeMillis()
        avSync.onResync(now)
        pacer.reset()
        audioOut?.hardAlign()
        flushHeld()
        Log.i(TAG, "av clock re-anchored, back in tolerance within ${AvSync.RESYNC_WINDOW_MS}ms")
        onStatus("$statusText · 重新对齐音画")
    }

    /**
     * 音画偏差取样（PRD FR-09）：音频主时钟与画面 pts 共用发送端时间轴，
     * 直接比较两者即可；不能拿接收端 nanoTime 去减发送端 pts（两台机器没有共同零点）。
     * 正数=画面 pts 领先音频主时钟，即声音落在后面。
     */
    private fun sampleAvSync(deviceName: String) {
        val out = audioOut ?: return
        val clock = out.clockUs()
        if (clock == 0L) return
        val nowNano = System.nanoTime()
        val lastFrameNano = decoder?.lastRenderedAtNano ?: 0L
        // 静止画面不产生新帧：上一帧 pts 停在原地，音频时钟却一直走，拿旧 pts 比会得到
        // 越来越负的假偏差（实测静止 1~2 秒就触发连续硬对齐，把 1080p 一路降到 480p）。
        // 只有刚上屏的新帧才代表当前画面时间；画面静止期间暂停判定，并清掉未完成的对齐计数。
        if (!AvSync.hasFreshVideo(nowNano, lastFrameNano)) {
            val stalePts = decoder?.lastRenderedPtsUs ?: 0L
            avSync.onVideoIdle()
            pacer.reset()
            val now = System.currentTimeMillis()
            if (now - avLoggedAtMs >= AV_LOG_INTERVAL_MS) {
                avLoggedAtMs = now
                val idleMs = if (lastFrameNano > 0L) (nowNano - lastFrameNano) / 1_000_000L else -1L
                Log.i(
                    TAG,
                    "av-drift skipped: video idle ${idleMs}ms 画面PTS ${stalePts / 1_000}ms 音频时钟 ${clock / 1_000}ms",
                )
            }
            return
        }
        val videoPts = decoder?.lastRenderedPtsUs ?: 0L
        // 画面一帧都没上屏时不比对：拿 0 当时间戳会算出一个假的巨大偏差，直接把声音抽花
        if (videoPts == 0L) return
        val driftMs = ((videoPts - clock) / 1_000).toInt()
        lastDriftMs = driftMs
        val now = System.currentTimeMillis()
        val action = avSync.onDrift(kotlin.math.abs(driftMs), now)
        if (now - avLoggedAtMs >= AV_LOG_INTERVAL_MS) {
            avLoggedAtMs = now
            // 两种口径同时打印：对送卡钟（现有 AC-03 用的这个）与对耳朵（扣掉声卡未发声段后的真值）。
            // 量不到出声时间戳时打 UNKNOWN，不用 0 冒充「已对齐」（T06822）。
            val lead = out.clockLeadMs()
            val ear = AvSync.audibleDriftMs(driftMs, lead)
            // 本窗扣帧时长与两个口径的画面延迟一起打，取证脚本不用再猜「p90 是哪个口径」（T06823）。
            // 没有窗口快照时打 UNKNOWN，不用 0 冒充「没有等待」。
            val holdWin = decoder?.peekLatencyWindow()
            val holdText = holdWin?.let { "p50=${it.holdP50Ms}ms p90=${it.holdP90Ms}ms 扣过 ${it.holdFrames}/${it.frames} 帧" } ?: "UNKNOWN"
            val p90Text = holdWin?.let { "${it.p90Ms}/${it.p90WithHoldMs}ms" } ?: "UNKNOWN"
            Log.i(
                TAG,
                "av-drift ${driftMs}ms 画面PTS ${videoPts / 1_000}ms 音频时钟 ${clock / 1_000}ms " +
                    "缓冲 ${out.levelMs()}ms 扣帧 队列=${videoHold.size()}/峰值=${videoHold.peak} "
                        + "累计=${activeStats?.held ?: 0} 提前放行=${videoHold.forced} "
                        + "扣帧时长=$holdText 画面延迟(管线/含扣帧)p90=$p90Text win=${holdWin?.seq ?: "UNKNOWN"} "
                        + "钟领先发声=${lead ?: "UNKNOWN"}ms 对耳=${ear?.toString() ?: "UNKNOWN"}ms "
                        + "欠载=${out.underrunCountOrNull()?.toString() ?: "UNKNOWN"} -> $action/${avSync.state}",
            )
        }
        when (action) {
            AvSync.Action.NONE, AvSync.Action.MICRO_ADJUST -> {
                val move = pacer.onBuffer(AvSync.correction(driftMs, out.levelMs()))
                when (move.action) {
                    AvSync.Pacer.Action.SKIP -> out.skip(move.amount)

                    AvSync.Pacer.Action.PAD -> out.pad(move.amount)
                    AvSync.Pacer.Action.NONE -> Unit
                }
            }

            AvSync.Action.HARD_ALIGN -> {
                // 一次跳变把声音拉到画面那一侧（PRD「允许一帧内的轻微跳变」），欠账按新基准重算
                out.hardAlign()
                pacer.reset()
                flushHeld()
                avSync.afterHardAlign()
                // PRD FR-09 异常表：长时间偏差「不提示用户」，只做硬对齐。
                // 旧实现每秒弹一次 3 秒浮层，浮层永远顶不掉，正是用户看到的“反复提示”。
                Log.i(TAG, "hard align at ${driftMs}ms drift, streak=${avSync.hardAlignStreak}")
            }

            AvSync.Action.DOWNGRADE -> downgradeForAvDrift(deviceName, driftMs)
        }
    }

    /**
     * 连续三次硬对齐仍拉不回来（PRD FR-09「连续三次则降档」）：
     * 说明这条链路撑不住当前码率的缓冲深度，降一档比继续抽声音有效。
     */
    private fun downgradeForAvDrift(deviceName: String, driftMs: Int) {
        avDowngrades++
        // 手动锁定画质是用户的明确选择（PRD FS-05）：音画降档也必须让路，
        // 否则用户锁了 1080p60 仍会被 AV 逻辑一路压到 480p，观感只会更差。
        val lock = qualityLock
        if (lock != null) {
            Log.i(TAG, "av drift ${driftMs}ms, quality locked at ${lock.label}, keep stream")
            return
        }
        val lower = QualityTiers.downgrade(ceiling)
        if (lower == ceiling) {
            // 已经在最低档：继续“降”没有意义。PRD 异常表要求不提示用户，这里只记日志；
            // 每 3 次硬对齐再弹一次“已在最低档”正是用户看到的另一条重复提示。
            Log.w(TAG, "av drift ${driftMs}ms at lowest tier ${ceiling.label}, keeping stream")
            return
        }
        ceiling = lower
        rebuildLadder(lower)
        sendControl(Limit.encode(ceilingOf(lower)), "av-sync ceiling ${lower.label}")
        Log.i(TAG, "av drift ${driftMs}ms -> tier ${lower.label}")
        onStatus("$deviceName · 音画偏差过大，画质已降到 ${lower.label}")
        pacer.reset()
    }

    /** 声音轨超 1 秒没帧 = 被来电或其他应用占用：只提示，画面照投（PRD FS-01/FS-06 异常表）。 */
    private fun watchAudioInterrupt(deviceName: String) {
        if (audioOut == null || paused) return
        val now = System.currentTimeMillis()
        val interrupted = AvSync.audioInterrupted(lastAudioAtMs, now)
        if (interrupted && !audioGone) {
            audioGone = true
            perfEvent(PerfTrace.Event.AUDIO_GAP, mapOf("ms" to AvSync.INTERRUPT_MS))
            Log.w(TAG, "audio stream silent for more than ${AvSync.INTERRUPT_MS}ms")
            onNotice("$deviceName · ${ErrorNotice.noticeFor(ErrorNotice.Cause.AUDIO_INTERRUPTED).headline}")
        } else if (!interrupted && audioGone) {
            audioGone = false
            resyncAvClock("$deviceName 声音已恢复")
        }
    }

    /**
     * 首帧时延打点（PRD 14.1 与 FS-01「在规定的时间内出现首帧」）：
     * 分别给「编码配置到达→上屏」和「授权通过→上屏」两个口径，后者含协商与首帧编码等待。
     */
    private fun logFirstFrame(decoder: VideoDecoder?) {
        val first = decoder?.firstRenderAtNano ?: 0L
        if (!PerfTrace.shouldLogFirstFrame(first, loggedFirstRenderNano)) return
        loggedFirstRenderNano = first
        val fromConfig = if (configAtNano > 0L) (first - configAtNano) / 1_000_000 else -1L
        val fromAuth = if (grantedAtNano > 0L) (first - grantedAtNano) / 1_000_000 else -1L
        hudFirstFrameAuthMs = fromAuth
        perfEvent(
            PerfTrace.Event.FIRST_FRAME,
            mapOf("config_ms" to fromConfig, "auth_ms" to fromAuth),
        )
        Log.i(TAG, "first frame config+${fromConfig}ms auth+${fromAuth}ms")
    }

    private fun perfEvent(event: String, fields: Map<String, Any?> = emptyMap()) {
        if (perfSessionId.isEmpty()) return
        perf.mark(event, perfSessionId, fields)
    }

    private fun refuse(conn: StreamConnection, reason: String) {
        runCatching { conn.send(Protocol.Frame(Protocol.Type.AUTH_RESULT, payload = Auth.result(false, reason))) }
    }

    /** 记账键取对端地址；拿不到就返回空串，[ConnectThrottle] 对空键一律不拦，免得把无关设备捆一起误伤。 */
    private fun peerAddress(socket: Socket): String =
        runCatching { socket.inetAddress.hostAddress }.getOrNull().orEmpty()

    private fun throttledText(secondsLeft: Int) = "连接过于频繁，请 $secondsLeft 秒后再试"

    private fun readAuth(conn: StreamConnection): Auth.Request? {
        conn.setReadTimeout(AUTH_TIMEOUT_MS)
        return try {
            while (running) {
                val frame = conn.receive() ?: return null
                if (frame.type == Protocol.Type.AUTH) return Auth.parseRequest(frame.payload)
            }
            null
        } catch (e: IOException) {
            Log.i(TAG, "no AUTH received: ${Redactor.throwable(e)}")
            null
        } finally {
            conn.setReadTimeout(0)
        }
    }

    /** 自动允许开启时 5 秒无操作即放行；关闭时最长等 60 秒无人表态则拒绝。 */
    private fun awaitDecision(autoAllowAt: Long): Boolean {
        // 上一个提示超时后可能还留着没人取的表态，先丢掉，否则会被当成对当前提示的回答
        decision.clear()
        val autoAllow = autoAllowAt != Long.MAX_VALUE
        val budget = if (autoAllow) (autoAllowAt - System.currentTimeMillis()).coerceAtLeast(0L) else PROMPT_MAX_WAIT_MS
        return decision.poll(budget, TimeUnit.MILLISECONDS) ?: autoAllow
    }

    fun stop() {
        running = false
        decision.offer(false)
        takeoverAnswers.offer(false)
        recovery.close()
        endRequested = false
        // T08577：会话收口时清掉文本/剪贴板缓存；连接此时可能已经关掉，发不出 clear 只记一笔。
        runCatching { textClipboard?.close() }
        textClipboard = null
        textGate = null
        // 发送线程只随显式 stop() 收口；shutdownNow 之后 sendOffMain 一律按队列满/收口拒绝。
        // 注意：应用代码目前只在测试与显式 teardown 走到这里，ReceiverHost.shutdown() 刻意不动会话，
        // 所以实际运行时这条线程与进程同寿（daemon，单线程，不阻塞退出）。
        endTextSending()
        runCatching { textSender.shutdownNow() }
        peerTextInputSupported = false
        peerClipboardSyncSupported = false
        runCatching { server.close() }
        clients.toList().forEach { socket -> runCatching { socket.close() } }
        clients.clear()
        // 跨网不经过 server.accept，必须单独收口，否则 stop 后隧道线程还挂在那里
        tunnels.toList().forEach { tunnel -> runCatching { tunnel.close() } }
        tunnels.clear()
        advertiser?.stop()
        advertiser = null
        worker?.join(1_000)
        worker = null
        decoder?.release()
        decoder = null
        closeAudio()
        pairing.trust.active()?.let { pairing.trust.releaseSession(it) }
        Log.i(TAG, "session stopped")
    }

    private companion object {
        const val TAG = "AirMirrorReceiver"

        /** 文本/剪贴板发送的排队上限：对端卡死时宁可拒绝，也不无限占内存。 */
        const val TEXT_SEND_QUEUE = 16
        /** 文件共享目录：应用专属外部目录下，卸载即清理，不触碰用户其他文件。 */
        const val FILE_SHARE_DIR = "AirMirrorShare"

        /** 会话收口时请求对端清空的帧 id；满足 [TextClipboardCodec] 的 8..64 位 [A-Za-z0-9_-] 约束。 */
        const val TEXT_CLEAR_ID = "airmirror-text-clear"

        /** 会话被占用时的统一拒绝文案：拒绝码路径与接管路径共用，避免两处写法漂移。 */
        const val SESSION_BUSY_TEXT = "已有设备在投屏"
        /**
         * 跨网会话的防滥用记账键：不打码、不带地址。
         * 公网映射地址随 NAT 变化，拿它做键既拦不住刷子，也可能把无关用户捆进同一个静默期。
         */
        const val CROSS_NET_PEER = "crossnet"
        const val AUTH_TIMEOUT_MS = 10_000

        /** 握手读超时：连上不发 HELLO 的连接最多占这条线程这么久 */
        const val HANDSHAKE_TIMEOUT_MS = 10_000

        /**
         * 同时在处理的 TCP 连接上限。每个连接一条线程，不设上限的话
         * 「开几千个空连接」就是最省事的拒绝服务手法；正常场景远达不到这个数。
         */
        const val MAX_CLIENTS = 16
        const val PROMPT_MAX_WAIT_MS = 60_000L
        const val TAKEOVER_TIMEOUT_MS = 60_000L
        const val TAKEOVER_STOP_WAIT_MS = 3_000L
        const val TAKEOVER_POLL_MS = 200L
        const val RECOVERY_POLL_MS = 200L

        /** accept 失败后的退避：太短会在坏状态下空转刷日志，太长会让用户重连时多等一拍 */
        const val ACCEPT_RETRY_MS = 200L

        /** 说完 BYE 后等对端先关连接的上限：足够局域网一个来回，又不至于让收尾线程挂太久 */
        const val END_GRACE_MS = 1_000
        /** 带宽判决的最短间隔：判决本身只看两个已关闭窗口，1 秒一轮足够跟上，又不至于每帧算一遍 */
        const val BANDWIDTH_POLL_MS = 1_000L

        /** HUD 算帧率的最短窗口：太短时首帧/单帧抖动会把 fps 放大成噪声，200ms 足够覆盖最低档 */
        const val HUD_FPS_MIN_WINDOW_MS = 200L
        const val PREFERRED_PORT = 41523

        /** 48kHz 下一个 AAC 访问单元约 21ms，5 帧一采约 105ms，与 PRD「每 100ms 采样」同口径 */
        const val AV_SAMPLE_FRAMES = 5L
        const val AV_LOG_INTERVAL_MS = 2_000L

        /** 连着几帧都解不动就重谈编码：一帧就重谈会被瞬时抖动牵着走，几十帧才谈画面回不来得太慢 */
        const val DECODE_FAILURE_LIMIT = 10
    }
}
