package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Rational
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.InputFilter
import android.text.TextUtils
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.SurfaceView
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.ViewCompat
import io.github.wangnan05563.airmirror.protocol.ControlAuditLog
import io.github.wangnan05563.airmirror.protocol.ControlCooldown
import io.github.wangnan05563.airmirror.protocol.ControlErrorCatalog
import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.TextClipboardCodec
import java.io.File
import java.util.UUID
import io.github.wangnan05563.airmirror.R
import io.github.wangnan05563.airmirror.crossnet.SignalingSettings
import io.github.wangnan05563.airmirror.device.DisplayFit
import io.github.wangnan05563.airmirror.device.DisplayMode
import io.github.wangnan05563.airmirror.dlna.localIpv4
import io.github.wangnan05563.airmirror.device.DeviceProbe
import io.github.wangnan05563.airmirror.device.FourGates
import io.github.wangnan05563.airmirror.device.GateReport
import io.github.wangnan05563.airmirror.device.Grade
import io.github.wangnan05563.airmirror.device.QualityTier
import io.github.wangnan05563.airmirror.device.QualityTiers
import io.github.wangnan05563.airmirror.pairing.AccessMode
import io.github.wangnan05563.airmirror.pairing.CastCode
import io.github.wangnan05563.airmirror.pairing.DeviceStore
import io.github.wangnan05563.airmirror.pairing.Pairing
import io.github.wangnan05563.airmirror.pairing.PinCode
import io.github.wangnan05563.airmirror.p2a.P2AControlInbox
import io.github.wangnan05563.airmirror.p2a.P2APermissionMode
import io.github.wangnan05563.airmirror.p2a.P2APermissionWizard
import io.github.wangnan05563.airmirror.p2a.P2ARouteEvent
import io.github.wangnan05563.airmirror.privacy.Diagnostics
import io.github.wangnan05563.airmirror.privacy.Redactor
import io.github.wangnan05563.airmirror.perf.DiagnosticReport
import io.github.wangnan05563.airmirror.perf.PerfHudSnapshot
import io.github.wangnan05563.airmirror.perf.PerfHudText
import io.github.wangnan05563.airmirror.perf.PerfLog
import io.github.wangnan05563.airmirror.perf.PerfSummary
import io.github.wangnan05563.airmirror.perf.PerfSummaryReader
import io.github.wangnan05563.airmirror.perf.PerfTrace
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.FileTransferSession
import io.github.wangnan05563.airmirror.protocol.ProtocolBoundary
import io.github.wangnan05563.airmirror.receiver.ReceiverHost
import io.github.wangnan05563.airmirror.util.Onboarding
import io.github.wangnan05563.airmirror.receiver.ReceiverService
import io.github.wangnan05563.airmirror.receiver.ReceiverSession
import kotlin.concurrent.thread

private const val TAG_HOME_ONLY = "home-only"


/**
 * 接收端待连接页（PRD §11.2）：设备名居中最上方，二维码与 6 位投屏码并列，下方两行引导文案；
 * 投屏中整屏只保留画面，仅在连接成功时叠加 3 秒设备名。
 */
class ReceiverActivity : Activity(), SurfaceHolder.Callback {

    /** TV / 手机共用同一页面：字号按端取角色值，避免手机端沿用 40sp/24sp 的电视口径。 */
    private val isTv: Boolean by lazy { TvFocus.isTvMode(this) }

    /** T06100：TV 四周 5% 安全区按实际像素算，720p/1080p/4:3 不靠固定 dp 猜。 */
    private val safeInsets: TvLayoutSpec.SafeInsets by lazy {
        TvLayoutSpec.safeInsets(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
    }

    private fun pagePadH(baseDp: Int): Int =
        if (isTv) maxOf(Theme.dp(this, baseDp), safeInsets.horizontal) else Theme.dp(this, baseDp)

    private fun pagePadV(baseDp: Int): Int =
        if (isTv) maxOf(Theme.dp(this, baseDp), safeInsets.vertical) else Theme.dp(this, baseDp)

    /**
     * T06839：让位系统栏之后的可用内容区。
     * 画面取景与「比例与屏幕不同」判断都以它为准——用 root 全宽高会把状态栏/手势条那一圈也算进画面。
     */
    private val contentWidth: Int get() = root.width - root.paddingLeft - root.paddingRight
    private val contentHeight: Int get() = root.height - root.paddingTop - root.paddingBottom

    private lateinit var store: DeviceStore
    private lateinit var pairing: Pairing
    private lateinit var host: ReceiverHost

    private lateinit var root: FrameLayout
    private lateinit var surfaceView: SurfaceView
    /** PRD FS-02 图片推送的画面：图片不走 Surface，单独一层盖在视频面上。 */
    private lateinit var dlnaImageView: ImageView
    private lateinit var waiting: LinearLayout
    /** 远程控制浮层：默认 GONE，收到控制状态后由 [renderControlState] 驱动。 */
    private lateinit var controlOverlay: ControlOverlayView
    /** T08614：半透明虚拟鼠标指针；只画不拦截触摸，实际输入仍由 longPressCatcher 接管。 */
    private lateinit var virtualMouseCursor: VirtualMouseCursorView
    /** 当前 P2A 控制请求 id；停止按钮回 control_stop 时必须带同一个 id。 */
    @Volatile
    private var controlRequestId = ""
    /** 控制端展示名：结果回包不带 from，后续状态沿用请求里的名字。 */
    @Volatile
    private var controlDeviceName = "电脑"
    /** 注册到 P2AControlInbox 的监听器；退出页面时只摘掉自己这一份。 */
    private var controlListener: P2AControlInbox.Listener? = null

    /** 控制器点「停止/取消请求」或「退出控制」时回调；输入会话接线前先由页面托管。 */
    var onControlStop: (() -> Unit)? = null
    var onControlExit: (() -> Unit)? = null
    /** PRD UI-02 主视觉区：只含设备名 + 投屏码（环形倒计时）+ 二维码三件。 */
    private lateinit var mainArea: LinearLayout
    /** 次要入口收进「更多信息」，与主区间距 ≥24dp；浏览器入口在其内（§7.3 裁定）。 */
    private lateinit var moreInfoToggle: TextView
    private lateinit var moreInfoBody: LinearLayout
    private lateinit var deviceNameText: TextView
    private lateinit var codeSlot: FrameLayout
    private lateinit var codeA: TextView
    private lateinit var codeB: TextView
    private lateinit var browserText: TextView
    private lateinit var browserNotice: TextView
    private lateinit var browserQr: ImageView
    private var lastBrowserUrl = ""
    private lateinit var countdownText: TextView
    /** PRD UI-04：C 级设备用静态高对比态（不依赖半透明字与底色的合成值）。 */
    private val highContrastUi: Boolean by lazy { DeviceProbe.policy(this).grade == Grade.C }
    private lateinit var ring: CountdownRingView
    private lateinit var qrView: ImageView
    private lateinit var statusText: TextView
    /** 设备分级与诊断摘要收进设置页（UI-02 / §7.3），不再占主视觉区。 */
    private var probeSummary = ""
    private lateinit var overlayName: TextView
    private lateinit var noticeOverlay: TextView
    /** 断线保留窗口内的常驻提示：与 3 秒浮层不同，要一直显示到恢复或 30 秒收口（PRD FS-10）。 */
    private lateinit var recoveryBar: TextView
    private lateinit var cornerHint: TextView
    private lateinit var settingsPanel: LinearLayout
    private lateinit var settingsScroller: ScrollView
    /** 全屏设置遮罩：盖住底层设备名与状态栏内容，320dpi 不再从顶部穿透。 */
    private lateinit var settingsOverlay: FrameLayout
    private lateinit var settingsSheet: BottomSheetPanel
    /** T08597：主页面 4 张分组入口卡；key 与 sheetContents 对齐。 */
    private val settingsCards = LinkedHashMap<String, TextView>()
    private val sheetContents = LinkedHashMap<String, LinearLayout>()
    private var openSheetId: String? = null
    private lateinit var settingsEntry: ImageButton
    /** T09204：投屏右下角无文字横竖切换图标，与设置入口同显隐、同控制层级。 */
    private lateinit var orientationToggle: ImageButton
    /** 投屏中盖在画面上接长按：ScrollView 会吃掉落在画面上的触摸，根布局收不到长按。 */
    private lateinit var longPressCatcher: View
    private lateinit var promptBar: LinearLayout
    private lateinit var promptText: TextView
    private lateinit var promptDeny: Button
    private lateinit var promptAllow: Button
    private lateinit var endBar: LinearLayout
    private lateinit var endText: TextView
    private lateinit var endCancelButton: Button
    private lateinit var endConfirmButton: Button
    private val modeRows = LinkedHashMap<DisplayMode, TextView>()
    private lateinit var rotationRow: TextView
    private lateinit var labelRow: TextView
    private lateinit var autoStartRow: TextView
    private lateinit var crossNetRow: TextView
    /** 画质角标：默认不显示，用户在设置页打开后常驻右下角（PRD FS-05「画面标识」） */
    private lateinit var qualityBadge: TextView
    /** TV 只读画质/延迟 HUD（REQ-018）：默认关闭，设置页打开后叠在画面左上角。 */
    private lateinit var perfHud: TextView
    private var perfHudSnapshot: PerfHudSnapshot? = null
    private lateinit var hudRow: TextView
    /** 设置页里「自动 + 各可达档位」的行；null 键 = 自动。不可达的档位连行都不生成。 */
    private val qualityRows = LinkedHashMap<QualityTier?, TextView>()
    private lateinit var qualityContainer: LinearLayout
    private lateinit var gateLine: TextView
    private lateinit var badgeRow: TextView
    /** 隐私分组（PRD FS-11）：诊断默认关、可清除，说明与清理入口都在设置页里。 */
    private lateinit var diagnostics: Diagnostics
    private lateinit var diagnosticsRow: TextView
    /** T06120：诊断指标看板入口；设置页只是一行入口，指标本身默认不显示。 */
    private lateinit var metricsRow: TextView
    private lateinit var clearDataRow: TextView
    /** T06113 访问控制：三档模式与信任设备列表；列表内容随关闭/改名/撤销动态重建。 */
    private val accessModeRows = LinkedHashMap<AccessMode, TextView>()
    private lateinit var trustSummary: TextView
    private lateinit var trustContainer: LinearLayout
    private lateinit var clearTrustRow: TextView
    /** T06620 P2A 权限向导：总开关、无障碍状态与每次会话授权说明。 */
    private lateinit var p2aStatusLine: TextView
    private lateinit var p2aControlRow: TextView
    private lateinit var plainLegacyRow: TextView
    private lateinit var p2aAccessibilityRow: TextView
    private lateinit var p2aCaptureRow: TextView
    /** T06114 PIN 模式：主等待页显示 4 位 PIN 与锁定倒计时；仅信任模式复用同一块给出说明。 */
    private lateinit var pinArea: LinearLayout
    private lateinit var pinDisplay: PinDigitsView
    private lateinit var pinLockText: TextView
    private lateinit var pinSpeak: TextView
    private lateinit var pinSettingsRow: TextView
    /** PIN 展示/锁定翻转才更新读屏描述，每秒倒计时不触发播报。 */
    private var lastPinA11yKey: String? = null
    /** 首启三步引导（PRD §1.2）：覆盖在待连接页之上的全屏卡片；非首启时整块 GONE。 */
    private lateinit var onboarding: FrameLayout
    /** T08593：横屏下卡片高于视口，必须靠滚动才能看到底部按钮。 */
    private lateinit var onboardScroll: ScrollView
    private lateinit var onboardStepHint: TextView
    private lateinit var onboardTitle: TextView
    private lateinit var onboardBody: TextView
    private lateinit var onboardInput: EditText
    private lateinit var onboardAutoToggle: TextView
    private lateinit var onboardSkipAll: TextView
    private lateinit var onboardBack: Button
    private lateinit var onboardSkip: Button
    private lateinit var onboardNext: Button
    private var onboardStep = 1
    /** 本机上限（分级 ∩ 硬解 ∩ 四道门）与门判定结果，后台探测完回填；未探到为 null */
    private var localCeiling: QualityTier? = null
    private var gateReport: GateReport? = null
    private var qualityLock: QualityTier? = null

    private var displayMode = DisplayMode.FIT
    private var followRotation = true
    /** 原「竖屏标签」开关，T09204 起控制右下角横竖切换按钮是否可用。 */
    private var orientationSwitchEnabled = true
    /** 手动横竖切换的本次会话覆盖；null 表示按旋转跟随/系统方向走。 */
    private var orientationOverride: Int? = null
    /** TV 屏幕固定横屏，无法靠系统窗口旋转；用画面自身旋转 90° 实现真实横竖翻转。 */
    private var tvQuarterTurns = 0
    /** 陀螺仪自动横竖：Z 轴角速度积分越过阈值才翻转，避免桌面轻微晃动误触发。 */
    private val gyroTracker = GyroScreenRotationTracker()
    private val sensorManager by lazy { getSystemService(Context.SENSOR_SERVICE) as? SensorManager }
    private var gyroListenerRegistered = false
    private var lastGyroTimestampNs = 0L
    /** 画中画小窗置顶：切到其他应用时继续显示被控画面，退出小窗恢复控制浮层。 */
    private var inPipMode = false
    /** 画中画期间被压成 GONE 的临时提示状态：退出小窗时按状态回放，不能单纯藏了就不管。 */
    private var recoveryActive = false
    private var promptVisible = false
    private val gyroListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            if (event.sensor.type != Sensor.TYPE_GYROSCOPE || !shouldUseGyro()) return
            val now = event.timestamp
            if (lastGyroTimestampNs == 0L) {
                lastGyroTimestampNs = now
                return
            }
            val dtMs = (now - lastGyroTimestampNs) / 1_000_000L
            lastGyroTimestampNs = now
            if (gyroTracker.onGyro(event.values[2], dtMs)) applyGyroOrientation()
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
    }
    /** 实际送入画面的方向：关闭旋转跟随后冻结在最后一次跟随到的方向 */
    private var shownWidth = 0
    private var shownHeight = 0
    /**
     * 本地媒体（DLNA / 浏览器推送）的原始画幅。与镜像的 shown* 分开存：
     * 镜像那套带旋转跟随语义，两路混用会把「竖屏」提示与前一次的方向带到下一次播放上。
     */
    private var dlnaWidth = 0
    private var dlnaHeight = 0
    /** 最近一帧的真实方向，重新打开旋转跟随时立即采纳 */
    private var latestWidth = 0
    private var latestHeight = 0
    private var lastPortrait = false
    private var modeHintShown = false

    private var lastPayload = ""
    private var isCasting = false
    /** T08620：投屏中默认隐藏系统栏，点击画面临时唤出，3 秒无操作再收起。 */
    private var systemBarsHidden = false
    private val autoHideSystemBars = Runnable { setSystemBarsHidden(true) }
    /** 码槽里当前可读的一层；另一层专门用来承接下一码，角色交换不新建 View。 */
    private lateinit var activeCode: TextView
    private lateinit var inactiveCode: TextView
    /** 上一次真正显示的值（含锁定占位符）；null 表示首帧还没画，不能等动画。 */
    private var shownCode: String? = null
    /** 无障碍码描述的变更键（锁定态:码值）：只在换码/锁定翻转时更新描述并播报，每秒倒计时不触发（R8）。 */
    private var lastCodeA11yKey: String? = null
    private var resumed = true
    /** 最近一次投屏的发送端名：首帧读数晚于浮层弹出时，要用它把整行重拼一次。 */
    private var lastSenderName = ""
    private var endConfirmUntil = 0L
    /** A2P 控制态：requestId/active/seq 由它统一持有，断线 reset 后旧请求不可复用。 */
    private val a2p = A2PControlSession()
    /** T08769：拒绝后冷却；与 PC 同口径，本地先禁用入口并显示剩余秒数。 */
    private val a2pCooldown = ControlCooldown()
    private val a2pCooldownTicker = Runnable { refreshA2pRows() }
    private lateinit var a2pStatusRow: TextView
    private lateinit var a2pRequestRow: TextView
    private lateinit var a2pDisplayRow: TextView
    /** T08745：X 现在只隐藏工具栏，设置页保留重新显示入口，避免隐藏后无从恢复。 */
    private lateinit var a2pShowRow: TextView
    /** T08614：虚拟鼠标只在本次控制会话内启用，默认关闭；关闭后立即回到原触摸手势。 */
    private val virtualMouse = VirtualMouseController()
    /** FR-16：文件访问独立开关与任务入口；与控制授权互不影响。 */
    private lateinit var fileAccessRow: TextView
    private lateinit var fileTaskRow: TextView
    /** FR-17：文本输入与剪贴板同步各自独立授权，默认关闭，与控制授权完全解耦。 */
    private lateinit var textInputRow: TextView
    private lateinit var clipboardSyncRow: TextView
    private lateinit var hapticFeedbackRow: TextView
    private lateinit var soundFeedbackRow: TextView
    /** 文本/剪贴板会话的审计会话标识；只进审计元数据，不带任何正文。 */
    // 这个字段在 reader 线程（审计回调）与主线程之间读写，Kotlin 的普通字段不保证跨线程可见性；
    // 判空/复用一旦读到旧值，会把同一次控制拆成两段会话 id，故显式 @Volatile。
    @Volatile
    private var textSessionId = ""
    /**
     * 已发出、还没收到结果帧的请求：id -> 本地登记的发送类型（TEXT_SENT / CLIPBOARD_SENT）。
     * 只用来区分审计事件类型，不保存任何内容；两套内容共用一个 map，
     * 避免 id 在两套集合间串号（过去先查 clipboard，撞号时 text 那条永远对不上）。
     */
    private val pendingTextResults: MutableMap<String, ControlAuditLog.Kind> =
        java.util.Collections.synchronizedMap(HashMap())
    private var a2pDisplayCount = 1
    private var a2pDisplayCurrent = 0
    private lateinit var controlAuditRow: TextView
    /** 控制审计落私有目录；懒加载避免主线程在首帧前做文件清理。 */
    private val controlAudit by lazy {
        ControlAuditLog(File(filesDir, "control-audit")) { stage, error ->
            // 审计写盘/压缩失败过去完全静默：磁盘满时只会表现为“审计不再增长”。限流后仍留一条现场。
            Log.w(TAG, "control audit $stage failed: ${Redactor.throwable(error)}")
        }
    }
    private val a2pRecognizer = ControlGestureRecognizer()
    private val a2pHandler = Handler(Looper.getMainLooper())
    private val a2pLongPress = Runnable {
        val events = if (virtualMouse.enabled) {
            virtualMouse.onLongPress(SystemClock.uptimeMillis())
        } else {
            a2pRecognizer.onTick(SystemClock.uptimeMillis()).events
        }
        sendA2PEvents(events)
        if (virtualMouse.enabled) syncVirtualMouseCursor()
    }
    /** 结果与远端停止都来自网络线程，统一切回 UI 线程再改控件。 */
    private val a2pListener = object : ReceiverSession.A2PListener {
        override fun onResult(packet: ControlPacketCodec.Packet) = runOnUiThread { onA2PResult(packet) }
        override fun onStop(packet: ControlPacketCodec.Packet) = runOnUiThread { endA2PLocal(packet.reason) }
        override fun onDisplayList(packet: ControlPacketCodec.Packet) = runOnUiThread {
            a2pDisplayCount = packet.count ?: 1
            a2pDisplayCurrent = packet.current ?: 0
            refreshA2pDisplayRow()
        }
    }
    private val main = Handler(Looper.getMainLooper())
    private val ticker = Runnable { tickWaitingPage() }

    private fun tickWaitingPage() {
        refreshWaitingPage()
        tickEndConfirm()
        main.postDelayed(ticker, TICK_MS)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeRuntime.applySystem(this)
        SecureWindow.protect(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        host = ReceiverHost.get(this)
        store = host.store
        pairing = host.pairing
        displayMode = store.displayMode()
        followRotation = store.followRotation()
        applyFollowRotation()
        orientationSwitchEnabled = store.orientationSwitchEnabled()
        qualityLock = store.qualityLock()
        diagnostics = Diagnostics(this)
        // T05669：诊断接管已由 ReceiverHost.init（开机自启路径）与 MainActivity 单点安装，
        // install 幂等但没必要在每次 Receiver 冷启再走一遍同步块。
        // 7 天过期清理是磁盘遍历 + 删除，首屏并不等它的返回值——移出 onCreate 主线程，
        // 避免慢速软件渲染设备叠加文件 I/O 后越过 ANR 阈值（PRD §13.2 老设备基线）。
        thread(name = "airmirror-diag-purge", isDaemon = true) { diagnostics.purge() }
        root = FrameLayout(this).apply { setBackgroundColor(Theme.BACKGROUND) }

        surfaceView = SurfaceView(this)
        surfaceView.holder.addCallback(this)
        A11y.decorative(surfaceView)
        root.addView(
            surfaceView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        dlnaImageView = ImageView(this).apply {
            visibility = View.GONE
            scaleType = scaleTypeFor(displayMode)
            setBackgroundColor(Theme.BACKGROUND)
            A11y.decorative(this)
        }
        // 加在 SurfaceView 之后、待连接页之前：图片显示时待连接页已让位，图片被它盖住正好
        root.addView(
            dlnaImageView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )
        // 待连接页可滚动：小屏上正文超出屏幕时不该把底部文案裁掉
        root.addView(
            ScrollView(this).apply {
                isFillViewport = true
                // 方向键（电视遥控器）要能落到右上角「显示设置」。滚动容器默认可聚焦，
                // 焦点进了 ScrollView 就只在它内部找下一个目标；内层全是纯文本，
                // 于是方向键与确认键都被容器吃掉，用户永远打不开设置。
                // 触摸滚动不依赖焦点，关掉不影响手机上的手势。
                isFocusable = false
                addView(buildWaitingPage(), FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            },
            fullScreen(),
        )
        longPressCatcher = View(this).apply {
            visibility = View.GONE
            A11y.decorative(this)
            setOnLongClickListener {
                showSettings()
                true
            }
            // T08620：轻触切换系统栏显隐；长按仍归设置入口，拖拽由控制层决定（非点击不触发）。
            setOnClickListener { toggleSystemBars() }
        }
        root.addView(longPressCatcher, fullScreen())
        virtualMouseCursor = VirtualMouseCursorView(this)
        root.addView(virtualMouseCursor, fullScreen())
        root.addView(buildNameOverlay(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply { topMargin = pagePadV(Theme.SPACE_XL_DP) })
        root.addView(buildNoticeOverlay(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ).apply { topMargin = Theme.dp(this@ReceiverActivity, 72) })
        // 断线恢复提示放屏幕正中：最后一帧仍在，用户要一眼看出是网络在恢复而不是卡死
        root.addView(buildRecoveryBar(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.CENTER,
        ))
        root.addView(buildCornerHint(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END,
        ).apply {
            rightMargin = pagePadH(20)
            // 角落提示让出右下角的横竖切换按钮，避免 3 秒提示与常驻控制图标叠在一起。
            bottomMargin = pagePadV(Theme.SPACE_XXL_DP) +
                Theme.dp(this@ReceiverActivity, if (isTv) 52 else 44) +
                Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP)
        })
        // 画质角标固定左下角：右下角留给横竖切换按钮，两处同时出现会互相盖住
        root.addView(buildQualityBadge(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.START,
        ).apply {
            leftMargin = pagePadH(Theme.SPACE_XL_DP)
            bottomMargin = pagePadV(Theme.SPACE_XXL_DP)
        })
        // HUD 固定左上角：右上角是显示设置入口，顶部中间是设备名，四块各占一角不打架。
        root.addView(buildPerfHud(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START,
        ).apply {
            leftMargin = pagePadH(20)
            topMargin = pagePadV(20)
        })
        root.addView(buildSettingsEntry(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END,
        ).apply {
            rightMargin = pagePadH(20)
            topMargin = pagePadV(20)
        })
        // T09204：横竖切换图标固定在右下角，与设置入口共用投屏控制层的显隐状态。
        root.addView(buildOrientationToggle(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM or Gravity.END,
        ).apply {
            rightMargin = pagePadH(20)
            bottomMargin = pagePadV(Theme.SPACE_XXL_DP)
        })
        root.addView(buildPromptBar(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ))
        root.addView(buildEndBar(), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM,
        ))
        // 画质档位行加上来后面板比屏幕高，套一层滚动容器：角标开关和「完成」不能永远够不着
        // T05759 P0：整块设置做成全屏 overlay，顶部不再露出底层设备名。
        root.addView(buildSettingsOverlay(), fullScreen())
        controlOverlay = ControlOverlayView(this).apply {
            onStop = {
                // 同一浮层承载两个方向：A2P 走本机发起的停止，P2A 仍交回无障碍服务收口。
                if (a2p.active || a2p.requestId.isNotEmpty()) stopA2P("user") else stopControlFromOverlay()
            }
            onExit = {
                // T08745 裁决：X 只隐藏工具栏，不结束控制；鼠标指针一并收起，避免无入口可关。
                setVirtualMouse(false, announce = false)
                showCornerHint(ControlUiCopy.hideToolbarAnnouncement())
                A11y.announce(root, ControlUiCopy.hideToolbarAnnouncement(), "toolbar-hidden")
            }
            onRestore = {
                showCornerHint(ControlUiCopy.toolbarShownAnnouncement())
                A11y.announce(controlOverlay, ControlUiCopy.toolbarShownAnnouncement(), "toolbar-shown")
            }
            onVirtualMouseToggle = { enabled -> setVirtualMouse(enabled) }
            onFineToggle = { fine -> setVirtualMouseFine(fine) }
            onTextInput = { openTextInputDialog() }
            onSendClipboard = { sendClipboardToPeer() }
            onShortcut = { combo -> sendA2PShortcut(combo) }
            onMouseButtonDown = { button -> sendMouseBarDown(button) }
            onMouseButtonMove = { button, dx, dy -> sendMouseBarMove(button, dx, dy) }
            onMouseButtonUp = { button, cancelled -> sendMouseBarUp(button, cancelled) }
            onMouseWheel = { notches -> sendMouseBarWheel(notches) }
        }
        root.addView(controlOverlay, fullScreen())
        syncButtonFeedback()
        registerControlListener()
        // 首启三步引导覆盖在最上层（FrameLayout 后 add 的盖在先 add 的之上）
        root.addView(buildOnboarding(), fullScreen())
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            refitVideo()
            syncVirtualMouseCursor()
        }
        // T06839：设备名/设置入口（上）与结束/提示条（下）让位系统栏；
        // 画面本身仍按「内容区」取景，refitVideo 用减去内边距后的盒子算，不会被状态栏压住。
        // T09202：投屏中轻触唤出系统栏时，root 不能再随 bars 改内边距——SurfaceView 一改大小
        // 就会被重建，旧帧被清空，静态画面会一直停在底色灰屏；投屏期间把画面区钉死在基准内边距。
        SystemBars.inset(root) { !isCasting }
        setContentView(root)
        // 待连接页 / 设置面板 / 授权与结束按钮统一接遥控器焦点
        TvFocus.applyTree(root, requestInitialFocus = false)
        // T04908 裁决 1（2026-11-12）：视觉「显示设置」(右上) 先于「更多信息」(待连接页内)，
        // 但视图层级里待连接页子树在前，几何焦点搜索与深度优先遍历都先落到更多信息。
        // D-pad 输入焦点用 nextFocusId 串链（API 11+），TalkBack 线性朗读用 API 22 的
        // setAccessibilityTraversalBefore/After 显式指定；两者互补，开局焦点定位到显示设置。
        TvFocus.chain(settingsEntry, moreInfoToggle)
        A11y.traversalOrder(settingsEntry, moreInfoToggle)

        deviceNameText.text = receiverName()
        if (store.firstLaunch()) {
            // 引导结束（或跳过）后才真正起会话，保证用户最后设的设备名生效（PRD §1.2 首启零阻塞）
            showOnboarding()
        } else {
            startSessions(receiverName())
            main.post(ticker)
            root.post { settingsEntry.requestFocus() }
        }
        Log.i(TAG, "activity attached to host casting=${host.casting} recovering=${host.recovering}")
    }

    private fun fullScreen() = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
    )

    private fun buildWaitingPage(): LinearLayout {
        waiting = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 待连接页内容短于屏幕时整体居中，避免二维码/投屏码全挤在上半屏、下半屏大片留白
            gravity = Gravity.CENTER
            setBackgroundColor(Theme.BACKGROUND)
            setPadding(pagePadH(Theme.SPACE_XXL_DP), pagePadV(28), pagePadH(Theme.SPACE_XXL_DP), pagePadV(Theme.SPACE_XL_DP))
        }
        // PRD UI-02：主视觉区只保留设备名 + 投屏码（含环形倒计时）+ 二维码三件，降低 P-06 密度。
        mainArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        deviceNameText = TextView(this).apply {
            textSize = FocusPolicy.titleSp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            // 右上角「显示设置」是浮层按钮（顶部 20dp、高约 44dp）。设备名下移 44dp 让到按钮
            // 下方，整行保持居中；长设备名最多两行，不会被按钮盖住，也不会把二维码挤歪。
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            // 品牌标记占掉左侧固定宽度，文字最大宽度要扣掉它，否则长名字会顶出屏幕
            maxWidth = resources.displayMetrics.widthPixels - Theme.dp(this@ReceiverActivity, 88)
            // setLetterSpacing 是 API 21：接收端硬下限 19，4.4 上不能在这里崩
            if (Build.VERSION.SDK_INT >= 21) letterSpacing = 0.02f
        }
        val nameRow = buildNameRow()
        mainArea.addView(nameRow, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply {
            topMargin = Theme.dp(this@ReceiverActivity, 44)
        })

        // T06103：TV 先按屏宽取 PRD 的 160/200/240dp 基准，再受屏高 34% 约束；
        // 手机仍用原 156/190dp 基准，避免把手机二维码放大到 TV 尺寸。
        val sideBaseDp = if (resources.configuration.screenWidthDp < 380) 156 else 190
        val metrics = resources.displayMetrics
        val side = if (isTv) {
            TvLayoutSpec.tvQrSidePx(metrics.widthPixels, metrics.heightPixels, metrics.density)
        } else {
            TvLayoutSpec.qrSidePx(metrics.widthPixels, metrics.heightPixels, Theme.dp(this, sideBaseDp))
        }
        val codeFontSp = TvLayoutSpec.codeSp(
            side,
            metrics.density,
            sideBaseDp.toFloat(),
            Theme.CODE_SP,
        )
        qrView = ImageView(this).apply {
            setBackgroundColor(Theme.QR_BACKGROUND)
            A11y.describe(this, A11yCopy.mirrorQr())
        }

        // 两层同规格 TextView 叠在固定尺寸码槽里：换码时旧码淡出、新码淡入同时进行，中间不出现空白帧
        codeSlot = FrameLayout(this)
        ring = CountdownRingView(this).apply { A11y.decorative(this) }
        codeSlot.addView(ring, FrameLayout.LayoutParams(side, side))
        codeA = TextView(this).apply { codeStyle(this, codeFontSp) }
        codeB = TextView(this).apply {
            codeStyle(this, codeFontSp)
            alpha = 0f
            visibility = View.INVISIBLE
        }
        val codeLayerParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        )
        codeSlot.addView(codeA, codeLayerParams)
        codeSlot.addView(codeB, FrameLayout.LayoutParams(codeLayerParams))
        activeCode = codeA
        inactiveCode = codeB

        val visualRow = buildVisualRow(side)
        mainArea.addView(visualRow, matchWidth().apply {
            if (TvLayoutSpec.usePairRow(isTv, resources.configuration.screenWidthDp)) {
                topMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP)
            }
        })
        buildPinArea()
        mainArea.addView(pinArea, matchWidth().apply { topMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP) })
        waiting.addView(mainArea, matchWidth())

        // PRD UI-02 / §7.3：次要入口收进「更多信息」，与主区间距 ≥24dp，不与二维码争夺视觉中心。
        moreInfoToggle = TextView(this).apply {
            text = MORE_INFO_LABEL
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            A11y.describe(this, A11yCopy.moreInfo(false))
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
            setOnClickListener { toggleMoreInfo() }
            UiKit.touchTarget(this)
        }
        waiting.addView(moreInfoToggle, matchWidth().apply { topMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP) })
        waiting.addView(buildMoreInfoBody(), matchWidth())

        // FS-12 本机等级 + FS-05 四道门结论：探测要遍历解码器和显示模式表，放后台算完再回填到设置页
        Thread { probeLocalQuality() }.start()
        return waiting
    }

    /** 设备名行：品牌标记 + 设备名文本。 */
    private fun buildNameRow(): LinearLayout {
        // UI-07：设备名旁加 24dp 单色青绿线性标记；平台 Canvas 绘制，不新增位图。
        val nameRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }
        nameRow.addView(
            BrandMarkView(this).apply { A11y.decorative(this) },
            LinearLayout.LayoutParams(
                Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP),
                Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP),
            ).apply { marginEnd = Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP) },
        )
        nameRow.addView(deviceNameText, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ))
        return nameRow
    }

    private fun buildVisualRow(side: Int): LinearLayout {
        val pairRow = TvLayoutSpec.usePairRow(isTv, resources.configuration.screenWidthDp)
        val visualRow = LinearLayout(this).apply {
            orientation = if (pairRow) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = if (pairRow) Gravity.CENTER else Gravity.CENTER_HORIZONTAL
        }
        if (pairRow) {
            visualRow.addView(
                qrView,
                LinearLayout.LayoutParams(side, side).apply {
                    marginEnd = Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP)
                },
            )
            visualRow.addView(codeSlot, LinearLayout.LayoutParams(side, side))
        } else {
            visualRow.addView(qrView, centeredBlock(side).apply {
                topMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP)
            })
            visualRow.addView(codeSlot, centeredBlock(side).apply {
                topMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP)
            })
        }
        return visualRow
    }

    private fun buildPinArea() {
        // T06114：PIN 模式不展示 6 位码/二维码，避免双通道绕过；仅信任模式只给一句白名单说明。
        pinArea = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        pinDisplay = PinDigitsView(this)
        pinArea.addView(pinDisplay, matchWidth())
        pinLockText = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.secondaryText(highContrastUi))
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), 0, 0)
        }
        pinArea.addView(pinLockText, matchWidth())
        // T06922：PIN 本体不进入无障碍树；读屏用户主动按这一行才播报四位数字。
        pinSpeak = TextView(this).apply {
            text = "朗读 PIN"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), 0, 0)
            A11y.describe(this, A11yCopy.pinRead())
            UiKit.touchTarget(this)
            setOnClickListener {
                if (pairing.pin.state() == PinCode.State.LOCKED) {
                    A11y.announce(this, A11yCopy.pinLocked(pairing.pin.secondsLeft(), pairing.pin.peerMask()), "pin-read-locked")
                } else {
                    A11y.announce(this, A11yCopy.pinSpoken(pairing.pin.pin()), "pin-read")
                }
            }
        }
        pinArea.addView(pinSpeak, matchWidth())
        A11y.decorative(pinDisplay)
    }

    private fun buildMoreInfoBody(): LinearLayout {
        moreInfoBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        // PRD §04 / §13.1：只写本机真能做到的入口，AirPlay 与 Miracast 在补齐前明确说不支持
        moreInfoBody.addView(TextView(this).apply {
            text = ProtocolBoundary.receiverMirrorLine()
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), 0, 0)
        }, matchWidth())
        moreInfoBody.addView(TextView(this).apply {
            text = ProtocolBoundary.receiverPushLine()
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
        }, matchWidth())
        moreInfoBody.addView(TextView(this).apply {
            text = ProtocolBoundary.receiverUnsupportedLine()
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.offlineText())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
        }, matchWidth())

        countdownText = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.secondaryText(highContrastUi))
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), 0, 0)
        }
        moreInfoBody.addView(countdownText, matchWidth())

        // PRD §5.9：访客免装入口。地址带一次性 token，只有看得到大屏的人才能上传；
        // 服务未起来时整行隐藏，不给一个打不开的地址。UI-02 把该入口收进「更多信息」。
        browserText = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, 0)
            visibility = View.GONE
            A11y.describe(this, A11yCopy.browserUrl(""))
        }
        moreInfoBody.addView(browserText, matchWidth())
        // T06918：明文 HTTP 没有证书通道，必须在入口旁给出可见告警，不能只藏在 URL 里。
        browserNotice = TextView(this).apply {
            text = getString(R.string.browser_cast_notice)
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.secondaryText(highContrastUi))
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP), 0, 0)
            visibility = View.GONE
        }
        moreInfoBody.addView(browserNotice, matchWidth())
        // PRD §5.9：地址之外再给一张二维码，访客扫一下就能打开，不用手抄 30 多个字符
        browserQr = ImageView(this).apply {
            setBackgroundColor(Theme.QR_BACKGROUND)
            visibility = View.GONE
            A11y.describe(this, A11yCopy.browserQr())
        }
        moreInfoBody.addView(
            browserQr,
            centeredBlock(Theme.dp(this@ReceiverActivity, 120)).apply {
                topMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP)
            },
        )

        statusText = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, 20), 0, 0)
            A11y.liveStatus(this)
        }
        moreInfoBody.addView(statusText, matchWidth())
        moreInfoBody.addView(TextView(this).apply {
            text = "局域网直连 · 无广告 · 不保存画面"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.offlineText())
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), 0, 0)
        }, matchWidth())
        // FS-13 降级提示：系统禁止自启时，用户至少知道从应用列表手动打开
        moreInfoBody.addView(TextView(this).apply {
            text = "电视重启后若未自动打开，请从应用列表打开"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.offlineText())
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, 6), 0, 0)
        }, matchWidth())
        return moreInfoBody
    }

    /** 「更多信息」展开/收起：浏览器入口与次要文案都在其内，主视觉区始终只有三件（PRD UI-02）。 */
    private fun toggleMoreInfo() {
        val show = moreInfoBody.visibility != View.VISIBLE
        moreInfoBody.visibility = if (show) View.VISIBLE else View.GONE
        moreInfoToggle.text = if (show) MORE_INFO_COLLAPSE_LABEL else MORE_INFO_LABEL
        A11y.describe(moreInfoToggle, A11yCopy.moreInfo(show))
    }

    /**
     * 本机画质上限（分级 ∩ 硬解 ∩ 四道门）。设置页与接收端上报必须用同一个数，
     * 所以两边都从 [DeviceProbe.localCeiling] 取；不可达的档位在这里之后就再也拿不到。
     */
    private fun probeLocalQuality() {
        val report = FourGates.evaluate(DeviceProbe.gates(this))
        val ceiling = DeviceProbe.localCeiling(this)
        val summary = DeviceProbe.summary(DeviceProbe.policy(this))
        // 探测结果要能在日志里对上：设置页画质行缺失时，先分清是「没探完」还是「探完没画」
        Log.i(TAG, "quality probe: ceiling=${ceiling.label} report=${report.maxTier.label} summary=${summary.replace('\n', ' ')}")
        runOnUiThread {
            gateReport = report
            localCeiling = ceiling
            probeSummary = summary
            populateQualityRows()
        }
    }

    private fun buildNameOverlay(): TextView {
        overlayName = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.overlayText())
            setBackgroundColor(StatusColors.BAR_LAYER)
            setPadding(Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
            visibility = View.GONE
        }
        return overlayName
    }

    /** 投屏中状态栏和待连接页都不可见：暂停、接管请求、接管超时等状态在这里短暂提示。 */
    private fun buildNoticeOverlay(): TextView {
        noticeOverlay = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.overlayText())
            setBackgroundColor(StatusColors.OVERLAY_LAYER)
            setPadding(Theme.dp(this@ReceiverActivity, 20), Theme.dp(this@ReceiverActivity, 10), Theme.dp(this@ReceiverActivity, 20), Theme.dp(this@ReceiverActivity, 10))
            visibility = View.GONE
        }
        return noticeOverlay
    }

    private fun showNotice(text: String) {
        // DLNA 播放不置 casting，但同样整屏是画面，浮层是唯一看得见的通道
        if (text.isEmpty() || (!isCasting && !host.dlnaPlaying)) return
        Log.i(TAG, "notice overlay: $text")
        noticeOverlay.text = text
        noticeOverlay.visibility = View.VISIBLE
        main.removeCallbacks(hideNotice)
        main.postDelayed(hideNotice, NOTICE_MS)
    }

    private val hideNotice = Runnable { noticeOverlay.visibility = View.GONE }

    private fun buildRecoveryBar(): TextView {
        recoveryBar = TextView(this).apply {
            text = CastStatus.line(CastStatus.State.RECOVERING)
            textSize = FocusPolicy.bodySp(isTv)
            maxLines = 1
            setTextColor(StatusColors.overlayText())
            setBackgroundColor(StatusColors.BAR_LAYER)
            setPadding(
                Theme.dp(this@ReceiverActivity, 20), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP),
                Theme.dp(this@ReceiverActivity, 20), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP),
            )
            visibility = View.GONE
        }
        return recoveryBar
    }

    private fun showRecovery(active: Boolean) {
        Log.i(TAG, "recovery banner=$active")
        recoveryActive = active
        recoveryBar.visibility = if (active && !inPipMode) View.VISIBLE else View.GONE
    }

    /** 角落提示：比例不同可切换模式等临时文案只出现 3 秒，位置让出右下角横竖切换图标。 */
    private fun buildCornerHint(): TextView {
        cornerHint = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(StatusColors.overlayText())
            setBackgroundColor(StatusColors.BAR_LAYER)
            setPadding(Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
            visibility = View.GONE
        }
        return cornerHint
    }

    /** 控制器状态入口：授权等待/控制中/拒绝/停止都由这一处刷新，避免页面各处拼文案。 */
    fun renderControlState(state: ControlUiState) {
        runOnUiThread { controlOverlay.render(state) }
    }

    fun hideControlOverlay() {
        runOnUiThread {
            setVirtualMouse(false, announce = false)
            controlOverlay.hide()
        }
    }

    /**
     * T06956：把 A2P 控制会话接到浮层。P2AAccessibilityService 收到 control_request /
     * control_result / control_stop 后经 P2AControlInbox 回调，页面只负责展示状态；
     * 停止动作回 control_stop，避免只收起 UI 而远端仍持有控制权。
     */
    private fun registerControlListener() {
        val listener = object : P2AControlInbox.Listener {
            override fun onRequest(event: P2ARouteEvent.Request) {
                // 请求阶段的允许/拒绝由无障碍服务的模态浮层负责，页面只记住会话身份，避免双浮层。
                controlRequestId = event.requestId
                controlDeviceName = event.from.ifBlank { "电脑" }
                auditControl(ControlAuditLog.Kind.REQUEST, event.requestId, "p2a")
                Log.i(TAG, "control request received id=${event.requestId}")
            }

            override fun onResult(event: P2ARouteEvent.Result) {
                if (!event.allow) {
                    auditControl(ControlAuditLog.Kind.DENY, event.requestId, "p2a", event.reason)
                    Log.i(TAG, "control request denied id=${event.requestId} reason=${event.reason}")
                    runOnUiThread {
                        controlRequestId = ""
                        controlOverlay.hide()
                    }
                    return
                }
                auditControl(ControlAuditLog.Kind.GRANT, event.requestId, "p2a")
                Log.i(TAG, "control active id=${event.requestId}")
                runOnUiThread {
                    renderControlState(
                        ControlUiState(
                            phase = ControlUiPhase.ACTIVE,
                            deviceName = controlDeviceName,
                            direction = ControlDirection.PC_TO_PHONE,
                        ),
                    )
                }
            }

            override fun onStop(reason: String) {
                auditControl(
                    ControlAuditLog.Kind.STOP,
                    controlRequestId.ifEmpty { P2AControlInbox.activeRequestId },
                    "p2a",
                    reason,
                )
                Log.i(TAG, "control stopped reason=$reason")
                runOnUiThread {
                    controlRequestId = ""
                    controlOverlay.hide()
                }
            }

            override fun onRevoked(reason: String) = onStop(reason)

            // 激活中锁屏已由 router.stop -> onStop 收口；onLock 只用于采集端暂停/广播，这里不再重复记 STOP。
            override fun onLock(reason: String) = Unit
        }
        controlListener = listener
        P2AControlInbox.listener = listener
    }

    /** 浮层「停止控制」：优先交回无障碍服务收口（清 router、回 control_stop），服务未连接时只收本地 UI。 */
    private fun stopControlFromOverlay() {
        val handledByService = P2AControlInbox.stop()
        val requestId = controlRequestId.ifEmpty { P2AControlInbox.activeRequestId }
        if (!handledByService && requestId.length >= ControlPacketCodec.MIN_REQUEST_ID_BYTES) {
            runCatching {
                ControlPacketCodec.Packet(
                    op = ControlPacketCodec.OP_STOP,
                    direction = ControlPacketCodec.Direction.P2A,
                    requestId = requestId,
                    reason = "user",
                ).encode()
            }.onSuccess { P2AControlInbox.send(it) }
                .onFailure { Log.w(TAG, "control stop encode failed: ${it.javaClass.simpleName}") }
        }
        controlRequestId = ""
        controlOverlay.hide()
    }

    private fun showCornerHint(text: String) {
        Log.i(TAG, "corner hint: $text")
        cornerHint.text = text
        cornerHint.visibility = View.VISIBLE
        main.removeCallbacks(hideCornerHint)
        main.postDelayed(hideCornerHint, NOTICE_MS)
    }

    private val hideCornerHint = Runnable { cornerHint.visibility = View.GONE }

    /** 画面标识（PRD FS-05）：默认不显示画质信息，用户在设置页开启后才常驻当前画幅与码率。 */
    private fun buildQualityBadge(): TextView {
        qualityBadge = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            // T08601：角标直接压在投屏画面上，黑屏时次级白（70%）只剩「深灰压黑」。
            // 按 StatusColors 的浮层规则：90% 页底 + 正文白，纯黑与纯白画面两端都 ≥4.5:1。
            setTextColor(StatusColors.overlayText())
            setBackgroundColor(StatusColors.BAR_LAYER)
            setPadding(
                Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP),
                Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP),
            )
            visibility = View.GONE
        }
        return qualityBadge
    }

    /** 读数只反映「此刻真的在放画面」：没在投屏时角标留着会把最后一帧的码率当成现状。 */
    private fun refreshQualityBadge() {
        val width = host.qualityWidth
        if (!store.qualityBadgeEnabled() || !isCasting || width <= 0) {
            qualityBadge.visibility = View.GONE
            return
        }
        qualityBadge.text = "${width}x${host.qualityHeight} · ${bitRateText(host.qualityKbps)}"
        qualityBadge.visibility = View.VISIBLE
    }

    /**
     * 角标上的码率写法：够 1 Mbps 才写成 Mbps（带一位小数），否则直接写 kbps。
     * 镜像一屏静止内容约 50kbps，取整成 Mbps 就会写成「0 Mbps」，
     * 用户读到的是「没在传」，实际是「画面没变化」——这两件事必须能分清。
     */
    private fun bitRateText(kbps: Int): String =
        if (kbps < 1_000) "$kbps kbps" else "${kbps / 1000}.${kbps % 1000 / 100} Mbps"

    /**
     * TV 只读画质/延迟 HUD（REQ-018）：默认关闭，用户在设置页打开后才出现。
     * 只读、不抢焦点、不进投屏协议；4 行固定指标由 [PerfHudText] 统一渲染。
     */
    private fun buildPerfHud(): TextView {
        perfHud = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            // 底色是深色遮罩；同时使用恒白的 TEXT_ON_DARK，避免浅色主题下
            // TEXT_PRIMARY 变成深字叠黑底，HUD 只剩一个看不清的黑色矩形。
            setTextColor(Theme.TEXT_ON_DARK)
            typeface = Typeface.MONOSPACE
            setPadding(
                Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP),
                Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP),
            )
            background = GradientDrawable().apply {
                setColor(Theme.SCRIM_STRONG)
                cornerRadius = Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP).toFloat()
            }
            visibility = View.GONE
            A11y.decorative(this)
        }
        return perfHud
    }

    /** 只反映「此刻真的在投屏」；没有快照时用全 UNKNOWN 文案，不把 0 冒充成达标。 */
    private fun refreshPerfHud() {
        if (!::perfHud.isInitialized) return
        if (!store.perfHudEnabled() || !isCasting) {
            perfHud.visibility = View.GONE
            return
        }
        perfHud.text = PerfHudText.render(perfHudSnapshot ?: PerfHudSnapshot())
        perfHud.visibility = View.VISIBLE
    }

    /** 待连接页右上角的显示设置入口；投屏中收起，长按画面仍可唤出。2026-12-11：改为齿轮图标，不再显示文字。 */
    private fun buildSettingsEntry(): ImageButton {
        val size = if (isTv) 52 else 44
        settingsEntry = ImageButton(this).apply {
            setImageResource(R.drawable.ic_settings_gear)
            imageTintList = ColorStateList.valueOf(Theme.ACCENT)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(Theme.dp(this@ReceiverActivity, 10), Theme.dp(this@ReceiverActivity, 10), Theme.dp(this@ReceiverActivity, 10), Theme.dp(this@ReceiverActivity, 10))
            stateListAnimator = null
            // 画面可能是任意内容：图标自带深色半透明圆底，不靠画面本身保证对比度。
            background = overlayIconBackground()
            minimumWidth = Theme.dp(this@ReceiverActivity, size)
            minimumHeight = Theme.dp(this@ReceiverActivity, size)
            setOnClickListener { showSettings() }
            bindTvDirectClick(this)
            A11y.describe(this, A11yCopy.settingsEntry(false))
            TooltipCompat.setTooltipText(this, "显示设置")
        }
        return settingsEntry
    }

    /** T09204：投屏右下角横竖切换按钮——无文字图标，与设置入口同样带深色圆底和按压反馈。 */
    private fun buildOrientationToggle(): ImageButton {
        val size = if (isTv) 52 else 44
        orientationToggle = ImageButton(this).apply {
            setImageResource(R.drawable.ic_orientation_switch)
            imageTintList = ColorStateList.valueOf(Theme.ACCENT)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(
                Theme.dp(this@ReceiverActivity, 10), Theme.dp(this@ReceiverActivity, 10),
                Theme.dp(this@ReceiverActivity, 10), Theme.dp(this@ReceiverActivity, 10),
            )
            stateListAnimator = null
            background = overlayIconBackground()
            minimumWidth = Theme.dp(this@ReceiverActivity, size)
            minimumHeight = Theme.dp(this@ReceiverActivity, size)
            visibility = View.GONE
            setOnClickListener { toggleOrientation() }
            bindTvDirectClick(this)
        }
        refreshOrientationToggle()
        return orientationToggle
    }

    /**
     * TV/盒子端触控与鼠标点击兜底：TvFocus 会给控件打开 focusableInTouchMode，
     * 未聚焦时第一次抬手会被系统用来聚焦而吞掉 click（AOSP View.onTouchEvent 的 focusTaken）。
     * 这两个悬浮图标直接消费按下/抬起并补一次 performClick，单击即生效；遥控器确认键仍走焦点点击。
     */
    private fun bindTvDirectClick(button: View) {
        if (!isTv) return
        button.setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    true
                }
                else -> true
            }
        }
    }

    /**
     * 设置面板内可点控件的 TV 首次点按兜底：TvFocus 会给控件打开 focusableInTouchMode，
     * 未聚焦的控件第一次抬手会被系统用来聚焦并吞掉 click（AOSP View.onTouchEvent 的 focusTaken），
     * 导致设置卡片和按钮需要点两次。这里不改 focusableInTouchMode，也不拦截滑动：
     * 只有「按下前未聚焦 + 抬手仍是一次短按」时补一次 performClick，其余事件交回原控件处理。
     */
    private fun bindTvFirstTapClicks(root: View) {
        if (!isTv) return
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        val longPressMs = ViewConfiguration.getLongPressTimeout().toLong()
        if (root.isClickable && root.hasOnClickListeners()) {
            var downX = 0f
            var downY = 0f
            var downFocused = false
            var downAt = 0L
            root.setOnTouchListener { view, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = event.x
                        downY = event.y
                        downFocused = view.isFocused
                        downAt = event.eventTime
                        false
                    }
                    MotionEvent.ACTION_UP -> {
                        val moved = kotlin.math.abs(event.x - downX) > slop || kotlin.math.abs(event.y - downY) > slop
                        val shortTap = event.eventTime - downAt < longPressMs
                        if (!downFocused && !moved && shortTap) {
                            view.isPressed = false
                            view.performClick()
                            true
                        } else {
                            false
                        }
                    }
                    else -> false
                }
            }
        }
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) bindTvFirstTapClicks(root.getChildAt(i))
        }
    }

    private fun overlayIconBackground(): RippleDrawable {
        val circle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Theme.SCRIM)
            setStroke(Theme.dp(this@ReceiverActivity, 1), Theme.component.cardStroke)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Theme.FOCUS_FILL),
            circle,
            // mask 只看 alpha：用不透明令牌把水波纹裁在圆内。
            GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Theme.TEXT_ON_DARK) },
        )
    }

    private fun isTvTurned(): Boolean = isTv && tvQuarterTurns % 2 != 0

    private fun isLandscapeNow(): Boolean {
        if (isTv) {
            // TV 物理屏固定横屏：切换的是画面内容方向，按钮描述必须跟实际呈现的方向一致。
            val sourceLandscape = if (shownWidth > 0 && shownHeight > 0) {
                shownWidth > shownHeight
            } else if (::root.isInitialized && root.width > 0 && root.height > 0) {
                root.width > root.height
            } else {
                resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
            }
            return sourceLandscape.xor(isTvTurned())
        }
        orientationOverride?.let { return it == ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        if (::root.isInitialized && root.width > 0 && root.height > 0) return root.width > root.height
        return resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    }

    private fun refreshOrientationToggle() {
        if (!::orientationToggle.isInitialized) return
        val toLandscape = !isLandscapeNow()
        A11y.describe(orientationToggle, A11yCopy.orientationToggle(toLandscape))
        TooltipCompat.setTooltipText(orientationToggle, A11yCopy.orientationAction(toLandscape))
    }

    /**
     * T09204：点击右下角图标立即把接收端画面切到相反方向。
     * 只覆盖本次投屏会话的窗口方向，不改用户落盘的「旋转跟随」偏好；
     * 不调用系统栏显隐，避免点击功能图标反把控制按钮藏掉。
     */
    private fun toggleOrientation() {
        if (!isCasting) return
        if (isTv) {
            val toLandscape = !isLandscapeNow()
            tvQuarterTurns = (tvQuarterTurns + 1) % 2
            Log.i(TAG, "tv orientation toggle -> ${if (toLandscape) "landscape" else "portrait"} turns=$tvQuarterTurns")
            animateOrientationIcon()
            refreshOrientationToggle()
            if (!systemBarsHidden) {
                main.removeCallbacks(autoHideSystemBars)
                main.postDelayed(autoHideSystemBars, ImmersiveBars.AUTO_HIDE_MS)
            }
            if (::root.isInitialized) root.post { refitVideo(); syncVirtualMouseCursor() }
            return
        }
        val toLandscape = !isLandscapeNow()
        orientationOverride = if (toLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        gyroTracker.resetAccumulator()
        Log.i(TAG, "orientation toggle -> ${if (toLandscape) "landscape" else "portrait"}")
        animateOrientationIcon()
        applyFollowRotation()
        refreshOrientationToggle()
        if (!systemBarsHidden) {
            main.removeCallbacks(autoHideSystemBars)
            main.postDelayed(autoHideSystemBars, ImmersiveBars.AUTO_HIDE_MS)
        }
        if (::root.isInitialized) root.post { refitVideo(); syncVirtualMouseCursor() }
    }

    private fun animateOrientationIcon() {
        if (!::orientationToggle.isInitialized) return
        if (!DeviceProbe.policy(this).animationsEnabled) return
        orientationToggle.animate().cancel()
        orientationToggle.animate().rotationBy(180f).setDuration(180L).start()
    }

    /**
     * 手机作为接收端时的旋转跟随：开启后忽略系统旋转锁，按传感器四方向跟随设备物理旋转；
     * 关闭后锁在当前方向（PRD FS-08：关闭后固定上次方向）。TV 不跟随设备物理旋转。
     */
    private fun applyFollowRotation() {
        // TV 屏幕固定横屏，系统窗口方向请求通常被忽略；手动翻转在 refitVideo 里旋转画面。
        if (isTv) return
        // T09204：手动横竖切换优先于「旋转跟随」，两者都在本次会话内生效。
        orientationOverride?.let {
            requestedOrientation = it
            updateGyroListener()
            return
        }
        requestedOrientation = if (followRotation) {
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
        } else {
            ActivityInfo.SCREEN_ORIENTATION_LOCKED
        }
        updateGyroListener()
    }

    /** 陀螺仪横竖只在投屏中、开启旋转跟随且没有手动横竖覆盖时生效。 */
    private fun shouldUseGyro(): Boolean =
        isCasting && followRotation && orientationOverride == null && !isTv && !inPipMode && resumed

    private fun updateGyroListener() {
        val manager = sensorManager
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        val want = shouldUseGyro() && sensor != null
        if (want && !gyroListenerRegistered && manager != null && sensor != null) {
            lastGyroTimestampNs = 0L
            gyroListenerRegistered = runCatching {
                manager.registerListener(gyroListener, sensor, SensorManager.SENSOR_DELAY_GAME)
            }.getOrDefault(false)
        } else if (!want && gyroListenerRegistered) {
            runCatching { manager?.unregisterListener(gyroListener) }
            gyroListenerRegistered = false
            lastGyroTimestampNs = 0L
        }
    }

    private fun applyGyroOrientation() {
        if (!shouldUseGyro()) return
        val target = if (gyroTracker.isLandscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        if (requestedOrientation == target) return
        requestedOrientation = target
        Log.i(TAG, "gyro auto rotation -> ${if (gyroTracker.isLandscape) "landscape" else "portrait"}")
        animateOrientationIcon()
        // 方向提示/无障碍描述等窗口真正旋转后由 onConfigurationChanged 刷新，避免读到旋转前的宽高。
        if (::root.isInitialized) root.post { refitVideo(); syncVirtualMouseCursor() }
    }

    private fun supportsPip(): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun pipAspectRatio(): Rational {
        val videoW = if (shownWidth > 0 && shownHeight > 0) shownWidth else resources.displayMetrics.widthPixels
        val videoH = if (shownWidth > 0 && shownHeight > 0) shownHeight else resources.displayMetrics.heightPixels
        if (videoW <= 0 || videoH <= 0) return Rational(16, 9)
        val ratio = (videoW.toFloat() / videoH.toFloat()).coerceIn(0.42f, 2.39f)
        return if (ratio >= 1f) {
            Rational((ratio * 1000f).toInt().coerceAtLeast(1), 1000)
        } else {
            Rational(1000, (1000f / ratio).toInt().coerceAtLeast(1))
        }
    }

    private fun buildPipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder().setAspectRatio(pipAspectRatio())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // Android 12+ 切到其他应用时自动进入小窗置顶；更早版本由 onUserLeaveHint 兜底。
            builder.setAutoEnterEnabled(isCasting && !isTv)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !supportsPip()) return
        runCatching { setPictureInPictureParams(buildPipParams()) }
            .onFailure { Log.w(TAG, "update PiP params failed: ${Redactor.throwable(it)}") }
    }

    /** 从当前应用离开时自动收成小窗并置顶，切换到其他应用时仍保留被控画面。 */
    private fun enterPipIfPossible() {
        if (!isCasting || isTv || inPipMode || !supportsPip()) return
        runCatching { enterPictureInPictureMode(buildPipParams()) }
            .onFailure { Log.w(TAG, "enter PiP failed: ${Redactor.throwable(it)}") }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ 已由 setAutoEnterEnabled 在离开时自动进入小窗，再手动调用会抛 IllegalStateException。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S || inPipMode) return
        enterPipIfPossible()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (inPipMode == isInPictureInPictureMode) return
        inPipMode = isInPictureInPictureMode
        Log.i(TAG, "pip mode=$inPipMode casting=$isCasting")
        applyPipUi(inPipMode)
    }

    private fun applyPipUi(inPip: Boolean) {
        if (inPip) {
            controlOverlay.setPipSuppressed(true)
            if (::settingsEntry.isInitialized) settingsEntry.visibility = View.GONE
            if (::orientationToggle.isInitialized) orientationToggle.visibility = View.GONE
            if (::settingsOverlay.isInitialized) settingsOverlay.visibility = View.GONE
            if (::settingsSheet.isInitialized && settingsSheet.isShowing) settingsSheet.hide()
            if (::endBar.isInitialized) endBar.visibility = View.GONE
            if (::promptBar.isInitialized) promptBar.visibility = View.GONE
            if (::longPressCatcher.isInitialized) longPressCatcher.visibility = View.GONE
            if (::waiting.isInitialized) waiting.visibility = View.GONE
            if (::recoveryBar.isInitialized) recoveryBar.visibility = View.GONE
            if (::cornerHint.isInitialized) cornerHint.visibility = View.GONE
            endConfirmUntil = 0L
        } else {
            controlOverlay.setPipSuppressed(false)
            // 退出小窗时窗口方向可能已变化：重置陀螺仪基准，避免恢复后第一次翻转方向判反。
            if (isCasting) gyroTracker.reset(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            // 进入小窗时被隐藏的提示条按状态回放：恢复条由 onRecovery 事件驱动，不重放会永久消失。
            if (::recoveryBar.isInitialized) {
                recoveryBar.visibility = if (recoveryActive) View.VISIBLE else View.GONE
            }
            if (::promptBar.isInitialized) {
                promptBar.visibility = if (promptVisible) View.VISIBLE else View.GONE
            }
            if (isCasting) {
                if (::settingsEntry.isInitialized) {
                    settingsEntry.visibility = if (systemBarsHidden && !A11y.talkBackEnabled(this)) View.GONE else View.VISIBLE
                }
                updateOrientationToggleVisibility()
                if (::longPressCatcher.isInitialized) longPressCatcher.visibility = View.VISIBLE
                if (systemBarsHidden) ImmersiveBars.hide(this)
            }
        }
        updateGyroListener()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Log.i(TAG, "configuration orientation=${newConfig.orientation} requested=$requestedOrientation")
        // 系统旋转（FULL_SENSOR）或手动切换都可能先于陀螺仪改变真实方向，同步基准避免下次翻转方向判反。
        gyroTracker.reset(newConfig.orientation == Configuration.ORIENTATION_LANDSCAPE)
        // 切方向时窗口可能重置系统栏状态，投屏全面屏要立即重新压回隐藏；控制按钮显隐不随方向重置。
        if (isCasting && systemBarsHidden) ImmersiveBars.hide(this)
        refreshOrientationToggle()
        if (::root.isInitialized) root.post {
            refreshOrientationToggle()
            refitVideo()
            syncVirtualMouseCursor()
        }
    }

    /** 新编码配置到达：跟随方向并按模式重新计算画面区域（PRD FS-08 步骤 2）。 */
    private fun onVideoSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        latestWidth = width
        latestHeight = height
        if (shownWidth <= 0 || shownHeight <= 0 || followRotation) {
            shownWidth = width
            shownHeight = height
        }
        Log.i(TAG, "video size ${width}x$height follow=$followRotation shown=${shownWidth}x$shownHeight")
        refitVideo()
        // 关闭旋转跟随后画面冻结在旧方向：新方向既不上屏，也不再弹旧的「竖屏」文字标签
        // （T09204：方向入口统一收敛到右下角无文字切换图标）。
        val shownPortrait = shownHeight > shownWidth
        if (isCasting && !shownPortrait && !modeHintShown && DisplayFit.mismatched(contentWidth, contentHeight, shownWidth, shownHeight)) {
            modeHintShown = true
            showCornerHint("比例与屏幕不同 · 长按可切换显示模式")
        }
        lastPortrait = shownPortrait
        if (isCasting) updatePipParams()
    }

    private fun refitVideo() {
        // 同一块 Surface 同时只承载一路内容：本地媒体有画幅时优先按它摆放，
        // 否则用镜像的 CONFIG 尺寸。否则推送视频会被 Surface 直接拉满，竖屏片变横扁
        val videoW = if (dlnaWidth > 0 && dlnaHeight > 0) dlnaWidth else shownWidth
        val videoH = if (dlnaWidth > 0 && dlnaHeight > 0) dlnaHeight else shownHeight
        if (videoW <= 0 || videoH <= 0) return
        // T06839：root 的内边距已让位系统栏，取景必须按「可用内容区」算；
        // 继续用 root.width/height 会让画面比可视区域大一圈，正好压在状态栏/手势条下面。
        val boxW = contentWidth
        val boxH = contentHeight
        if (boxW <= 0 || boxH <= 0) return
        val turned = isTvTurned()
        // 旋转后的目标可视矩形按交换宽高后的画幅计算；SurfaceView 自身仍承载原始方向缓冲区，
        // 只交换布局宽高再旋转 90°，SurfaceFlinger 直接把原始帧转成横屏满幅。
        val fitW = if (turned) videoH else videoW
        val fitH = if (turned) videoW else videoH
        val viewport = DisplayFit.viewport(displayMode, boxW, boxH, fitW, fitH)
        if (viewport.width <= 0 || viewport.height <= 0) return
        Log.i(
            TAG,
            "fit ${displayMode.name} video=${videoW}x$videoH box=${boxW}x$boxH -> ${viewport.width}x${viewport.height}" +
                if (turned) " turned=90" else "",
        )
        val layoutW = if (turned) viewport.height else viewport.width
        val layoutH = if (turned) viewport.width else viewport.height
        val targetRotation = if (turned) 90f else 0f
        val params = surfaceView.layoutParams as? FrameLayout.LayoutParams ?: return
        if (params.width == layoutW && params.height == layoutH &&
            params.gravity == Gravity.CENTER && surfaceView.rotation == targetRotation
        ) {
            syncVirtualMouseCursor()
            return
        }
        surfaceView.rotation = targetRotation
        params.width = layoutW
        params.height = layoutH
        params.gravity = Gravity.CENTER
        surfaceView.layoutParams = params
        surfaceView.post { syncVirtualMouseCursor() }
    }

    private fun buildSettingsOverlay(): FrameLayout {
        val scroller = buildSettingsScroller()
        settingsOverlay = FrameLayout(this).apply {
            // 完全不透明：320dpi 下底层设备名/状态栏内容不会再从顶部露出。
            setBackgroundColor(Theme.BACKGROUND)
            visibility = View.GONE
            addView(scroller, FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ))
            addView(buildSettingsSheet(), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            ))
        }
        return settingsOverlay
    }

    private fun buildSettingsSheet(): BottomSheetPanel = BottomSheetPanel(
        this,
        // T09203：Sheet 与设置首页共用同一套安全区；TV/横屏大屏 5% 安全区不再被固定 20dp 吃掉。
        horizontalInsetPx = pagePadH(Theme.SPACE_XL_DP),
        bottomInsetPx = if (isTv) {
            maxOf(Theme.dp(this, Theme.SPACE_SM_DP), safeInsets.vertical)
        } else {
            Theme.dp(this, Theme.SPACE_SM_DP)
        },
    ).apply {
        onClosed = {
            A11y.showSubtree(settingsScroller)
            openSheetId?.let { id -> settingsCards[id]?.requestFocus() }
            openSheetId = null
        }
        settingsSheet = this
    }

    private fun buildSettingsScroller(): ScrollView {
        val panel = buildSettingsPanel()
        settingsScroller = ScrollView(this).apply {
            isFillViewport = true
            addView(panel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            visibility = View.GONE
        }
        return settingsScroller
    }

    private fun buildSettingsPanel(): LinearLayout {
        settingsPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Theme.BACKGROUND)
            setPadding(pagePadH(Theme.SPACE_XL_DP), pagePadV(Theme.SPACE_XL_DP), pagePadH(Theme.SPACE_XL_DP), pagePadV(Theme.SPACE_LG_DP))
        }
        settingsPanel.addView(TextView(this).apply {
            text = "显示设置"
            textSize = FocusPolicy.titleSp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
            tag = TAG_HOME_ONLY
        })
        settingsPanel.addView(sectionLabel("显示模式"))
        for (mode in DisplayMode.entries) {
            val row = TextView(this).apply {
                textSize = FocusPolicy.bodySp(isTv)
                setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
                setOnClickListener { chooseMode(mode) }
                UiKit.touchTarget(this)
            }
            modeRows[mode] = row
            settingsPanel.addView(row, matchWidth())
        }
        settingsPanel.addView(View(this).apply { setBackgroundColor(Theme.DIVIDER) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, Theme.dp(this@ReceiverActivity, 1)))
        rotationRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
            UiKit.touchTarget(this)
            setOnClickListener {
                followRotation = !followRotation
                store.saveFollowRotation(followRotation)
                orientationOverride = null
                gyroTracker.reset(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
                applyFollowRotation()
                refreshOrientationToggle()
                if (followRotation && latestWidth > 0) {
                    shownWidth = latestWidth
                    shownHeight = latestHeight
                    lastPortrait = shownHeight > shownWidth
                }
                Log.i(TAG, "follow rotation -> $followRotation shown=${shownWidth}x$shownHeight")
                refreshSettings()
                refitVideo()
            }
        }
        settingsPanel.addView(sectionLabel("显示行为"))
        settingsPanel.addView(rotationRow, matchWidth())
        labelRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
            UiKit.touchTarget(this)
            setOnClickListener {
                orientationSwitchEnabled = !orientationSwitchEnabled
                store.saveOrientationSwitchEnabled(orientationSwitchEnabled)
                refreshSettings()
                updateOrientationToggleVisibility()
            }
        }
        settingsPanel.addView(labelRow, matchWidth())
        autoStartRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
            UiKit.touchTarget(this)
            setOnClickListener {
                store.saveAutoStartEnabled(!store.autoStartEnabled())
                refreshSettings()
            }
        }
        settingsPanel.addView(autoStartRow, matchWidth())
        // PRD FS-04：信令端点由部署方决定，所以只做手填入口，不内置任何默认外部地址
        crossNetRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
            setOnClickListener { editSignaling() }
            UiKit.touchTarget(this)
        }
        settingsPanel.addView(crossNetRow, matchWidth())
        settingsPanel.addView(TextView(this).apply {
            text = "填了才启用；只交换建连信息，画面不经服务器"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, 10))
        }, matchWidth())
        settingsPanel.addView(divider(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Theme.dp(this@ReceiverActivity, 1),
        ))
        // FS-05：先把「本机最高支持哪一档、为什么没有 4K」写在档位列表上方，
        // 再列出可选档位——不可达的档位由 populateQualityRows 决定连行都不生成
        settingsPanel.addView(sectionLabel("画质"))
        gateLine = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
        }
        settingsPanel.addView(gateLine, matchWidth())
        qualityContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        settingsPanel.addView(qualityContainer, matchWidth())
        badgeRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
            UiKit.touchTarget(this)
            setOnClickListener {
                store.saveQualityBadgeEnabled(!store.qualityBadgeEnabled())
                refreshSettings()
                refreshQualityBadge()
            }
        }
        settingsPanel.addView(badgeRow, matchWidth())
        hudRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
            UiKit.touchTarget(this)
            setOnClickListener {
                store.savePerfHudEnabled(!store.perfHudEnabled())
                refreshSettings()
                refreshPerfHud()
            }
        }
        settingsPanel.addView(hudRow, matchWidth())
        settingsPanel.addView(divider(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Theme.dp(this@ReceiverActivity, 1),
        ))
        // T06113：访问控制放在隐私之前——它决定“谁能上屏”，比日志清理更靠前。
        settingsPanel.addView(sheetMarker("access"))
        settingsPanel.addView(sectionLabel("访问控制"))
        settingsPanel.addView(TextView(this).apply {
            text = "新设备如何获得投屏权限；已信任设备 30 天内使用可免确认"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
        }, matchWidth())
        for (mode in AccessMode.entries) {
            val row = TextView(this).apply {
                textSize = FocusPolicy.bodySp(isTv)
                setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
                setOnClickListener { chooseAccessMode(mode) }
                UiKit.touchTarget(this)
            }
            accessModeRows[mode] = row
            settingsPanel.addView(row, matchWidth())
        }
        pinSettingsRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            setOnClickListener { showPinEditor() }
            UiKit.touchTarget(this)
        }
        settingsPanel.addView(pinSettingsRow, matchWidth())
        settingsPanel.addView(TextView(this).apply {
            text = "信任列表"
            textSize = FocusPolicy.sectionTitleSp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP))
        }, matchWidth())
        trustSummary = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
        }
        settingsPanel.addView(trustSummary, matchWidth())
        trustContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        settingsPanel.addView(trustContainer, matchWidth())
        clearTrustRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            setOnClickListener { confirmClearTrust() }
            UiKit.touchTarget(this)
        }
        settingsPanel.addView(clearTrustRow, matchWidth())
        settingsPanel.addView(divider(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Theme.dp(this@ReceiverActivity, 1),
        ))
        // T06828：明文兼容是「整段会话不加密」的总闸，默认关。开启必须由用户在大屏点，
        // 命中时的告警由 ReceiverSession 记一行，别让它悄悄降级。
        settingsPanel.addView(sectionLabel("兼容性"))
        plainLegacyRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener {
                store.savePlainLegacyEnabled(!store.plainLegacyEnabled())
                refreshSettings()
                Log.w(TAG, "plain legacy compat -> ${store.plainLegacyEnabled()}")
                showCornerHint(
                    if (store.plainLegacyEnabled()) "明文兼容已开启：老发送端的画面与投屏码不加密"
                    else "明文兼容已关闭：仅接受加密会话",
                )
            }
        }
        settingsPanel.addView(plainLegacyRow, matchWidth())
        settingsPanel.addView(divider(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Theme.dp(this@ReceiverActivity, 1),
        ))
        // T06620：P2A 权限向导。先总开关，再无障碍，最后说明屏幕授权按会话进行。
        settingsPanel.addView(sheetMarker("remote"))
        settingsPanel.addView(sectionLabel("P2A 远程控制"))
        p2aStatusLine = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
        }
        settingsPanel.addView(p2aStatusLine, matchWidth())
        p2aControlRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener {
                val state = currentP2APermissionState()
                if (!state.apiSupported) {
                    showCornerHint("本机 Android 版本过低，不能被电脑控制")
                    return@setOnClickListener
                }
                store.saveControlEnabled(!store.controlEnabled())
                refreshSettings()
                Log.i(TAG, "p2a control enabled -> ${store.controlEnabled()}")
            }
        }
        settingsPanel.addView(p2aControlRow, matchWidth())
        p2aAccessibilityRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener {
                val state = currentP2APermissionState()
                when (state.mode) {
                    P2APermissionMode.READ_ONLY ->
                        showCornerHint("本机 Android 版本过低，无需配置无障碍")
                    P2APermissionMode.NEEDS_CONTROL_OPT_IN ->
                        showCornerHint("请先开启「允许被控制」")
                    else -> openAccessibilitySettings()
                }
            }
        }
        settingsPanel.addView(p2aAccessibilityRow, matchWidth())
        p2aCaptureRow = TextView(this).apply {
            text = "屏幕画面：每次会话单独授权（不会预授权）"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
        }
        settingsPanel.addView(p2aCaptureRow, matchWidth())
        // A2P 入口收在设置页：投屏画面保持整屏，不用常驻按钮占位；请求仍需电脑端确认。
        settingsPanel.addView(sectionLabel("A2P 控制电脑"))
        a2pStatusRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
        }
        settingsPanel.addView(a2pStatusRow, matchWidth())
        a2pRequestRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener { toggleA2PControl() }
        }
        settingsPanel.addView(a2pRequestRow, matchWidth())
        a2pDisplayRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            visibility = View.GONE
            UiKit.touchTarget(this)
            setOnClickListener { chooseA2PDisplay() }
        }
        settingsPanel.addView(a2pDisplayRow, matchWidth())
        a2pShowRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            visibility = View.GONE
            UiKit.touchTarget(this)
            setOnClickListener {
                hideSettings()
                controlOverlay.showToolbar()
                showCornerHint(ControlUiCopy.toolbarShownAnnouncement())
            }
        }
        settingsPanel.addView(a2pShowRow, matchWidth())
        // 按钮按压反馈：快捷面板、底部工具栏和鼠标条共用两个独立开关，默认全开；关闭只影响反馈，不影响点击。
        settingsPanel.addView(divider(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Theme.dp(this@ReceiverActivity, 1),
        ))
        settingsPanel.addView(sectionLabel("按钮反馈"))
        hapticFeedbackRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener { toggleHapticFeedback() }
        }
        settingsPanel.addView(hapticFeedbackRow, matchWidth())
        soundFeedbackRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener { toggleSoundFeedback() }
        }
        settingsPanel.addView(soundFeedbackRow, matchWidth())
        settingsPanel.addView(TextView(this).apply {
            text = "作用于快捷操作面板、底部工具栏和鼠标条按钮；关闭后仍可正常点击。"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
        }, matchWidth())
        // FR-17：文本输入与剪贴板同步是两组独立授权，入口与控制分组同屏但各自独立，
        // 避免被理解成“允许控制就等于允许发文本/发剪贴板”。默认关闭，与控制授权完全解耦。
        settingsPanel.addView(sectionLabel("文本与剪贴板（独立授权）"))
        textInputRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener { toggleTextInput() }
        }
        settingsPanel.addView(textInputRow, matchWidth())
        clipboardSyncRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener { toggleClipboardSync() }
        }
        settingsPanel.addView(clipboardSyncRow, matchWidth())
        settingsPanel.addView(TextView(this).apply {
            text = "两项默认关闭；只发送本机内容，不读取电脑的剪贴板或窗口内容。关闭后立即停止发送。"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, 10))
        }, matchWidth())
        settingsPanel.addView(divider(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Theme.dp(this@ReceiverActivity, 1),
        ))
        // FR-16：文件访问是独立授权，入口与控制分组分开，避免被理解成“允许控制就等于允许文件”。
        settingsPanel.addView(sheetMarker("files"))
        settingsPanel.addView(sectionLabel("文件传输（独立授权）"))
        fileAccessRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener { toggleFileAccess() }
        }
        settingsPanel.addView(fileAccessRow, matchWidth())
        fileTaskRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            UiKit.touchTarget(this)
            setOnClickListener { openFileTasks() }
        }
        settingsPanel.addView(fileTaskRow, matchWidth())
        settingsPanel.addView(TextView(this).apply {
            text = "文件访问默认关闭，开启后电脑才能浏览本机 AirMirror 共享目录；控制授权不会自动开启它。"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, 10))
        }, matchWidth())
        settingsPanel.addView(divider(), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            Theme.dp(this@ReceiverActivity, 1),
        ))
        settingsPanel.addView(TextView(this).apply {
            text = "隐私"
            textSize = FocusPolicy.sectionTitleSp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
        }, matchWidth())
        settingsPanel.addView(TextView(this).apply {
            // PRD FS-11「首次启动一句话数据边界说明」在设置页也要有一句，不使用长文弹窗
            text = "画面、文件名、地址都不保存；投屏内容只在本次会话内使用"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, 10))
        }, matchWidth())
        diagnosticsRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            setOnClickListener { toggleDiagnostics() }
            UiKit.touchTarget(this)
        }
        settingsPanel.addView(diagnosticsRow, matchWidth())
        controlAuditRow = TextView(this).apply {
            text = "导出控制审计（最近 7 天，已脱敏）"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            setOnClickListener { exportControlAudit() }
            UiKit.touchTarget(this)
        }
        settingsPanel.addView(controlAuditRow, matchWidth())
        metricsRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
            setOnClickListener { showMetricsBoard() }
            UiKit.touchTarget(this)
        }
        settingsPanel.addView(metricsRow, matchWidth())
        clearDataRow = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
            setOnClickListener { clearLocalData() }
            UiKit.touchTarget(this)
        }
        settingsPanel.addView(clearDataRow, matchWidth())
        settingsPanel.addView(UiKit.button(this, kind = UiKit.Kind.Primary).apply {
            text = "完成"
            A11y.describe(this, A11yCopy.finish())
            setOnClickListener { hideSettings() }
            tag = TAG_HOME_ONLY
        }, matchWidth())
        val allContent = settingsPanel
        val home = buildSettingsHome()
        splitSettingsContent(allContent, home)
        settingsPanel = home
        refreshSettings()
        return home
    }

    private fun sheetMarker(id: String) = View(this).apply { tag = "sheet:$id" }

    private fun buildSettingsHome(): LinearLayout {
        val home = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Theme.BACKGROUND)
            setPadding(pagePadH(Theme.SPACE_XL_DP), pagePadV(Theme.SPACE_XL_DP), pagePadH(Theme.SPACE_XL_DP), pagePadV(Theme.SPACE_LG_DP))
        }
        home.addView(TextView(this).apply {
            text = "显示设置"
            textSize = FocusPolicy.titleSp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP))
        })
        home.addView(TextView(this).apply {
            text = "按分组打开，改完即保存。"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
        })
        val grid = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val cardHost: ViewGroup = if (grid) {
            android.widget.GridLayout(this).apply { columnCount = 2 }
        } else {
            LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        }
        var cardIndex = 0
        for ((id, title, subtitle) in listOf(
            Triple("screen", "画面", "显示模式、旋转与画质"),
            Triple("access", "连接与授权", "访问模式、PIN、信任与兼容性"),
            Triple("remote", "远程控制", "P2A 被控与 A2P 控制电脑"),
            Triple("files", "文件与隐私", "文件访问、任务、诊断与清理"),
        )) {
            val card = TextView(this).apply {
                text = "$title\n$subtitle"
                textSize = FocusPolicy.bodySp(isTv)
                setTextColor(Theme.TEXT_PRIMARY)
                setPadding(Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
                setBackgroundColor(Theme.SURFACE)
                isClickable = true
                isFocusable = true
                UiKit.touchTarget(this)
                setOnClickListener { openSettingsSheet(id) }
            }
            settingsCards[id] = card
            if (cardHost is android.widget.GridLayout) {
                val lp = android.widget.GridLayout.LayoutParams(
                    android.widget.GridLayout.spec(cardIndex / 2),
                    android.widget.GridLayout.spec(cardIndex % 2, 1f),
                ).apply {
                    width = 0
                    height = ViewGroup.LayoutParams.WRAP_CONTENT
                    setMargins(Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP))
                }
                cardHost.addView(card, lp)
            } else {
                cardHost.addView(card, matchWidth().apply {
                    bottomMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP)
                })
            }
            cardIndex++
        }
        home.addView(cardHost, matchWidth())
        home.addView(UiKit.button(this, kind = UiKit.Kind.Primary).apply {
            text = "完成"
            A11y.describe(this, A11yCopy.finish())
            setOnClickListener { hideSettings() }
        }, matchWidth())
        return home
    }

    /** 把旧单列面板按 marker 拆成 4 个 Sheet 内容容器；控件实例与点击逻辑原样保留。 */
    private fun splitSettingsContent(all: LinearLayout, home: LinearLayout) {
        for (id in listOf("screen", "access", "remote", "files")) {
            sheetContents[id] = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
            }
        }
        var bucket = "screen"
        val children = ArrayList<View>()
        for (i in 0 until all.childCount) children += all.getChildAt(i)
        all.removeAllViews()
        for (child in children) {
            val tag = child.tag as? String
            if (tag == TAG_HOME_ONLY) continue
            if (tag != null && tag.startsWith("sheet:")) {
                bucket = tag.removePrefix("sheet:")
                continue
            }
            sheetContents[bucket]?.addView(child) ?: home.addView(child)
        }
    }

    private fun sectionLabel(text: String) = TextView(this).apply {
        this.text = text
        textSize = FocusPolicy.sectionTitleSp(isTv)
        setTextColor(Theme.ACCENT)
        setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP))
    }

    private fun divider() = View(this).apply { setBackgroundColor(Theme.DIVIDER) }

    /** 探测结果到位后才建档位行：列表内容取决于本机上限，早建会把 4K 行留在页面上。 */
    private fun populateQualityRows() {
        val ceiling = localCeiling ?: return
        if (qualityRows.isNotEmpty()) return
        Log.i(TAG, "quality rows built for ${ceiling.label} (${QualityTiers.reachable(ceiling).size} tiers)")
        val headline = gateReport?.let { FourGates.headline(ceiling, it) } ?: "本机最高支持 ${ceiling.label}"
        gateLine.text = if (probeSummary.isBlank()) headline else "$headline\n$probeSummary"
        val options = ArrayList<QualityTier?>()
        options += null
        options += QualityTiers.reachable(ceiling)
        for (tier in options) {
            val row = TextView(this).apply {
                textSize = FocusPolicy.bodySp(isTv)
                setPadding(0, Theme.dp(this@ReceiverActivity, 10), 0, Theme.dp(this@ReceiverActivity, 10))
                setOnClickListener { chooseQuality(tier) }
                UiKit.touchTarget(this)
            }
            qualityRows[tier] = row
            qualityContainer.addView(row, matchWidth())
        }
        refreshSettings()
    }

    private fun chooseQuality(tier: QualityTier?) {
        if (tier == qualityLock) {
            hideSettings()
            return
        }
        qualityLock = tier
        store.saveQualityLock(tier)
        // 投屏中改锁定要立刻重谈上限，否则这一档要到下次投屏才生效
        host.applyQualityLock()
        Log.i(TAG, "quality lock -> ${tier?.name ?: "auto"}")
        refreshSettings()
    }

    /** 控制审计只写元数据；事件频率低，单次后台线程即可，不阻塞触摸与授权。 */
    private fun auditControl(
        kind: ControlAuditLog.Kind,
        requestId: String,
        direction: String,
        reason: String = "",
        errorCode: String = "",
    ) {
        if (requestId.isEmpty()) return
        val entry = ControlAuditLog.Entry(
            timestampMs = System.currentTimeMillis(),
            sessionId = requestId,
            direction = direction,
            kind = kind,
            reason = reason,
            errorCode = errorCode,
        )
        thread(name = "airmirror-control-audit") {
            runCatching { controlAudit.append(entry) }
        }
    }

    /** 导出到 cacheDir 并告知路径；内容只来自 exportLines 的固定列。 */
    private fun exportControlAudit() {
        showCornerHint("正在导出控制审计")
        thread(name = "airmirror-control-audit-export") {
            val result = runCatching {
                val lines = controlAudit.exportLines()
                val file = File(cacheDir, "control-audit-${System.currentTimeMillis()}.txt")
                file.writeText(
                    buildString {
                        append("AirMirror 控制审计导出（已脱敏）\n")
                        lines.forEach { append(it).append('\n') }
                    },
                    Charsets.UTF_8,
                )
                file to lines.size
            }
            runOnUiThread {
                result.onSuccess { (file, count) ->
                    // UiConsistencyGuardTest：弹窗统一走 Material 品牌主题，不用平台 AlertDialog
                    UiKit.dialog(this)
                        .setTitle("控制审计已导出")
                        .setMessage("${file.absolutePath}\n共 $count 条，仅含会话标识、方向、事件类型与错误码。")
                        .setPositiveButton("知道了", null)
                        .show()
                }.onFailure {
                    showCornerHint("导出失败，请稍后重试")
                }
            }
        }
    }

    /** A2P 控制电脑：入口与状态都收在设置页，避免投屏画面被常驻按钮占位。 */
    private fun refreshA2pRows() {
        if (!::a2pStatusRow.isInitialized) return
        val coolingSeconds = if (a2pCooldown.isCoolingDown()) a2pCooldown.remainingSeconds() else 0
        a2pStatusRow.text = when {
            a2p.active -> "正在控制电脑；点击下方可立即停止"
            a2p.requestId.isNotEmpty() -> "等待电脑授权（30 秒内未确认将自动拒绝）"
            !isCasting -> "连接电脑画面后，可从这里请求控制"
            coolingSeconds > 0 -> "请求过于频繁；$coolingSeconds 秒后可再次请求"
            else -> "未控制；每次请求都需要电脑端确认"
        }
        val coolingBlocked = coolingSeconds > 0 && !a2p.active && a2p.requestId.isEmpty()
        a2pRequestRow.text = when {
            a2p.active || a2p.requestId.isNotEmpty() -> "停止控制电脑"
            coolingBlocked -> "冷却中（$coolingSeconds 秒）"
            else -> "请求控制电脑"
        }
        a2pRequestRow.isEnabled = !coolingBlocked
        a2pRequestRow.setTextColor(if (coolingBlocked) Theme.TEXT_SECONDARY else Theme.TEXT_PRIMARY)
        A11y.describe(a2pRequestRow, a2pRequestRow.text.toString())
        if (::a2pShowRow.isInitialized) {
            a2pShowRow.visibility = if (a2p.active) View.VISIBLE else View.GONE
            a2pShowRow.text = "重新显示控制工具栏"
            A11y.describe(a2pShowRow, "重新显示控制工具栏；控制连接保持不变")
        }
        refreshA2pDisplayRow()
        scheduleA2PCooldownTick()
    }

    /** 冷却只驱动一处 1 秒心跳；归零后 refreshA2pRows 不再续约。 */
    private fun scheduleA2PCooldownTick() {
        a2pHandler.removeCallbacks(a2pCooldownTicker)
        if (a2pCooldown.isCoolingDown()) {
            a2pHandler.postDelayed(a2pCooldownTicker, 1_000L)
        }
    }

    /** FR-16：文件开关与任务入口。能力位只在下次握手生效，运行期请求按落盘值实时判定。 */
    private fun refreshFileRows() {
        if (!::fileAccessRow.isInitialized) return
        val enabled = store.fileAccessEnabled()
        fileAccessRow.text = if (enabled) {
            "允许电脑访问本机文件：已开启\n共享目录为应用专属目录；重新连接电脑后入口才会出现"
        } else {
            "允许电脑访问本机文件：已关闭（默认）\n开启后电脑可浏览本机共享目录；与「控制」授权无关"
        }
        fileAccessRow.setTextColor(if (enabled) Theme.ACCENT else Theme.TEXT_SECONDARY)
        A11y.switchRow(fileAccessRow, enabled)

        val transfer = host.session?.fileTransfer
        val active = transfer?.tasksSnapshot()?.count {
            it.status == FileTransferSession.Status.WAITING || it.status == FileTransferSession.Status.RUNNING
        } ?: 0
        fileTaskRow.text = when {
            transfer == null -> "文件任务：未连接电脑，或电脑端未开启文件传输"
            !enabled -> "文件任务：已关闭文件访问 · 点击查看说明"
            active > 0 -> "文件任务：$active 个进行中 · 点击查看或取消"
            else -> "文件任务：暂无进行中任务 · 点击查看"
        }
        A11y.describe(fileTaskRow, fileTaskRow.text.toString())
    }

    private fun toggleFileAccess() {
        val enable = !store.fileAccessEnabled()
        store.saveFileAccessEnabled(enable)
        refreshSettings()
        Log.i(TAG, "file access -> $enable")
        showCornerHint(
            if (enable) "已允许文件访问；重新连接电脑后入口才会出现" else "已关闭文件访问；进行中的传输会立即失败",
        )
    }

    /** FR-17：文本与剪贴板开关。授权实时生效；关闭时立刻请对端清空已写入的剪贴板与会话缓存。 */
    private fun refreshTextRows() {
        if (!::textInputRow.isInitialized) return
        val textOn = store.textInputEnabled()
        textInputRow.text = if (textOn) {
            "发送文本输入：已开启\n入口只在控制电脑时出现；单次上限 ${TextClipboardCodec.MAX_TEXT_BYTES} 字节"
        } else {
            "发送文本输入：已关闭（默认）\n开启后才能把文本发给电脑；与「控制」授权无关"
        }
        textInputRow.setTextColor(if (textOn) Theme.ACCENT else Theme.TEXT_SECONDARY)
        A11y.describe(textInputRow, A11yCopy.textInputRow(textOn))
        A11y.switchRow(textInputRow, textOn)

        val clipOn = store.clipboardSyncEnabled()
        clipboardSyncRow.text = if (clipOn) {
            "发送剪贴板内容：已开启\n入口只在控制电脑时出现；只读本机剪贴板，不读电脑的"
        } else {
            "发送剪贴板内容：已关闭（默认）\n开启后才能把本机剪贴板发给电脑；与「控制」授权无关"
        }
        clipboardSyncRow.setTextColor(if (clipOn) Theme.ACCENT else Theme.TEXT_SECONDARY)
        A11y.describe(clipboardSyncRow, A11yCopy.clipboardSyncRow(clipOn))
        A11y.switchRow(clipboardSyncRow, clipOn)
    }

    /** 按钮反馈两行开关：默认全开；文案首行给状态，次行说明作用范围。 */
    private fun refreshButtonFeedbackRows() {
        if (!::hapticFeedbackRow.isInitialized) return
        val hapticOn = store.hapticFeedbackEnabled()
        hapticFeedbackRow.text = if (hapticOn) {
            "震动反馈：已开启（默认）\n快捷面板、底部工具栏与鼠标条按钮按下时轻震"
        } else {
            "震动反馈：已关闭\n按钮按下时不再震动，点击功能不受影响"
        }
        hapticFeedbackRow.setTextColor(if (hapticOn) Theme.ACCENT else Theme.TEXT_SECONDARY)
        A11y.describe(hapticFeedbackRow, A11yCopy.toggle("震动反馈", hapticOn))
        A11y.switchRow(hapticFeedbackRow, hapticOn)

        val soundOn = store.soundFeedbackEnabled()
        soundFeedbackRow.text = if (soundOn) {
            "音效反馈：已开启（默认）\n按钮按下时播放按键音"
        } else {
            "音效反馈：已关闭\n按钮按下时不再播放按键音，点击功能不受影响"
        }
        soundFeedbackRow.setTextColor(if (soundOn) Theme.ACCENT else Theme.TEXT_SECONDARY)
        A11y.describe(soundFeedbackRow, A11yCopy.toggle("音效反馈", soundOn))
        A11y.switchRow(soundFeedbackRow, soundOn)
    }

    private fun toggleHapticFeedback() {
        val enable = !store.hapticFeedbackEnabled()
        store.saveHapticFeedbackEnabled(enable)
        refreshSettings()
        Log.i(TAG, "haptic feedback -> $enable")
        showCornerHint(if (enable) "震动反馈已开启" else "震动反馈已关闭")
    }

    private fun toggleSoundFeedback() {
        val enable = !store.soundFeedbackEnabled()
        store.saveSoundFeedbackEnabled(enable)
        refreshSettings()
        Log.i(TAG, "sound feedback -> $enable")
        showCornerHint(if (enable) "音效反馈已开启" else "音效反馈已关闭")
    }

    private fun syncButtonFeedback() {
        if (!::controlOverlay.isInitialized) return
        controlOverlay.setButtonFeedback(
            hapticEnabled = store.hapticFeedbackEnabled(),
            soundEnabled = store.soundFeedbackEnabled(),
        )
    }

    private fun toggleTextInput() {
        val enable = !store.textInputEnabled()
        store.saveTextInputEnabled(enable)
        if (!enable) revokeTextClipboardOnPeer()
        refreshSettings()
        refreshControlOverlayAvailability()
        Log.i(TAG, "text input -> $enable")
        showCornerHint(if (enable) "已允许发送文本；控制电脑时入口才会出现" else "已关闭发送文本；后续发送立即拒绝")
    }

    private fun toggleClipboardSync() {
        val enable = !store.clipboardSyncEnabled()
        store.saveClipboardSyncEnabled(enable)
        if (!enable) revokeTextClipboardOnPeer()
        refreshSettings()
        refreshControlOverlayAvailability()
        Log.i(TAG, "clipboard sync -> $enable")
        showCornerHint(if (enable) "已允许发送剪贴板；控制电脑时入口才会出现" else "已关闭发送剪贴板；已写入电脑的内容会被清空")
    }

    /** 权限撤销：本地立即清缓存，同时请对端清空会话缓存与已写入的剪贴板。 */
    private fun revokeTextClipboardOnPeer() {
        val session = host.session ?: return
        val auditId = textSessionId.ifEmpty { controlToken() }
        runCatching { session.revokeTextClipboard() }
        // clear 的结果过去被默认空回调丢掉，审计里却照样记“已撤销”，与事实不符；
        // 这里把是否真的发出去写进同一条审计的 reason/errorCode。
        session.clearTextClipboard(auditId) { code ->
            auditControl(
                ControlAuditLog.Kind.PERMISSION_REVOKED,
                auditId,
                "a2p",
                if (code.isEmpty()) "cleared" else "clear_failed",
                code,
            )
        }
    }

    /** 浮层入口随授权/对端能力实时变化；未授权或对端不支持时按钮直接不出现。 */
    private fun refreshControlOverlayAvailability() {
        if (!::controlOverlay.isInitialized) return
        if (!a2p.active) return
        renderControlState(a2pControlState(ControlUiPhase.ACTIVE))
    }

    private fun openFileTasks() {
        val transfer = host.session?.fileTransfer
        if (transfer == null) {
            showCornerHint("未连接电脑，或电脑端未开启文件传输")
            return
        }
        if (!store.fileAccessEnabled()) {
            showCornerHint("先开启「允许电脑访问本机文件」")
            return
        }
        showFileTaskDialog(transfer)
    }

    /** 任务列表只显示文件名与可读原因，不显示共享目录的完整路径。 */
    private fun showFileTaskDialog(transfer: FileTransferSession) {
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(
                Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP),
                0,
                Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP),
                Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP),
            )
        }
        content.addView(TextView(this).apply {
            text = "共享目录：AirMirrorShare（应用专属；关闭文件访问后不再接受请求）"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
        }, matchWidth())
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        content.addView(list, matchWidth())

        val dialog = UiKit.dialog(this)
            .setTitle("文件任务")
            .setView(content)
            .setNegativeButton("关闭", null)
            .create()
        val handler = Handler(Looper.getMainLooper())
        lateinit var refresh: Runnable
        refresh = Runnable {
            if (!dialog.isShowing) return@Runnable
            renderFileTasks(transfer, list)
            handler.postDelayed(refresh, FILE_TASK_REFRESH_MS)
        }
        dialog.setOnShowListener {
            UiKit.styleDialogButtons(dialog)
            refresh.run()
        }
        dialog.setOnDismissListener { handler.removeCallbacks(refresh) }
        dialog.show()
        TvFocus.applyTree(content)
    }

    private fun renderFileTasks(transfer: FileTransferSession, list: LinearLayout) {
        list.removeAllViews()
        val tasks = transfer.tasksSnapshot()
        if (tasks.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "暂无文件任务"
                textSize = FocusPolicy.bodySp(isTv)
                setTextColor(Theme.TEXT_SECONDARY)
                setPadding(0, 0, 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP))
            }, matchWidth())
            return
        }
        for (task in tasks) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP))
            }
            val direction = if (task.direction == FileTransferSession.Direction.SEND) "发送" else "接收"
            val state = when (task.status) {
                FileTransferSession.Status.WAITING -> "等待电脑"
                FileTransferSession.Status.RUNNING -> "传输中"
                FileTransferSession.Status.COMPLETED -> "已完成"
                FileTransferSession.Status.FAILED -> "失败"
                FileTransferSession.Status.CANCELLED -> "已取消"
            }
            val error = if (task.errorCode.isEmpty()) "" else "（${task.errorText}）"
            row.addView(TextView(this).apply {
                text = "$direction ${task.name}\n${task.progressPercent}% $state$error"
                textSize = FocusPolicy.bodySp(isTv)
                setTextColor(Theme.TEXT_PRIMARY)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (task.status == FileTransferSession.Status.WAITING ||
                task.status == FileTransferSession.Status.RUNNING
            ) {
                row.addView(TextView(this).apply {
                    text = "取消"
                    textSize = FocusPolicy.bodySp(isTv)
                    setTextColor(Theme.DANGER)
                    UiKit.touchTarget(this)
                    setOnClickListener {
                        transfer.cancel(task.id)
                        renderFileTasks(transfer, list)
                    }
                }, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply {
                    marginStart = Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP)
                })
            }
            list.addView(row, matchWidth())
        }
    }

    /** 只有被控 PC 报告多于一台显示器时才显示入口，避免单屏环境出现假按钮。 */
    private fun refreshA2pDisplayRow() {
        if (!::a2pDisplayRow.isInitialized) return
        a2pDisplayRow.visibility = if (a2pDisplayCount > 1) View.VISIBLE else View.GONE
        if (a2pDisplayCount <= 1) return
        a2pDisplayRow.text = "被控显示器：${a2pDisplayCurrent + 1} / $a2pDisplayCount（点击切换）"
        A11y.describe(a2pDisplayRow, a2pDisplayRow.text.toString())
    }

    private fun chooseA2PDisplay() {
        if (a2pDisplayCount <= 1) return
        if (!a2p.active) {
            showCornerHint("获得控制权后才能切换显示器")
            return
        }
        val labels = (0 until a2pDisplayCount).map { index ->
            if (index == a2pDisplayCurrent) "显示器 ${index + 1}（当前）" else "显示器 ${index + 1}"
        }.toTypedArray()
        UiKit.dialog(this)
            .setTitle("切换被控电脑显示器")
            .setItems(labels) { _, which -> switchA2PDisplay(which) }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun switchA2PDisplay(index: Int) {
        if (!a2p.active || index == a2pDisplayCurrent) return
        val packet = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_DISPLAY_SWITCH,
            direction = ControlPacketCodec.Direction.A2P,
            requestId = a2p.requestId,
            index = index,
        )
        val sent = runCatching { host.session?.sendA2PControl(packet.encode()) ?: false }.getOrDefault(false)
        if (!sent) {
            showCornerHint("切换请求未发出")
            return
        }
        // 切换期间丢弃在途手势：旧内容矩形的坐标不能落到新显示器。
        a2pRecognizer.reset()
        a2pDisplayCurrent = index
        refreshA2pDisplayRow()
        showCornerHint("正在切换到显示器 ${index + 1}")
    }

    private fun toggleA2PControl() {
        if (a2p.active || a2p.requestId.isNotEmpty()) {
            stopA2P("user")
            return
        }
        if (a2pCooldown.isCoolingDown()) {
            showCornerHint("请求过于频繁，${a2pCooldown.remainingSeconds()} 秒后可重试")
            refreshA2pRows()
            return
        }
        if (!isCasting) {
            showCornerHint("先连接电脑画面，再请求控制")
            return
        }
        // 双向互斥：电脑正在控制本机时不允许反向占用同一会话。
        if (P2AControlInbox.activeRequestId.isNotBlank()) {
            showCornerHint("电脑正在控制本机，不能反向控制")
            return
        }
        val session = host.session
        if (session == null) {
            showCornerHint("会话尚未就绪")
            return
        }
        val requestId = controlToken()
        val nonce = controlToken()
        val packet = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_REQUEST,
            direction = ControlPacketCodec.Direction.A2P,
            role = ControlPacketCodec.Role.CONTROLLER,
            from = receiverName().take(12),
            sid = requestId,
            requestId = requestId,
            nonce = nonce,
            controllerType = if (isTv) {
                ControlPacketCodec.ControllerType.TV
            } else {
                ControlPacketCodec.ControllerType.PHONE
            },
        )
        val sent = runCatching { session.sendA2PControl(packet.encode()) }.getOrDefault(false)
        if (!sent) {
            showCornerHint("控制请求未发出，请确认电脑仍在线")
            return
        }
        a2p.begin(requestId, nonce)
        auditControl(ControlAuditLog.Kind.REQUEST, requestId, "a2p")
        renderControlState(a2pControlState(ControlUiPhase.REQUESTED))
        showCornerHint("已请求控制电脑")
        refreshSettings()
    }

    private fun onA2PResult(packet: ControlPacketCodec.Packet) {
        // 旧会话迟到的结果不能改当前状态：重连后必须重新请求。
        if (!a2p.accept(packet.requestId)) return
        if (packet.allow == true) {
            a2pCooldown.recordAllowed()
            a2p.activate(packet.requestId)
            auditControl(ControlAuditLog.Kind.GRANT, packet.requestId, "a2p")
            installA2PTouch()
            renderControlState(a2pControlState(ControlUiPhase.ACTIVE))
            showCornerHint("已获得控制权")
        } else {
            auditControl(ControlAuditLog.Kind.DENY, packet.requestId, "a2p", packet.reason)
            a2p.reset()
            hideControlOverlay()
            if (packet.reason.startsWith(ControlCooldown.RATE_LIMITED_PREFIX)) {
                val retryMs = ControlCooldown.parseRetryAfterMs(packet.reason) ?: 60_000L
                a2pCooldown.recordRateLimited(retryMs)
                showCornerHint("请求过于频繁，${a2pCooldown.remainingSeconds()} 秒后可重试")
            } else {
                a2pCooldown.recordDenied()
                showCornerHint(if (packet.reason == "timeout") "电脑未确认，已自动拒绝" else "电脑拒绝了控制请求")
            }
        }
        refreshSettings()
    }

    /**
     * A2P 浮层状态：文本/剪贴板入口只在「本机已授权 + 对端声明支持」时才置 true，
     * 未授权或对端不支持时浮层不给可点击入口，改由设置页说明原因。
     */
    private fun a2pControlState(phase: ControlUiPhase, reason: String? = null): ControlUiState {
        val session = host.session
        val active = phase == ControlUiPhase.ACTIVE
        return ControlUiState(
            phase = phase,
            deviceName = controlDeviceName,
            direction = ControlDirection.PHONE_TO_PC,
            reason = reason,
            textEntryAvailable = active && session?.canSendText() == true,
            clipboardSendAvailable = active && session?.canSendClipboard() == true,
        )
    }

    private fun stopA2P(reason: String) {
        val requestId = a2p.requestId
        if (requestId.isNotEmpty()) {
            auditControl(ControlAuditLog.Kind.STOP, requestId, "a2p", reason)
            runCatching {
                ControlPacketCodec.Packet(
                    op = ControlPacketCodec.OP_STOP,
                    direction = ControlPacketCodec.Direction.A2P,
                    requestId = requestId,
                    reason = reason,
                ).encode()
            }.onSuccess { host.session?.sendA2PControl(it) }
        }
        endA2PLocal(reason)
    }

    /** 本地收口：先撤触摸与浮层，再刷状态；远端停止与主动停止共用。 */
    private fun endA2PLocal(reason: String) {
        // 先释放虚拟鼠标按键再 reset，避免 PC 端停在“右键按下”状态。
        setVirtualMouse(false, announce = false)
        a2p.reset()
        a2pDisplayCount = 1
        a2pDisplayCurrent = 0
        a2pRecognizer.reset()
        if (::virtualMouseCursor.isInitialized) virtualMouseCursor.hide()
        removeA2PTouch()
        // T08577：控制结束即收口文本会话。
        // 顺序很重要：先作废还在排队的文本/剪贴板帧（避免“停止控制”之后内容仍被发出），
        // 再投递 clear（clear 走非守卫路径，一定会发出去做清理），最后清本地登记与缓存。
        val session = host.session
        session?.endTextSending()
        session?.clearTextClipboard(textAuditSession())
        session?.revokeTextClipboard()
        textSessionId = ""
        pendingTextResults.clear()
        hideControlOverlay()
        refreshSettings()
        showCornerHint(if (reason == "user") "已停止控制电脑" else "控制已停止")
    }

    // ───────────────────────── T08577 / FR-17 文本与剪贴板发送 ─────────────────────────

    /** 审计用的会话标识：只在真正用到时生成，只进元数据列。 */
    private fun textAuditSession(): String {
        if (textSessionId.isEmpty()) textSessionId = controlToken()
        return textSessionId
    }

    /** 错误提示统一走 [ControlErrorCatalog] 的「原因 + 主操作」两段，不把 wire 码甩给用户。 */
    private fun errorHint(code: String): String {
        val copy = ControlErrorCatalog.copyOf(code)
        return "${copy.reason}；${copy.action}"
    }

    /** 入口不可用时的说明：区分「本机没授权」与「对端不支持」，两者都不给可点击入口。 */
    private fun textEntryBlockedHint(): String {
        val session = host.session
        return when {
            session == null -> errorHint(ControlErrorCode.SESSION_ENDED.wire)
            !store.textInputEnabled() -> ControlUiCopy.textEntryHiddenReason(authorized = false, peerSupported = true)
            !session.peerTextInputSupported -> ControlUiCopy.textEntryHiddenReason(authorized = true, peerSupported = false)
            else -> errorHint(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire)
        }
    }

    private fun clipboardEntryBlockedHint(): String {
        val session = host.session
        return when {
            session == null -> errorHint(ControlErrorCode.SESSION_ENDED.wire)
            !store.clipboardSyncEnabled() -> ControlUiCopy.clipboardEntryHiddenReason(authorized = false, peerSupported = true)
            !session.peerClipboardSyncSupported -> ControlUiCopy.clipboardEntryHiddenReason(authorized = true, peerSupported = false)
            else -> errorHint(ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire)
        }
    }

    private fun openTextInputDialog() {
        if (host.session?.canSendText() != true) {
            showCornerHint(textEntryBlockedHint())
            return
        }
        val input = EditText(this).apply {
            hint = "输入要发送到电脑的文本"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            maxLines = 4
            isSingleLine = false
        }
        UiKit.dialog(this)
            .setTitle("发送文本到电脑")
            .setView(input)
            .setNegativeButton("取消", null)
            .setPositiveButton("发送") { _, _ -> sendTextToPeer(input.text?.toString().orEmpty()) }
            .show()
    }

    /** 发送文本；内容只走协议帧，绝不进日志、审计或诊断导出。 */
    private fun sendTextToPeer(text: String) {
        val session = host.session
        if (session == null) {
            showCornerHint(errorHint(ControlErrorCode.SESSION_ENDED.wire))
            return
        }
        if (text.isEmpty()) {
            showCornerHint("没有可发送的文本")
            return
        }
        val id = controlToken()
        val length = text.toByteArray(Charsets.UTF_8).size
        val reason = if (length > 0) "len$length" else ""
        // 先登记再发：对端回帧可能在成功回调落地之前就到，晚登记会让结果帧被当成陌生 id 丢掉。
        // 结果回调已由 ReceiverSession 统一 post 回主线程，这里不再套 runOnUiThread。
        pendingTextResults[id] = ControlAuditLog.Kind.TEXT_SENT
        session.sendTextInput(id, text) { code ->
            if (code.isNotEmpty()) {
                // 未授权 / 对端不支持 / 超长 / 发送失败都在本地直接拒绝，一帧都没发出去。
                pendingTextResults.remove(id)
                auditControl(ControlAuditLog.Kind.TEXT_REJECTED, id, "a2p", reason, code)
                showCornerHint(errorHint(code))
            } else if (!a2p.active) {
                // 停止控制之后才落地的“成功”：不再提示、不再记账，只撤掉登记。
                pendingTextResults.remove(id)
            } else {
                // 本地先把“已发出”记下来：对端不回复时，审计里仍有这次发送，不会整段消失。
                auditControl(ControlAuditLog.Kind.TEXT_SENT, id, "a2p", reason)
                showCornerHint(ControlUiCopy.textSentAnnouncement())
            }
        }
    }

    /** 只读本机自己的剪贴板；从不读取被控端的剪贴板或窗口内容。 */
    private fun sendClipboardToPeer() {
        val session = host.session
        if (session == null) {
            showCornerHint(errorHint(ControlErrorCode.SESSION_ENDED.wire))
            return
        }
        if (!session.canSendClipboard()) {
            showCornerHint(clipboardEntryBlockedHint())
            return
        }
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = runCatching {
            val clip = manager?.primaryClip ?: return@runCatching ""
            (0 until clip.itemCount)
                .asSequence()
                .mapNotNull { clip.getItemAt(it)?.coerceToText(this)?.toString() }
                .firstOrNull { it.isNotEmpty() }
                .orEmpty()
        }.getOrDefault("")
        if (text.isEmpty()) {
            showCornerHint("本机剪贴板没有可发送的文本")
            return
        }
        val id = controlToken()
        val length = text.toByteArray(Charsets.UTF_8).size
        val reason = if (length > 0) "len$length" else ""
        pendingTextResults[id] = ControlAuditLog.Kind.CLIPBOARD_SENT
        session.sendClipboardContent(id, text) { code ->
            if (code.isNotEmpty()) {
                pendingTextResults.remove(id)
                auditControl(ControlAuditLog.Kind.CLIPBOARD_REJECTED, id, "a2p", reason, code)
                showCornerHint(errorHint(code))
            } else if (!a2p.active) {
                pendingTextResults.remove(id)
            } else {
                auditControl(ControlAuditLog.Kind.CLIPBOARD_SENT, id, "a2p", reason)
                showCornerHint(ControlUiCopy.clipboardSentAnnouncement())
            }
        }
    }

    /** 对端结果帧：只写事件类型、长度与结果码，不带任何正文。 */
    private fun onTextClipboardResult(id: String, ok: Boolean, code: String, length: Int) {
        // 先按登记的类型判，再移除：id 不存在说明这一帧不在我们的待确认窗口里（已结束控制或重复回帧）。
        val sent = pendingTextResults.remove(id) ?: return
        val isClipboard = sent == ControlAuditLog.Kind.CLIPBOARD_SENT
        val kind = when {
            isClipboard && ok -> ControlAuditLog.Kind.CLIPBOARD_ACCEPTED
            isClipboard -> ControlAuditLog.Kind.CLIPBOARD_REJECTED
            ok -> ControlAuditLog.Kind.TEXT_ACCEPTED
            else -> ControlAuditLog.Kind.TEXT_REJECTED
        }
        auditControl(kind, id, "a2p", if (length > 0) "len$length" else "", code)
        showCornerHint(if (ok) "电脑已接收" else errorHint(code))
    }

    /** 把会话的审计与结果回调接到本页面：只写元数据，不写正文或剪贴板内容。 */
    private fun wireTextClipboard(session: ReceiverSession?) {
        if (session == null) return
        session.textClipboardAudit = { kind, _, reason, code ->
            auditControl(kind, textAuditSession(), "a2p", reason, code)
        }
        session.textClipboardListener = ReceiverSession.TextClipboardListener { id, ok, code, length ->
            runOnUiThread { onTextClipboardResult(id, ok, code, length) }
        }
    }

    private fun installA2PTouch() {
        a2pRecognizer.reset()
        setVirtualMouse(false, announce = false)
        // longPressCatcher 是全屏覆盖层：控制中由手势接管，退出后置空恢复长按设置。
        longPressCatcher.setOnTouchListener { _, event -> handleA2PTouch(event) }
    }

    private fun removeA2PTouch() {
        a2pHandler.removeCallbacks(a2pLongPress)
        if (::longPressCatcher.isInitialized) longPressCatcher.setOnTouchListener(null)
    }

    /**
     * T08614：虚拟鼠标开关。只切换本机输入模式，授权/requestId 不受影响；
     * 关闭时补一个释放事件，避免 PC 端右键卡住。
     */
    private fun setVirtualMouse(enabled: Boolean, announce: Boolean = true) {
        if (!::controlOverlay.isInitialized) return
        if (!enabled) {
            if (virtualMouse.enabled) {
                sendA2PEvents(virtualMouse.setEnabled(false, SystemClock.uptimeMillis()))
            }
            a2pHandler.removeCallbacks(a2pLongPress)
            if (::virtualMouseCursor.isInitialized) virtualMouseCursor.hide()
            controlOverlay.setVirtualMouseState(false, false)
            if (announce) A11y.announce(controlOverlay, ControlUiCopy.virtualMouseAnnouncement(false))
            return
        }
        if (!a2p.active) {
            showCornerHint("先获得控制权，再开启虚拟鼠标")
            controlOverlay.setVirtualMouseState(false, false)
            return
        }
        a2pHandler.removeCallbacks(a2pLongPress)
        a2pRecognizer.reset()
        sendA2PEvents(virtualMouse.setEnabled(true, SystemClock.uptimeMillis()))
        controlOverlay.setVirtualMouseState(true, false)
        syncVirtualMouseCursor()
        showCornerHint(ControlUiCopy.virtualMouseHint())
        if (announce) A11y.announce(controlOverlay, ControlUiCopy.virtualMouseAnnouncement(true))
    }

    private fun setVirtualMouseFine(fine: Boolean) {
        if (!virtualMouse.enabled) return
        virtualMouse.setFine(fine)
        controlOverlay.setVirtualMouseState(true, fine)
        showCornerHint(if (fine) "精细模式：指针移动更慢" else "标准灵敏度")
    }

    /** 三键鼠标条首次触摸时自动拉起虚拟鼠标，保证画面里有可见指针，且无需用户先找底栏开关。 */
    private fun ensureVirtualMouseForMouseBar(): Boolean {
        if (!a2p.active) return false
        if (virtualMouse.enabled) return true
        a2pHandler.removeCallbacks(a2pLongPress)
        a2pRecognizer.reset()
        sendA2PEvents(virtualMouse.setEnabled(true, SystemClock.uptimeMillis()))
        controlOverlay.setVirtualMouseState(true, false)
        syncVirtualMouseCursor()
        return virtualMouse.enabled
    }

    private fun sendMouseBarDown(button: ControlGestureRecognizer.Button) {
        if (!ensureVirtualMouseForMouseBar()) return
        sendA2PEvents(virtualMouse.beginButton(button, SystemClock.uptimeMillis()))
        syncVirtualMouseCursor(flashLeft = button == ControlGestureRecognizer.Button.LEFT)
    }

    private fun sendMouseBarMove(button: ControlGestureRecognizer.Button, dxPx: Float, dyPx: Float) {
        if (!virtualMouse.enabled || !::surfaceView.isInitialized) return
        val width = surfaceView.width
        val height = surfaceView.height
        if (width <= 0 || height <= 0) return
        sendA2PEvents(virtualMouse.moveButton(button, dxPx, dyPx, width, height, SystemClock.uptimeMillis()))
        syncVirtualMouseCursor()
    }

    private fun sendMouseBarUp(button: ControlGestureRecognizer.Button, cancelled: Boolean) {
        if (!virtualMouse.enabled) return
        sendA2PEvents(virtualMouse.endButton(button, SystemClock.uptimeMillis(), cancelled))
        syncVirtualMouseCursor()
    }

    private fun sendMouseBarWheel(notches: Int) {
        if (!ensureVirtualMouseForMouseBar()) return
        sendA2PEvents(virtualMouse.wheel(notches, SystemClock.uptimeMillis()))
        syncVirtualMouseCursor()
    }

    /** CrossDesk 快捷操作：直接发协议白名单组合键，PC 端按控制状态机授权后注入。 */
    private fun sendA2PShortcut(combo: String) {
        if (!a2p.active || combo !in ControlPacketCodec.KEY_SHORTCUTS) return
        val session = host.session ?: return
        val seq = a2p.nextSeq(a2p.requestId) ?: return
        val packet = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_INPUT,
            direction = ControlPacketCodec.Direction.A2P,
            requestId = a2p.requestId,
            seq = seq,
            kind = ControlPacketCodec.InputKind.KEY,
            action = ControlPacketCodec.InputAction.DOWN,
            btn = combo,
            t = SystemClock.uptimeMillis() and 0xFFFF_FFFFL,
        )
        runCatching { session.sendA2PControl(packet.encode()) }
        showCornerHint("已发送：${ShortcutCatalog.titleOf(combo)}")
    }

    /** 画面在 root 坐标系里的实际可视矩形；TV 旋转 90° 后取变换后的四个角边界。 */
    private fun surfaceVisualRect(): RectF {
        val left = surfaceView.left.toFloat()
        val top = surfaceView.top.toFloat()
        val w = surfaceView.width.toFloat()
        val h = surfaceView.height.toFloat()
        if (w <= 0f || h <= 0f) return RectF(left, top, left + w, top + h)
        val matrix = surfaceView.matrix
        val points = floatArrayOf(0f, 0f, w, 0f, 0f, h, w, h)
        matrix.mapPoints(points)
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = -Float.MAX_VALUE
        var maxY = -Float.MAX_VALUE
        for (i in points.indices step 2) {
            val x = left + points[i]
            val y = top + points[i + 1]
            minX = minOf(minX, x)
            minY = minOf(minY, y)
            maxX = maxOf(maxX, x)
            maxY = maxOf(maxY, y)
        }
        return RectF(minX, minY, maxX, maxY)
    }

    /** 把 root 坐标反变换到 SurfaceView 自身坐标，旋转后触摸归一化仍对应原始画面。 */
    private fun surfaceLocalPoint(rootX: Float, rootY: Float): PointF {
        val points = floatArrayOf(rootX - surfaceView.left, rootY - surfaceView.top)
        if (surfaceView.rotation != 0f) {
            val inverse = Matrix()
            if (surfaceView.matrix.invert(inverse)) inverse.mapPoints(points)
        }
        return PointF(points[0], points[1])
    }

    private fun syncVirtualMouseCursor(flashLeft: Boolean = false) {
        if (!::virtualMouseCursor.isInitialized || !::surfaceView.isInitialized) return
        if (!virtualMouse.enabled) {
            virtualMouseCursor.hide()
            return
        }
        val visual = surfaceVisualRect()
        virtualMouseCursor.setSurface(
            Math.round(visual.left),
            Math.round(visual.top),
            Math.round(visual.width()),
            Math.round(visual.height()),
            isTvTurned(),
        )
        virtualMouseCursor.showAt(virtualMouse.x, virtualMouse.y)
        virtualMouseCursor.setPressed(virtualMouse.press)
        if (flashLeft) virtualMouseCursor.flashLeft()
    }

    private fun handleA2PTouch(event: MotionEvent): Boolean {
        if (!a2p.active) return false
        if (virtualMouse.enabled) return handleA2PVirtualTouch(event)
        val width = surfaceView.width
        val height = surfaceView.height
        if (width <= 0 || height <= 0) return true
        val action = when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> ControlGestureRecognizer.Action.DOWN
            MotionEvent.ACTION_MOVE -> ControlGestureRecognizer.Action.MOVE
            MotionEvent.ACTION_UP -> ControlGestureRecognizer.Action.UP
            MotionEvent.ACTION_CANCEL -> ControlGestureRecognizer.Action.CANCEL
            MotionEvent.ACTION_POINTER_DOWN -> ControlGestureRecognizer.Action.POINTER_DOWN
            MotionEvent.ACTION_POINTER_UP -> ControlGestureRecognizer.Action.POINTER_UP
            else -> return true
        }
        val down = surfaceLocalPoint(
            event.x + longPressCatcher.left,
            event.y + longPressCatcher.top,
        )
        val downInside = down.x in 0f..width.toFloat() && down.y in 0f..height.toFloat()
        if (action == ControlGestureRecognizer.Action.DOWN) {
            if (!downInside) {
                showCornerHint("点在画面内容区才能控制")
                return true
            }
            a2pHandler.postDelayed(a2pLongPress, 520)
        }
        if (action == ControlGestureRecognizer.Action.UP ||
            action == ControlGestureRecognizer.Action.CANCEL ||
            action == ControlGestureRecognizer.Action.POINTER_DOWN
        ) {
            a2pHandler.removeCallbacks(a2pLongPress)
        }
        // SurfaceView 已按内容矩形摆放，触摸点反变换回它自身坐标后除以宽高即为 0..1 归一化坐标。
        val pointers = (0 until event.pointerCount).map { index ->
            val local = surfaceLocalPoint(
                event.getX(index) + longPressCatcher.left,
                event.getY(index) + longPressCatcher.top,
            )
            val nx = (local.x / width).coerceIn(0f, 1f)
            val ny = (local.y / height).coerceIn(0f, 1f)
            ControlGestureRecognizer.Pointer(event.getPointerId(index), nx, ny)
        }
        val output = a2pRecognizer.onFrame(
            ControlGestureRecognizer.TouchFrame(
                action = action,
                pointers = pointers,
                timeMs = SystemClock.uptimeMillis(),
                rotation = display?.rotation ?: 0,
            ),
        )
        sendA2PEvents(output.events)
        return true
    }

    /**
     * 虚拟鼠标触摸：单指相对移动指针，双指交给控制器做滚动。
     * 这里不再转成绝对坐标，避免手指落点直接跳光标。
     *
     * 触摸板模式：整个页面都是有效拖动区，不校验落点是否在被控画面矩形内。
     * 竖屏时画面上下有大片留白，用户可以在空白处拖动而不遮挡画面；指针按相对位移
     * 移动，落点本身不会触发 PC 光标跳变，所以无需“点对点”点到画面里的目标。
     */
    private fun handleA2PVirtualTouch(event: MotionEvent): Boolean {
        val width = surfaceView.width
        val height = surfaceView.height
        if (width <= 0 || height <= 0) return true
        val action = event.actionMasked
        val pointers = (0 until event.pointerCount).map { index ->
            val local = surfaceLocalPoint(
                event.getX(index) + longPressCatcher.left,
                event.getY(index) + longPressCatcher.top,
            )
            ControlGestureRecognizer.Pointer(event.getPointerId(index), local.x, local.y)
        }
        val time = SystemClock.uptimeMillis()
        val events = when (action) {
            MotionEvent.ACTION_DOWN -> {
                virtualMouse.onDown(pointers.first().x, pointers.first().y, time)
                a2pHandler.postDelayed(a2pLongPress, 520)
                emptyList()
            }
            MotionEvent.ACTION_MOVE -> virtualMouse.onMove(pointers, width, height, time)
            MotionEvent.ACTION_POINTER_DOWN -> {
                a2pHandler.removeCallbacks(a2pLongPress)
                virtualMouse.onMove(pointers, width, height, time)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                a2pHandler.removeCallbacks(a2pLongPress)
                virtualMouse.onPointerUp(time)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                a2pHandler.removeCallbacks(a2pLongPress)
                if (action == MotionEvent.ACTION_CANCEL) virtualMouse.onCancel(time) else virtualMouse.onUp(time)
            }
            else -> return true
        }
        sendA2PEvents(events)
        // 左键单击的两个事件在 onUp 里一起产生，控制器的按下态已清空；这里单独闪一下色环。
        val leftClick = events.any {
            it.kind == ControlGestureRecognizer.Kind.TAP &&
                it.action == ControlGestureRecognizer.Action.DOWN &&
                it.button == ControlGestureRecognizer.Button.LEFT
        }
        syncVirtualMouseCursor(flashLeft = leftClick)
        return true
    }

    private fun sendA2PEvents(events: List<ControlGestureRecognizer.GestureEvent>) {
        if (events.isEmpty()) return
        val session = host.session ?: return
        for (event in events) {
            val kind = when (event.kind) {
                ControlGestureRecognizer.Kind.TAP -> ControlPacketCodec.InputKind.TAP
                ControlGestureRecognizer.Kind.DRAG -> ControlPacketCodec.InputKind.DRAG
                ControlGestureRecognizer.Kind.LONG -> ControlPacketCodec.InputKind.LONG
                ControlGestureRecognizer.Kind.SCROLL -> ControlPacketCodec.InputKind.SCROLL
                ControlGestureRecognizer.Kind.ZOOM -> ControlPacketCodec.InputKind.ZOOM
            }
            val action = when (event.action) {
                ControlGestureRecognizer.Action.DOWN -> ControlPacketCodec.InputAction.DOWN
                ControlGestureRecognizer.Action.MOVE -> ControlPacketCodec.InputAction.MOVE
                ControlGestureRecognizer.Action.UP -> ControlPacketCodec.InputAction.UP
                ControlGestureRecognizer.Action.CANCEL -> ControlPacketCodec.InputAction.CANCEL
                else -> continue
            }
            // 断线后 nextSeq 返回 null：旧触摸事件拿不到序号，不会补发到新会话。
            val seq = a2p.nextSeq(a2p.requestId) ?: continue
            val packet = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_INPUT,
                direction = ControlPacketCodec.Direction.A2P,
                requestId = a2p.requestId,
                seq = seq,
                kind = kind,
                action = action,
                x = if (kind == ControlPacketCodec.InputKind.ZOOM) null else event.x?.toDouble(),
                y = if (kind == ControlPacketCodec.InputKind.ZOOM) null else event.y?.toDouble(),
                btn = event.button?.wire.orEmpty(),
                // 滚动/缩放帧协议要求 dy 必填：起止帧补 0，只有位移帧带实际格数。
                dy = if (kind == ControlPacketCodec.InputKind.SCROLL ||
                    kind == ControlPacketCodec.InputKind.ZOOM
                ) {
                    event.dy ?: 0
                } else {
                    null
                },
                t = event.timeMs and 0xFFFF_FFFFL,
            )
            runCatching { session.sendA2PControl(packet.encode()) }
        }
    }

    /** 协议要求 16..64 字节且只含 [A-Za-z0-9_-]，UUID 去横线截 24 位正好落在区间内。 */
    private fun controlToken(): String = UUID.randomUUID().toString().replace("-", "").take(24)

    private fun refreshSettings() {
        refreshModeRows()
        refreshToggleRows()
        refreshSignalingRow()
        refreshQualityRows()
        refreshAccessRows()
        refreshPinRow()
        refreshTrustRows()
        refreshP2aRows()
        refreshA2pRows()
        refreshFileRows()
        refreshTextRows()
        refreshButtonFeedbackRows()
        refreshPlainLegacyRow()
        refreshMaintenanceRows()
        refreshSettingsCards()
        // 画质档位行是探完能力后动态 addView 的，刷新时再扫一次树；不抢当前焦点
        val roots = listOf(settingsPanel) + sheetContents.values
        for (root in roots) {
            // Sheet 内整行控件按 1.04 放大时首字会被自身裁剪；分组面板用描边焦点即可。
            TvFocus.applyTree(root, requestInitialFocus = false, focusScale = root === settingsPanel)
            // T06103：长设置页的行序按实际可见控件重串，避免 D-pad 几何搜索跳到隐藏行/跨组乱跳
            TvFocus.chainVisible(root)
            // T08600：把「文字被裁」从肉眼判断变成日志——布局完成后再扫。
            root.post { logClippedSettingsRows(root) }
        }
        if (::settingsOverlay.isInitialized) bindTvFirstTapClicks(settingsOverlay)
        syncButtonFeedback()
    }

    private fun refreshSettingsCards() {
        if (settingsCards.isEmpty()) return
        val orientationText = when (orientationOverride) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE -> "手动横屏"
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT -> "手动竖屏"
            else -> if (followRotation) "跟随旋转" else "固定方向"
        }
        settingsCards["screen"]?.text =
            "画面\n${displayMode.label} · $orientationText · ${localCeiling?.label ?: "画质探测中"}"
        settingsCards["access"]?.text =
            "连接与授权\n${store.accessMode().label} · ${if (store.pinState().isNotEmpty()) "PIN 已设置" else "PIN 未设置"}"
        settingsCards["remote"]?.text =
            "远程控制\nP2A ${if (store.controlEnabled()) "开" else "关"} · A2P ${if (a2p.active) "控制中" else "未连接"} · 文本${if (store.textInputEnabled()) "开" else "关"}/剪贴板${if (store.clipboardSyncEnabled()) "开" else "关"}"
        settingsCards["files"]?.text =
            "文件与隐私\n文件访问${if (store.fileAccessEnabled()) "开" else "关"} · 诊断与清理"
    }

    /**
     * T08600 取证：扫描设置页所有可见文本行，末尾出现省略或实测行宽超出可用宽度就记 W 级日志。
     * 复现「请字被截断」这类问题时，logcat 里能直接看到控件文本与实测宽度，不必再靠截图比对。
     */
    private fun logClippedSettingsRows(root: View = settingsPanel) {
        if (!root.isShown && root.visibility != View.VISIBLE) return
        val hits = ArrayList<String>()
        collectClippedRows(root, hits)
        if (hits.isEmpty()) Log.i(TAG, "settings text fit ok") else hits.forEach { Log.w(TAG, "settings text clipped: $it") }
    }

    private fun collectClippedRows(view: View, hits: MutableList<String>) {
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collectClippedRows(view.getChildAt(i), hits)
            return
        }
        val text = view as? TextView ?: return
        if (text.visibility != View.VISIBLE || text.text.isEmpty()) return
        val layout = text.layout ?: return
        val last = layout.lineCount - 1
        if (last < 0) return
        val available = text.width - text.paddingLeft - text.paddingRight
        val ellipsized = (0..last).any { layout.getEllipsisCount(it) > 0 }
        val overflow = layout.getLineWidth(last) > available + 1f
        if (ellipsized || overflow) {
            hits += "\"${text.text.toString().take(24)}\" lines=${last + 1} " +
                "w=${layout.getLineWidth(last).toInt()} avail=$available"
        }
    }

    /** 显示模式：选中项用实心点与强调色，同时把无障碍选中态切过去。 */
    private fun refreshModeRows() {
        for ((mode, row) in modeRows) {
            row.text = "${if (mode == displayMode) "●" else "○"} ${mode.label}\n${mode.hint}"
            row.setTextColor(if (mode == displayMode) Theme.ACCENT else Theme.TEXT_SECONDARY)
            A11y.describe(row, A11yCopy.mode(mode.label, mode.hint, mode == displayMode))
            A11y.switchRow(row, mode == displayMode)
        }
    }

    /** T06113：三档访问模式；选中态与读屏开关状态共用同一个落盘值。 */
    private fun refreshAccessRows() {
        val current = store.accessMode()
        for ((mode, row) in accessModeRows) {
            row.text = "${if (mode == current) "●" else "○"} ${mode.label}\n${mode.hint}"
            row.setTextColor(if (mode == current) Theme.ACCENT else Theme.TEXT_SECONDARY)
            A11y.describe(row, A11yCopy.accessMode(mode.label, mode.hint, mode == current))
            A11y.switchRow(row, mode == current)
        }
    }

    private fun chooseAccessMode(mode: AccessMode) {
        val current = store.accessMode()
        if (mode == current) {
            showCornerHint("当前访问模式：${mode.label}")
            return
        }
        store.saveAccessMode(mode)
        refreshSettings()
        refreshWaitingPage()
        Log.i(TAG, "access mode -> ${mode.name}")
        showCornerHint("访问模式已切换为${mode.label}")
    }

    /** T06828：开启态要把代价写在脸上——这条链路一旦放开，画面和投屏码都不再加密。 */
    private fun refreshPlainLegacyRow() {
        if (!::plainLegacyRow.isInitialized) return
        val on = store.plainLegacyEnabled()
        plainLegacyRow.text = if (on) {
            "兼容老发送端（不加密）：已开启\n该模式下画面与投屏码都是明文，建议只在临时排障时开着"
        } else {
            "兼容老发送端（不加密）：已关闭（默认）\n未交换加密公钥的旧版本发送端会被拒绝，升级后即可投屏"
        }
        plainLegacyRow.setTextColor(if (on) Theme.ACCENT else Theme.TEXT_SECONDARY)
        A11y.describe(plainLegacyRow, plainLegacyRow.text.toString())
        A11y.switchRow(plainLegacyRow, on)
    }

    private fun currentP2APermissionState() = P2APermissionWizard.state(this, store.controlEnabled())

    /** AC-14：API 24+、总开关、无障碍三态在设置页同一处展示；不满足时入口保持灰色。 */
    private fun refreshP2aRows() {
        if (!::p2aControlRow.isInitialized) return
        val state = currentP2APermissionState()
        p2aStatusLine.text = state.statusText
        p2aStatusLine.setTextColor(if (state.canControl) Theme.ACCENT else Theme.TEXT_SECONDARY)

        p2aControlRow.isEnabled = state.apiSupported
        p2aControlRow.text = when {
            !state.apiSupported -> "允许被控制：系统不支持（API ${state.api}）"
            state.controlEnabled -> "允许被控制：已开启"
            else -> "允许被控制：已关闭（默认）"
        }
        p2aControlRow.setTextColor(
            when {
                !state.apiSupported -> Theme.TEXT_SECONDARY
                state.controlEnabled -> Theme.TEXT_PRIMARY
                else -> Theme.TEXT_SECONDARY
            },
        )
        A11y.describe(p2aControlRow, "${state.statusText} ${p2aControlRow.text}")
        A11y.switchRow(p2aControlRow, state.controlEnabled)

        p2aAccessibilityRow.isEnabled = state.apiSupported
        p2aAccessibilityRow.text = when {
            !state.apiSupported -> "无障碍手势注入：系统不支持"
            state.accessibilityEnabled -> "无障碍手势注入：已开启"
            else -> "无障碍手势注入：未开启 · 点击去设置"
        }
        p2aAccessibilityRow.setTextColor(
            when {
                !state.apiSupported -> Theme.TEXT_SECONDARY
                state.accessibilityEnabled -> Theme.TEXT_PRIMARY
                else -> Theme.ACCENT
            },
        )
        A11y.describe(p2aAccessibilityRow, "${state.statusText} ${p2aAccessibilityRow.text}")
        A11y.switchRow(p2aAccessibilityRow, state.accessibilityEnabled)
    }

    private fun openAccessibilitySettings() {
        try {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            showCornerHint("请开启 AirMirror 控制服务")
        } catch (e: Exception) {
            Log.w(TAG, "open accessibility settings failed: ${e.javaClass.simpleName}")
            showCornerHint("无法打开系统无障碍设置")
        }
    }

    /** 设置页 PIN 行：锁定期只显示倒计时与来源掩码，不把可用的 PIN 继续摆在设置里。 */
    private fun refreshPinRow() {
        val locked = pairing.pin.state() == PinCode.State.LOCKED
        val seconds = pairing.pin.secondsLeft()
        pinSettingsRow.text = if (locked) {
            "电视 PIN 已锁定 · ${seconds} 秒后可重试 · 双击修改"
        } else {
            "电视 PIN：•••• · 双击修改"
        }
        A11y.describe(
            pinSettingsRow,
            if (locked) A11yCopy.pinLocked(seconds, pairing.pin.peerMask()) else A11yCopy.pinRow(),
        )
        pinSettingsRow.setTextColor(if (locked) Theme.DANGER else Theme.TEXT_PRIMARY)
    }

    /**
     * T06114：电视端 PIN 修改必须能只用遥控器完成，所以不用 EditText（软键盘在 TV 上不可靠），
     * 给一块 0–9 数字键盘 + 清空/删除；保存按钮只有满 4 位才可用。
     */
    private fun showPinEditor() {
        val entry = StringBuilder()
        val entryText = pinEntryText()
        val content = pinEditorContent(entryText)
        val positive = arrayOfNulls<Button>(1)
        val render: () -> Unit = { renderPinEntry(entry, entryText, positive[0]) }
        addPinKeypad(content, entry, render)

        val dialog = UiKit.dialog(this)
            .setTitle("修改电视 PIN")
            .setView(content)
            .setPositiveButton("保存") { _, _ ->
                if (pairing.pin.setPin(entry.toString())) {
                    refreshPinRow()
                    refreshWaitingPage()
                    showCornerHint("PIN 已更新")
                    Log.i(TAG, "pin updated by local keypad")
                } else {
                    showCornerHint("PIN 需为 4 位数字")
                }
            }
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            UiKit.styleDialogButtons(dialog)
            positive[0] = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            render()
        }
        dialog.show()
        TvFocus.applyTree(content)
        render()
    }

    private fun pinEntryText(): TextView = TextView(this).apply {
        codeStyle(this)
        A11y.describe(this, A11yCopy.pinEntry(0))
    }

    private fun pinEditorContent(entryText: TextView): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(
            Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP),
            0,
            Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP),
            Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP),
        )
        addView(entryText, matchWidth())
        addView(pinHint(), matchWidth())
    }

    private fun pinHint(): TextView = TextView(this).apply {
        text = "在电视上用遥控器输入新的 4 位 PIN；保存后旧 PIN 立即失效"
        textSize = FocusPolicy.bodySp(isTv)
        setTextColor(Theme.TEXT_SECONDARY)
        gravity = Gravity.CENTER
        setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
    }

    private fun addPinKeypad(content: LinearLayout, entry: StringBuilder, render: () -> Unit) {
        val keys = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "清空", "0", "删除")
        for (rowStart in keys.indices step 3) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (index in rowStart until minOf(rowStart + 3, keys.size)) {
                row.addView(
                    pinKey(keys[index], entry, render),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = Theme.dp(this@ReceiverActivity, if (index < rowStart + 2) Theme.SPACE_SM_DP else 0)
                    },
                )
            }
            content.addView(row, matchWidth())
        }
    }

    private fun pinKey(label: String, entry: StringBuilder, render: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = FocusPolicy.titleSp(isTv)
        gravity = Gravity.CENTER
        setTextColor(Theme.TEXT_PRIMARY)
        UiKit.touchTarget(this)
        A11y.describe(this, A11yCopy.pinKey(label))
        setOnClickListener {
            applyPinKey(label, entry)
            render()
        }
    }

    private fun applyPinKey(label: String, entry: StringBuilder) {
        when (label) {
            "清空" -> entry.clear()
            "删除" -> if (entry.isNotEmpty()) entry.deleteCharAt(entry.length - 1)
            else -> if (entry.length < PinCode.PIN_LENGTH) entry.append(label)
        }
    }

    private fun renderPinEntry(entry: StringBuilder, entryText: TextView, positive: Button?) {
        val slots = (0 until PinCode.PIN_LENGTH).joinToString(" ") { index ->
            if (index < entry.length) entry[index].toString() else "○"
        }
        entryText.text = slots
        A11y.describe(entryText, A11yCopy.pinEntry(entry.length))
        positive?.isEnabled = entry.length == PinCode.PIN_LENGTH
    }

    /** 信任列表每次重建：撤销/改名/过期都会改变条目数，复用旧行只会留下幽灵设备。 */
    private fun refreshTrustRows() {
        val now = System.currentTimeMillis()
        // 打开设置页只读列表，不触发新授权；prune 只剪掉已过 30 天的活动会话与静默期。
        pairing.trust.prune()
        val devices = pairing.trust.trusted()
        val active = pairing.trust.active()
        trustSummary.text = TrustUiPolicy.summary(devices.size)
        A11y.describe(
            trustSummary,
            if (devices.isEmpty()) A11yCopy.trustEmpty() else A11yCopy.trustCount(devices.size),
        )
        trustContainer.removeAllViews()
        for (device in devices) {
            val casting = active == device.fingerprint
            val last = TrustUiPolicy.lastUsedLabel(device.lastUsedAt, now)
            val row = TextView(this).apply {
                text = TrustUiPolicy.rowText(device, now, casting)
                textSize = FocusPolicy.bodySp(isTv)
                setTextColor(if (casting) Theme.ACCENT else Theme.TEXT_PRIMARY)
                setPadding(
                    Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP),
                    Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP),
                    Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP),
                    Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP),
                )
                UiKit.surface(this, radiusDp = Theme.RADIUS_INSET_DP, elevationDp = 0)
                UiKit.touchTarget(this)
                setOnClickListener { showTrustDetails(device.fingerprint) }
            }
            A11y.describe(row, A11yCopy.trustedDevice(device.name, last, casting))
            trustContainer.addView(row, matchWidth().apply {
                bottomMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_XS_DP)
            })
        }
        clearTrustRow.text = "清除全部信任设备（${devices.size} 台）"
        A11y.describe(clearTrustRow, A11yCopy.trustClear(devices.size))
        clearTrustRow.visibility = if (devices.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showTrustDetails(fingerprint: String) {
        val now = System.currentTimeMillis()
        val device = pairing.trust.trusted().firstOrNull { it.fingerprint == fingerprint }
        if (device == null) {
            refreshSettings()
            showCornerHint("该设备已不在信任列表")
            return
        }
        val casting = pairing.trust.active() == fingerprint
        val last = TrustUiPolicy.lastUsedLabel(device.lastUsedAt, now)
        val dialog = UiKit.dialog(this)
            .setTitle("设备详情")
            .setMessage(TrustUiPolicy.detailMessage(device, now, casting))
            .setPositiveButton("改名", null)
            .setNegativeButton("撤销", null)
            .setNeutralButton("关闭", null)
            .create()
        dialog.setOnShowListener {
            UiKit.styleDialogButtons(dialog)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                dialog.dismiss()
                showRenameTrust(fingerprint, device.name)
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
                dialog.dismiss()
                confirmRevokeTrust(fingerprint, device.name)
            }
            A11y.announce(
                dialog.window!!.decorView,
                A11yCopy.trustDetail(device.name, last),
                "trust-detail-$fingerprint",
            )
        }
        dialog.show()
    }

    private fun showRenameTrust(fingerprint: String, currentName: String) {
        val input = EditText(this).apply {
            setText(currentName)
            setSelectAllOnFocus(true)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_DONE
            filters = arrayOf(InputFilter.LengthFilter(TrustUiPolicy.MAX_NAME))
            setTextColor(Theme.TEXT_PRIMARY)
            hint = "设备名称"
        }
        UiKit.inset(input, Theme.SURFACE)
        input.setPadding(
            Theme.dp(this, Theme.SPACE_MD_DP), Theme.dp(this, Theme.SPACE_SM_DP),
            Theme.dp(this, Theme.SPACE_MD_DP), Theme.dp(this, Theme.SPACE_SM_DP),
        )
        val dialog = UiKit.dialog(this)
            .setTitle("重命名设备")
            .setMessage("只改这台设备在列表里的显示名，不影响指纹与信任状态。")
            .setView(input)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .create()
        dialog.setOnShowListener {
            UiKit.styleDialogButtons(dialog)
            input.requestFocus()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val next = TrustUiPolicy.normalizeName(input.text.toString())
                if (next == null) {
                    input.error = "名字需为 1–${TrustUiPolicy.MAX_NAME} 个字"
                    return@setOnClickListener
                }
                if (!pairing.renameTrusted(fingerprint, next)) {
                    input.error = "设备已不在信任列表"
                    refreshSettings()
                    return@setOnClickListener
                }
                dialog.dismiss()
                refreshSettings()
                showCornerHint("已重命名为「$next」")
                A11y.announce(settingsPanel, A11yCopy.trustRename(next), "trust-rename-$fingerprint")
            }
            input.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) {
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
                    true
                } else {
                    false
                }
            }
        }
        dialog.show()
    }

    private fun confirmRevokeTrust(fingerprint: String, name: String) {
        val casting = pairing.trust.active() == fingerprint
        UiKit.dialog(this)
            .setTitle("撤销对「$name」的信任？")
            .setMessage(
                if (casting) "撤销后，它下次连接需要重新确认；当前投屏会立即断开。"
                else "撤销后，它下次连接需要重新确认。",
            )
            .setPositiveButton("撤销") { _, _ ->
                val stopped = pairing.revokeTrusted(fingerprint)
                if (stopped) host.endActiveSession()
                refreshSettings()
                showCornerHint(if (stopped) "已撤销信任并断开投屏" else "已撤销信任")
                A11y.announce(
                    settingsPanel,
                    A11yCopy.trustRevoke(name),
                    "trust-revoke-$fingerprint",
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmClearTrust() {
        val count = pairing.trust.trusted().size
        if (count <= 0) {
            refreshSettings()
            return
        }
        UiKit.dialog(this)
            .setTitle("清除全部信任设备？")
            .setMessage("将清空 $count 台设备的信任记录；它们下次连接都需要重新确认。正在投屏的受信设备会立即断开。")
            .setPositiveButton("清除") { _, _ ->
                val stopped = pairing.clearTrusted()
                if (stopped) host.endActiveSession()
                refreshSettings()
                showCornerHint(if (stopped) "已清除信任并断开投屏" else "已清除全部信任设备")
                A11y.announce(
                    settingsPanel,
                    A11yCopy.trustClear(count),
                    "trust-clear",
                )
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 三个开关行：开关值一次读出来，文案与无障碍描述都用同一个值。 */
    private fun refreshToggleRows() {
        rotationRow.text = "旋转跟随：${if (followRotation) "开" else "关"}"
        A11y.describe(rotationRow, A11yCopy.toggle("旋转跟随", followRotation))
        A11y.switchRow(rotationRow, followRotation)
        labelRow.text = "横竖切换按钮：${if (orientationSwitchEnabled) "开" else "关"}"
        A11y.describe(labelRow, A11yCopy.toggle("横竖切换按钮", orientationSwitchEnabled))
        A11y.switchRow(labelRow, orientationSwitchEnabled)
        val autoStart = store.autoStartEnabled()
        autoStartRow.text = "开机自启：${if (autoStart) "开" else "关"}"
        A11y.describe(autoStartRow, A11yCopy.toggle("开机自启", autoStart))
        A11y.switchRow(autoStartRow, autoStart)
    }

    private fun refreshSignalingRow() {
        val signaling = store.signalingUrl()
        val crossNetOn = SignalingSettings.enabled(signaling)
        crossNetRow.text = if (crossNetOn) "跨网信令：已配置（$signaling）" else "跨网信令：未配置（仅局域网）"
        crossNetRow.setTextColor(if (crossNetOn) Theme.TEXT_PRIMARY else Theme.TEXT_SECONDARY)
        A11y.describe(crossNetRow, A11yCopy.signaling(crossNetOn, signaling))
    }

    /** 画质档位：null 代表「自动」；未探到任何档位时整行不显示。 */
    private fun refreshQualityRows() {
        for ((tier, row) in qualityRows) {
            renderQualityRow(tier, row)
        }
        badgeRow.visibility = if (qualityRows.isEmpty()) View.GONE else View.VISIBLE
    }

    /** 一行档位：选中标记 + 规格文案 + 读屏开关状态；「自动」是 null 档。 */
    private fun renderQualityRow(tier: QualityTier?, row: TextView) {
        val selected = tier == qualityLock
        row.text = if (tier == null) {
            "${if (qualityLock == null) "●" else "○"} 自动（推荐）"
        } else {
            "${if (selected) "●" else "○"} ${tier.label} · ${tier.width}x${tier.height} ${tier.fps}帧"
        }
        row.setTextColor(if (selected) Theme.ACCENT else Theme.TEXT_SECONDARY)
        if (tier == null) {
            A11y.describe(row, A11yCopy.qualityAuto(qualityLock == null))
        } else {
            A11y.describe(row, A11yCopy.quality(tier.label, tier.width, tier.height, tier.fps, selected))
        }
        A11y.switchRow(row, selected)
    }

    /** 角标、崩溃日志与清除数据：后两项要带上当前实际状态（开关值与条数）。 */
    private fun refreshMaintenanceRows() {
        val badgeOn = store.qualityBadgeEnabled()
        badgeRow.text = "画质角标：${if (badgeOn) "开" else "关"}"
        A11y.describe(badgeRow, A11yCopy.toggle("画质角标", badgeOn))
        A11y.switchRow(badgeRow, badgeOn)
        val hudOn = store.perfHudEnabled()
        hudRow.text = "画质 HUD：${if (hudOn) "开（只读）" else "关（默认）"}"
        A11y.describe(hudRow, A11yCopy.toggle("画质 HUD", hudOn))
        A11y.switchRow(hudRow, hudOn)
        val diagnosticsOn = diagnostics.enabled()
        diagnosticsRow.text = "崩溃日志：${if (diagnosticsOn) "开（仅本机 · 7 天自动清除）" else "关（默认）"}"
        A11y.describe(diagnosticsRow, A11yCopy.diagnostics(diagnosticsOn))
        A11y.switchRow(diagnosticsRow, diagnosticsOn)
        metricsRow.text = "诊断指标：查看最近一次会话（默认不显示）"
        A11y.describe(metricsRow, A11yCopy.metrics())
        val count = diagnostics.count()
        clearDataRow.text = "清除本地日志与缓存（$count 条）"
        A11y.describe(clearDataRow, A11yCopy.clearData(count))
    }

    /** PRD FS-04：留空即关闭跨网，大屏不向任何外部服务发请求；填了才启动待命。 */
    private fun editSignaling() {
        val input = EditText(this).apply {
            setText(store.signalingUrl())
            hint = "https://你的信令服务"
            setSingleLine()
            setTextColor(Theme.TEXT_PRIMARY)
        }
        UiKit.dialog(this)
            .setTitle("跨网信令服务")
            .setMessage("留空则不启用跨网。信令只交换建连信息，画面仍点对点直连、不经服务器。")
            .setView(input)
            .setPositiveButton("保存") { _, _ ->
                store.saveSignalingUrl(input.text.toString())
                host.reloadCrossNet()
                refreshSettings()
                val on = SignalingSettings.enabled(store.signalingUrl())
                showCornerHint(if (on) "跨网已启用" else "跨网已关闭（仅局域网）")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** PRD FS-11：诊断默认关闭；开启前把口径说明白，不做静默开启。 */
    private fun toggleDiagnostics() {
        if (diagnostics.enabled()) {
            diagnostics.setEnabled(false)
            refreshSettings()
            showCornerHint("崩溃日志已关闭并清除")
            return
        }
        UiKit.dialog(this)
            .setTitle("开启崩溃日志？")
            .setMessage("只在本机记录崩溃堆栈与设备型号，不含画面、文件名和地址；不上传，7 天后自动清除。可随时关闭并清除。")
            .setPositiveButton("开启") { _, _ ->
                diagnostics.setEnabled(true)
                refreshSettings()
                showCornerHint("崩溃日志已开启（仅本机）")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /**
     * T06120：看板默认不显示，只有用户在设置页点这一行才弹窗。
     * 只读本机 JSONL 的最近一次会话；旧文件没有 metrics 事件时显示「未采集」，不补 0。
     */
    private fun showMetricsBoard() {
        val summary = runCatching { PerfSummaryReader.latest(PerfLog.get(this).lines()) }.getOrNull()
        val body = TextView(this).apply {
            text = DiagnosticReport.summaryText(summary)
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setLineSpacing(0f, 1.25f)
            setPadding(
                Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP),
                0,
                Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP),
                Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP),
            )
        }
        val scroll = ScrollView(this).apply {
            addView(body, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ))
        }
        val dialog = UiKit.dialog(this)
            .setTitle("诊断指标（最近一次会话）")
            .setView(scroll)
            .setPositiveButton("导出摘要（已脱敏）", null)
            .setNegativeButton("关闭", null)
            .create()
        dialog.setOnShowListener {
            UiKit.styleDialogButtons(dialog)
            val export = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            export.isEnabled = summary != null
            A11y.describe(export, A11yCopy.metricsExport())
            export.setOnClickListener { exportMetrics(summary) }
        }
        dialog.show()
        TvFocus.applyTree(scroll)
    }

    /** 导出的是聚合摘要而不是原始 JSONL；导出前再走一遍 Redactor。 */
    private fun exportMetrics(summary: PerfSummary?) {
        val payload = DiagnosticReport.exportText(summary, Build.MODEL)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "AirMirror 诊断摘要")
            putExtra(Intent.EXTRA_TEXT, payload)
        }
        runCatching {
            startActivity(Intent.createChooser(send, "导出诊断摘要（已脱敏）"))
        }.onFailure {
            Log.w(TAG, "diagnostics export unavailable: ${Redactor.throwable(it)}")
            showCornerHint("没有可用的导出应用")
        }
    }

    /** PRD FS-11「用户清理缓存：二次确认；清空后不影响已授权设备」。 */
    private fun clearLocalData() {
        UiKit.dialog(this)
            .setTitle("清除本地日志与缓存？")
            .setMessage("删除本机崩溃日志与临时缓存；已授权设备、投屏码和显示设置不受影响。")
            .setPositiveButton("清除") { _, _ ->
                val removed = diagnostics.clearCaches()
                refreshSettings()
                showCornerHint("已清除 $removed 项 · 已授权设备保留")
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showSettings() {
        diagnostics.purge()
        refreshSettings()
        settingsSheet.hideWithoutNotify()
        settingsOverlay.visibility = View.VISIBLE
        settingsScroller.visibility = View.VISIBLE
        A11y.showSubtree(settingsScroller)
        // 覆盖层隔离（设计 §8.1）：底页与设置入口退出无障碍树，焦点落到第一张分组卡
        A11y.hideSubtree(waiting)
        A11y.hideSubtree(settingsEntry)
        if (::orientationToggle.isInitialized) A11y.hideSubtree(orientationToggle)
        settingsCards["screen"]?.let {
            it.requestFocus()
            it.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
        }
        A11y.announce(settingsPanel, A11yCopy.settingsOpened(), "settings-open")
    }

    private fun openSettingsSheet(id: String) {
        val content = sheetContents[id] ?: return
        val title = when (id) {
            "screen" -> "画面"
            "access" -> "连接与授权"
            "remote" -> "远程控制"
            "files" -> "文件与隐私"
            else -> "设置"
        }
        refreshSettings()
        A11y.hideSubtree(settingsScroller)
        openSheetId = id
        settingsSheet.show(title, content, settingsCards[id])
    }

    private fun hideSettings() {
        if (::settingsSheet.isInitialized) settingsSheet.hideWithoutNotify()
        openSheetId = null
        settingsScroller.visibility = View.GONE
        settingsOverlay.visibility = View.GONE
        A11y.showSubtree(waiting)
        A11y.showSubtree(settingsScroller)
        if (::orientationToggle.isInitialized) A11y.showSubtree(orientationToggle)
        // T08620：投屏全面屏状态下入口保持隐藏，等下一次轻触/遥控器确认键再随控制栏一起出现。
        if (isCasting && systemBarsHidden && !A11y.talkBackEnabled(this)) {
            A11y.announce(waiting, A11yCopy.settingsClosed(), "settings-close")
            return
        }
        A11y.showSubtree(settingsEntry)
        settingsEntry.requestFocus()
        settingsEntry.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
        A11y.announce(settingsEntry, A11yCopy.settingsClosed(), "settings-close")
    }

    private fun chooseMode(mode: DisplayMode) {
        if (mode == displayMode) {
            hideSettings()
            return
        }
        if (mode.needsConfirm) {
            UiKit.dialog(this)
                .setTitle("使用拉伸？")
                .setMessage("拉伸会让画面变形，之后可以随时改回完整显示。")
                .setPositiveButton("确定") { _, _ -> applyMode(mode) }
                .setNegativeButton("取消", null)
                .show()
            return
        }
        applyMode(mode)
    }

    private fun applyMode(mode: DisplayMode) {
        displayMode = mode
        store.saveDisplayMode(mode)
        Log.i(TAG, "display mode -> ${mode.name}")
        // 图片不走 Surface，refitVideo 管不到它，只能靠 scaleType 表达同一种模式
        dlnaImageView.scaleType = scaleTypeFor(mode)
        refreshSettings()
        refitVideo()
        hideSettings()
    }

    /**
     * 图片层的适配方式与显示模式对齐。图片由 ImageView 直接渲染，
     * 与镜像/推送视频共用的那块 Surface 无关，所以模式要在这里单独落一次。
     */
    private fun scaleTypeFor(mode: DisplayMode): ImageView.ScaleType = when (mode) {
        DisplayMode.FIT -> ImageView.ScaleType.FIT_CENTER
        DisplayMode.FILL -> ImageView.ScaleType.CENTER_CROP
        DisplayMode.STRETCH -> ImageView.ScaleType.FIT_XY
    }

    private fun buildPromptBar(): View {
        promptBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            UiKit.surface(this, color = Theme.PANEL, elevationDp = 1)
            visibility = View.GONE
            setPadding(Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
        }
        promptText = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            A11y.liveStatus(this)
        }
        promptBar.addView(promptText)
        promptDeny = UiKit.button(this).apply {
            text = "拒绝"
            setTextColor(Theme.DANGER)
            setOnClickListener { respondToPrompt(false) }
        }
        promptBar.addView(promptDeny)
        promptAllow = UiKit.button(this, kind = UiKit.Kind.Primary).apply {
            text = "允许"
            setOnClickListener { respondToPrompt(true) }
        }
        promptBar.addView(
            promptAllow,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { leftMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP) },
        )
        return promptBar
    }

    private fun buildEndBar(): View {
        endBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            UiKit.surface(this, color = Theme.PANEL, elevationDp = 1)
            visibility = View.GONE
            setPadding(Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
        }
        endText = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        endBar.addView(endText)
        endCancelButton = UiKit.button(this).apply {
            text = "取消"
            setTextColor(Theme.TEXT_SECONDARY)
            A11y.describe(this, A11yCopy.endCancel())
            setOnClickListener { cancelEndConfirm() }
        }
        endBar.addView(endCancelButton)
        endConfirmButton = UiKit.button(this).apply {
            text = "结束"
            setTextColor(Theme.DANGER)
            A11y.describe(this, A11yCopy.endConfirm())
            setOnClickListener { confirmEnd() }
        }
        endBar.addView(
            endConfirmButton,
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { leftMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP) },
        )
        return endBar
    }

    /**
     * 只用来回答「现在能不能启动过渡」：后台每秒仍会刷新并提交新码，
     * 但不能在不可见时排队动画。会话生命周期仍由 ReceiverHost 管，不在这里启停。
     */
    override fun onResume() {
        super.onResume()
        resumed = true
        // 从系统无障碍设置返回后，设置页的 P2A 状态要立刻刷新，而不是等下次重开。
        if (::settingsPanel.isInitialized) refreshSettings()
        // T08620：窗口重建/回到前台后，投屏中仍保持全面屏。
        if (isCasting && systemBarsHidden) ImmersiveBars.hide(this)
        // 回到前台时以当前窗口方向重建陀螺仪基准，避免后台期间旋转导致朝向判断过期。
        if (isCasting) gyroTracker.reset(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        updateGyroListener()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 用户下拉通知栏或切回应用会带回系统栏；隐藏态下要重新收起，避免残留。
        if (hasFocus && isCasting && systemBarsHidden) ImmersiveBars.hide(this)
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        updateGyroListener()
    }

    /** FS-09：投屏中第一次返回只提示，10 秒内不再按就自动取消，第二次才真的结束。 */
    @Deprecated("Activity's back callback; keeps the app free of AndroidX")
    override fun onBackPressed() { // NOSONAR(kotlin:S1133) 平台回调必须覆写（项目无 AndroidX），不能删除
        // 分组 Sheet 打开时，返回键先收 Sheet 回设置首页
        if (::settingsSheet.isInitialized && settingsSheet.isShowing) {
            settingsSheet.hide()
            return
        }
        // 全屏设置面板是覆盖层：返回键应关面板回待连接页，而不是把整个接收端退到主入口
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
            hideSettings()
            return
        }
        // 首启引导：返回上一步；第一步再按返回才交给 Activity 默认行为
        if (::onboarding.isInitialized && onboarding.visibility == View.VISIBLE && onboardStep > 1) {
            prevOnboardingStep()
            return
        }
        // 配对确认条：返回键等价拒绝，不能把未决请求挂在那里直接退出接收端
        if (::promptBar.isInitialized && promptBar.visibility == View.VISIBLE) {
            respondToPrompt(false)
            return
        }
        // 结束确认条：返回键等价取消，10 秒倒计时继续由 ticker 收口
        if (::endBar.isInitialized && endBar.visibility == View.VISIBLE) {
            cancelEndConfirm()
            return
        }
        if (!isCasting) {
            super.onBackPressed()
            return
        }
        if (endBar.visibility == View.VISIBLE) confirmEnd() else showEndConfirm()
    }

    private fun showEndConfirm() {
        endConfirmUntil = System.currentTimeMillis() + END_CONFIRM_MS
        endBar.visibility = View.VISIBLE
        endText.text = "结束投屏？"
        // T06103：结束确认默认落在「取消」，左右移动才到「结束」，避免误按一次就断流。
        TvFocus.chainHorizontal(endCancelButton, endConfirmButton)
        endCancelButton.post {
            if (endBar.visibility == View.VISIBLE) {
                endCancelButton.requestFocus()
                endCancelButton.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
        }
        A11y.announce(endBar, A11yCopy.endConfirmBar(), "end-confirm")
    }

    private fun tickEndConfirm() {
        if (endBar.visibility != View.VISIBLE) return
        val leftMs = endConfirmUntil - System.currentTimeMillis()
        if (leftMs <= 0L) {
            cancelEndConfirm()
            return
        }
        endText.text = "结束投屏？${(leftMs + 999) / 1000} 秒后自动取消"
    }

    private fun cancelEndConfirm() {
        val wasVisible = endBar.visibility == View.VISIBLE
        endConfirmUntil = 0L
        endBar.visibility = View.GONE
        if (wasVisible) focusWaitingEntry()
    }

    private fun confirmEnd() {
        cancelEndConfirm()
        PerfLog.get(this).event(PerfTrace.Event.CLICK, mapOf("action" to "end"))
        host.endActiveSession()
        statusText.text = "已结束投屏"
    }

    private fun matchWidth() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT,
    )

    private fun centeredBlock(side: Int) = LinearLayout.LayoutParams(side, side).apply {
        gravity = Gravity.CENTER_HORIZONTAL
    }

    private fun receiverName(): String = store.deviceName(ReceiverHost.defaultDeviceName())

    private fun startSessions(name: String) {
        host.start(name)
        host.attachUi(hostUi)
        ReceiverService.start(this)
    }

    // ───────────────────────── 首启三步引导（PRD §1.2） ─────────────────────────

    /** 覆盖待连接页的全屏卡片：步骤提示 + 标题 + 正文 +（按步出现的输入框/开关）+ 导航按钮 + 跳过全部。 */
    private fun buildOnboarding(): FrameLayout {
        onboarding = FrameLayout(this).apply { setBackgroundColor(Theme.BACKGROUND); visibility = View.GONE }
        val padV = Theme.dp(this, OnboardingLayoutPolicy.cardPaddingVDp(
            resources.configuration.screenWidthDp,
            resources.configuration.screenHeightDp,
        ))
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            UiKit.surface(this, color = Theme.component.cardElevated, elevationDp = 2)
            setPadding(Theme.dp(this@ReceiverActivity, Theme.SPACE_XXL_DP), padV, Theme.dp(this@ReceiverActivity, Theme.SPACE_XXL_DP), padV)
        }
        onboardStepHint = TextView(this).apply { textSize = FocusPolicy.bodySp(isTv); setTextColor(Theme.TEXT_SECONDARY); gravity = Gravity.CENTER }
        card.addView(onboardStepHint, matchWidth())
        onboardTitle = TextView(this).apply {
            // 360dp 屏上 28sp 的「允许后台运行 / 自启」会折成两行；24sp 能一行放下且不牺牲层级
            textSize = if (resources.configuration.screenWidthDp < 380) 24f else FocusPolicy.titleSp(isTv)
            setTextColor(Theme.TEXT_PRIMARY); gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), 0, 0)
        }
        card.addView(onboardTitle, matchWidth())
        onboardBody = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv); setTextColor(Theme.TEXT_SECONDARY); gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), 0, 0)
        }
        card.addView(onboardBody, matchWidth())
        onboardInput = EditText(this).apply {
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setHintTextColor(Theme.TEXT_SECONDARY)
            UiKit.inset(this, color = Theme.BACKGROUND)
            hint = "设备名"
            gravity = Gravity.CENTER
            minimumHeight = Theme.dp(this@ReceiverActivity, 48)
            visibility = View.GONE
            A11y.describe(this, A11yCopy.onboardInputLabel())
            val p = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            p.topMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP)
            p.leftMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP)
            p.rightMargin = Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP)
            layoutParams = p
        }
        card.addView(onboardInput)
        onboardAutoToggle = TextView(this).apply {
            textSize = FocusPolicy.bodySp(isTv); setTextColor(Theme.TEXT_PRIMARY); gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), 0, 0)
            setOnClickListener { store.saveAutoStartEnabled(!store.autoStartEnabled()); refreshOnboardAutoToggle() }
        }
        card.addView(onboardAutoToggle, matchWidth())

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER; setPadding(0, Theme.dp(this@ReceiverActivity, Theme.SPACE_XL_DP), 0, 0) }
        onboardBack = UiKit.button(this, kind = UiKit.Kind.Ghost).apply { text = "上一步"; A11y.describe(this, A11yCopy.onboardingBack()); setOnClickListener { prevOnboardingStep() } }
        onboardSkip = UiKit.button(this, kind = UiKit.Kind.Ghost).apply { text = "跳过"; A11y.describe(this, A11yCopy.onboardingSkip()); setOnClickListener { skipOnboardingStep() } }
        onboardNext = UiKit.button(this, kind = UiKit.Kind.Primary).apply { text = "下一步"; A11y.describe(this, A11yCopy.onboardingNext(false)); setOnClickListener { advanceOrFinish() } }
        val onboardGap = Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP)
        // 三个按钮等宽：360dp 屏上「完成」不再被挤成 40dp，触控宽度也过 48dp
        val onboardDense = resources.configuration.screenWidthDp < 380
        listOf(onboardBack, onboardSkip, onboardNext).forEach { b ->
            b.setPadding(Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), 0, Theme.dp(this@ReceiverActivity, Theme.SPACE_SM_DP), 0)
            // 360dp 屏三等分后每个按钮约 66dp；16sp「上一步」会折成两行，小屏降到 14sp
            if (onboardDense) b.textSize = Theme.PHONE_BUTTON_DENSE_SP
        }
        row.addView(onboardBack, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(onboardSkip, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = onboardGap })
        row.addView(onboardNext, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { leftMargin = onboardGap })
        card.addView(row, matchWidth())

        // T08593：卡片不再直接居中塞进全屏 FrameLayout——横屏内容一高，上下两端就顶出屏幕，
        // 底部「上一步/跳过/下一步」被裁。改用可滚容器，顶部让出「跳过全部」、底部让出手势条。
        val sideMargin = OnboardingLayoutPolicy.sideMarginDp(resources.configuration.screenWidthDp)
        val holder = FrameLayout(this)
        holder.addView(card, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER,
        ).apply {
            leftMargin = pagePadH(sideMargin)
            rightMargin = pagePadH(sideMargin)
        })
        onboardScroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setPadding(
                0,
                Theme.dp(this@ReceiverActivity, OnboardingLayoutPolicy.SKIP_RESERVE_DP),
                0,
                Theme.dp(this@ReceiverActivity, OnboardingLayoutPolicy.scrollBottomDp(isTv)),
            )
            addView(holder, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        }
        onboarding.addView(onboardScroll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        onboardSkipAll = TextView(this).apply {
            text = "跳过全部"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_SECONDARY)
            A11y.describe(this, A11yCopy.onboardingSkipAll())
            setPadding(Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_LG_DP), Theme.dp(this@ReceiverActivity, Theme.SPACE_MD_DP))
            setOnClickListener { finishOnboarding(store.deviceName(Onboarding.defaultDeviceName(Build.MODEL))) }
            UiKit.touchTarget(this)
        }
        onboarding.addView(onboardSkipAll, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END,
        ).apply { rightMargin = pagePadH(20); topMargin = pagePadV(20) })
        return onboarding
    }

    private fun showOnboarding() {
        onboardStep = 1
        renderOnboardingStep()
        onboarding.visibility = View.VISIBLE
        // T08593：每次从第一步开始都回到顶部，避免上次滑到底部把「第 1 / 3 步」留在屏幕外
        onboardScroll.scrollTo(0, 0)
        A11y.hideSubtree(waiting)
        A11y.hideSubtree(settingsEntry)
        onboardNext.requestFocus()
        onboardNext.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
    }

    private fun renderOnboardingStep() {
        onboardStepHint.text = "第 $onboardStep / 3 步"
        when (onboardStep) {
            1 -> {
                onboardTitle.text = "允许局域网访问"
                onboardBody.text = "AirMirror 通过局域网接收投屏。请让手机与这台电视连接同一个 Wi-Fi。无需任何额外授权，跳过也可正常使用。"
                onboardInput.visibility = View.GONE
                onboardAutoToggle.visibility = View.GONE
                onboardBack.visibility = View.GONE
                onboardNext.text = "下一步"
            }
            2 -> {
                onboardTitle.text = "允许后台运行 / 自启"
                onboardBody.text = "开启后电视重启会自动打开接收端，并在后台持续等待投屏。若系统拦截自启，可到厂商设置里加入白名单。"
                onboardInput.visibility = View.GONE
                onboardAutoToggle.visibility = View.VISIBLE
                refreshOnboardAutoToggle()
                onboardBack.visibility = View.VISIBLE
                onboardNext.text = "下一步"
            }
            else -> {
                onboardTitle.text = "设置设备名"
                onboardBody.text = "其他设备会在列表里看到这个名字。可保留默认，也可改成好记的名字。"
                if (onboardInput.text.toString().isEmpty()) {
                    onboardInput.setText(store.deviceName(Onboarding.defaultDeviceName(Build.MODEL)))
                }
                onboardInput.visibility = View.VISIBLE
                onboardInput.setSelection(onboardInput.text.length)
                onboardAutoToggle.visibility = View.GONE
                onboardBack.visibility = View.VISIBLE
                onboardNext.text = "完成"
            }
        }
        A11y.describe(onboardNext, A11yCopy.onboardingNext(onboardStep == 3))
        val stepTitle = onboardTitle.text.toString()
        val stepCopy = A11yCopy.onboardingStep(onboardStep, 3, stepTitle)
        A11y.describe(onboardStepHint, stepCopy)
        A11y.announce(onboarding, stepCopy, "onboard-step-$onboardStep")
        refreshOnboardingFocusChain()
        // 切步/返回上一步后，原来聚焦的控件可能已被隐藏；把焦点收回当前步骤的主按钮，
        // 避免 D-pad 焦点悬空后要连按多次方向键才恢复。
        onboardNext.post {
            if (onboarding.visibility == View.VISIBLE) {
                onboardNext.requestFocus()
                onboardNext.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
        }
    }

    /**
     * T06103：首启三步的 D-pad 顺序固定为「右上跳过全部 → 当前步骤主控件 → 底部主按钮」，
     * 底部「上一步/跳过/下一步」再按左右串起来；隐藏的按钮不进入链。
     */
    private fun refreshOnboardingFocusChain() {
        when (onboardStep) {
            1 -> TvFocus.chain(onboardSkipAll, onboardNext)
            2 -> TvFocus.chain(onboardSkipAll, onboardAutoToggle, onboardNext)
            else -> TvFocus.chain(onboardSkipAll, onboardInput, onboardNext)
        }
        val row = listOf(onboardBack, onboardSkip, onboardNext)
            .filter { it.visibility == View.VISIBLE }
        if (row.size > 1) TvFocus.chainHorizontal(*row.toTypedArray())
    }

    private fun refreshOnboardAutoToggle() {
        onboardAutoToggle.text = "开机自启：${if (store.autoStartEnabled()) "开" else "关"}（点击切换）"
        A11y.describe(onboardAutoToggle, A11yCopy.toggle("开机自启", store.autoStartEnabled()))
        A11y.switchRow(onboardAutoToggle, store.autoStartEnabled())
    }

    /** 主行动按钮：前两步推进到下一步，第三步收尾引导。 */
    private fun advanceOrFinish() {
        if (onboardStep < 3) {
            onboardStep++
            renderOnboardingStep()
        } else {
            finishOnboarding(onboardInput.text.toString())
        }
    }

    /** 每步可跳过：前两步跳过即推进；第三步跳过即沿用默认设备名收尾（丢弃输入框改动）。 */
    private fun skipOnboardingStep() {
        if (onboardStep < 3) {
            onboardStep++
            renderOnboardingStep()
        } else {
            finishOnboarding(store.deviceName(Onboarding.defaultDeviceName(Build.MODEL)))
        }
    }

    private fun prevOnboardingStep() {
        if (onboardStep > 1) {
            onboardStep--
            renderOnboardingStep()
        }
    }

    /** 引导结束（正常完成或跳过全部）：存名、清首启标记、起会话、露出待连接页。 */
    private fun finishOnboarding(rawName: String) {
        val name = Onboarding.sanitizeName(rawName, store.deviceName(Onboarding.defaultDeviceName(Build.MODEL)))
        store.saveDeviceName(name)
        store.setFirstLaunch(false)
        deviceNameText.text = name
        onboarding.visibility = View.GONE
        A11y.showSubtree(waiting)
        A11y.showSubtree(settingsEntry)
        // 引导结束回到待连接页：起始焦点落到显示设置（§8.3，与 hideSettings 一致）
        settingsEntry.requestFocus()
        settingsEntry.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
        startSessions(name)
        main.post(ticker)
    }


    /** 宿主把会话与 DLNA 的进度回放到界面；界面不持有监听生命周期。 */
    private val hostUi = object : ReceiverHost.Ui {
        override fun onStatus(text: String) = runOnUiThread { statusText.text = text }
        override fun onPrompt(prompt: ReceiverSession.Prompt) = runOnUiThread { showPrompt(prompt) }
        override fun onPromptDismissed() = runOnUiThread {
            promptVisible = false
            promptBar.visibility = View.GONE
            focusWaitingEntry()
        }
        override fun onCasting(casting: Boolean, senderName: String) =
            runOnUiThread { this@ReceiverActivity.onCasting(casting, senderName) }
        override fun onNotice(text: String) = runOnUiThread { showNotice(text) }
        override fun onRecovery(active: Boolean) = runOnUiThread { showRecovery(active) }
        override fun onVideoSize(width: Int, height: Int) =
            runOnUiThread { this@ReceiverActivity.onVideoSize(width, height) }
        override fun onQualityReadout(width: Int, height: Int, kiloBits: Int) =
            runOnUiThread {
                refreshQualityBadge()
                refreshCastingOverlay()
            }
        override fun onPerfHud(snapshot: PerfHudSnapshot) = runOnUiThread {
            perfHudSnapshot = snapshot
            refreshPerfHud()
        }
        override fun onDlnaStatus(text: String) = runOnUiThread { statusText.text = text }
        override fun onDlnaPlaying(playing: Boolean) = runOnUiThread {
            if (playing) {
                showCasting("")
            } else if (!isCasting) {
                // 推送放完或放失败都回到待连接页：停在最后一帧就是 PRD FS-02「格式兜底」里禁止的死胡同
                onCasting(false, "")
            }
        }
        override fun onDlnaImage(image: Bitmap, title: String) = runOnUiThread {
            // 图片走 ImageView，不占 Surface：把媒体画幅清掉，免得下次视频沿用上一部的尺寸
            dlnaWidth = 0
            dlnaHeight = 0
            dlnaImageView.setImageBitmap(image)
            dlnaImageView.visibility = View.VISIBLE
            // 图片画面也是「投屏中」：待连接页必须让位，否则 QR 码会一直压在图上
            waiting.visibility = View.GONE
        }
        override fun onDlnaImageCleared() = runOnUiThread {
            dlnaImageView.setImageDrawable(null)
            dlnaImageView.visibility = View.GONE
            if (!isCasting) waiting.visibility = View.VISIBLE
        }

        override fun onDlnaVideoSize(width: Int, height: Int) = runOnUiThread {
            if (width <= 0 || height <= 0) return@runOnUiThread
            dlnaWidth = width
            dlnaHeight = height
            refitVideo()
        }
    }

    /** 两层码字必须同规格：字号、字距、行数任一不同，淡化中都会看到跳动。 */
    private fun codeStyle(view: TextView, textSp: Float = Theme.CODE_SP) {
        view.textSize = textSp
        view.setTextColor(Theme.ACCENT)
        view.gravity = Gravity.CENTER
        if (Build.VERSION.SDK_INT >= 21) view.letterSpacing = 0.02f
        view.maxLines = 1
    }

    /**
     * 码值变化才改视图：每秒刷新在这里被 [CodeFadePolicy.shouldCommit] 挡掉。
     * 两层同时开始、同一时长，任一瞬间至少一层不透明，过渡期间不出现空白帧。
     */
    private fun renderCode(next: String) {
        val animationsEnabled = DeviceProbe.policy(this).animationsEnabled
        val input = CodeFadePolicy.Input(
            animationsEnabled = animationsEnabled,
            firstRender = shownCode == null,
            previous = shownCode,
            next = next,
            pageVisible = waiting.visibility == View.VISIBLE,
            resumed = resumed,
        )
        if (!CodeFadePolicy.shouldCommit(input)) return
        val animate = CodeFadePolicy.shouldAnimate(input)
        val fadeMs = FocusPolicy.codeFadeMs(animationsEnabled)
        val incoming = inactiveCode
        val outgoing = activeCode
        // 锁定/解锁可能紧跟一次轮换：未跑完的过渡先取消，避免两条动画队列叠加
        incoming.animate().cancel()
        outgoing.animate().cancel()
        incoming.text = next
        incoming.visibility = View.VISIBLE
        incoming.bringToFront()
        A11y.showSubtree(incoming)
        // 过渡中旧层对无障碍隐藏，读屏只会读到新码这一层
        A11y.decorative(outgoing)
        if (!animate) {
            incoming.alpha = 1f
            outgoing.alpha = 0f
            outgoing.visibility = View.INVISIBLE
            A11y.showSubtree(outgoing)
        } else {
            incoming.alpha = 0f
            outgoing.animate().alpha(0f).setDuration(fadeMs).start()
            incoming.animate().alpha(1f).setDuration(fadeMs)
                .withEndAction {
                    outgoing.visibility = View.INVISIBLE
                    outgoing.alpha = 0f
                    A11y.showSubtree(outgoing)
                }
                .start()
        }
        activeCode = incoming
        inactiveCode = outgoing
        shownCode = next
    }

    private fun refreshWaitingPage() {
        refreshPinArea()
        refreshCodePanel()
        refreshBrowserRow()
        refreshPairingQr()
    }

    /**
     * T06114：PIN 模式隐藏 6 位码与二维码；主等待页直接显示 4 位 PIN，锁定时显示倒计时。
     * 仅信任模式只展示白名单提示，不暴露任何可输入凭据的入口。
     */
    private fun refreshPinArea() {
        val mode = store.accessMode()
        qrView.visibility = if (mode == AccessMode.CONFIRM) View.VISIBLE else View.GONE
        if (mode == AccessMode.CONFIRM) {
            pinArea.visibility = View.GONE
            lastPinA11yKey = null
            return
        }
        pinArea.visibility = View.VISIBLE
        val seconds = pairing.pin.secondsLeft()
        val mask = pairing.pin.peerMask()
        when (mode) {
            AccessMode.PIN -> renderPinMode(seconds, mask)
            AccessMode.TRUSTED_ONLY -> renderTrustedOnlyMode()
            AccessMode.CONFIRM -> Unit
        }
    }

    private fun renderPinMode(seconds: Int, mask: String) {
        val pin = pairing.pin.pin()
        val locked = pairing.pin.state() == PinCode.State.LOCKED
        pinDisplay.setPin(pin)
        pinDisplay.setDigitColor(if (locked) Theme.DANGER else Theme.ACCENT)
        pinLockText.text = if (locked) {
            "已锁定 · ${seconds} 秒后可重试" + if (mask.isBlank()) "" else " · 来源 $mask"
        } else {
            "在发送端输入这 4 位数字 · 按朗读 PIN 可播报"
        }
        pinSpeak.visibility = if (locked) View.GONE else View.VISIBLE
        pinLockText.setTextColor(if (locked) Theme.DANGER else StatusColors.secondaryText(highContrastUi))
        val key = "pin:$locked:$pin:$mask"
        if (key == lastPinA11yKey) return
        val first = lastPinA11yKey == null
        lastPinA11yKey = key
        describePin(locked)
        if (first) {
            A11y.announce(pinArea, A11yCopy.pinWaiting(), "pin-ready")
            return
        }
        if (locked) {
            A11y.announce(pinArea, A11yCopy.pinLocked(seconds, mask), "pin-locked")
        } else {
            A11y.announce(pinArea, A11yCopy.pinWaiting(), "pin-unlocked")
        }
    }

    private fun describePin(locked: Boolean) {
        A11y.describe(pinLockText, if (locked) "PIN 锁定期间不接受输入" else "PIN 已显示在屏幕上，按朗读 PIN 入口播报")
    }

    private fun renderTrustedOnlyMode() {
        pinDisplay.setLabel("仅信任设备")
        pinDisplay.setDigitColor(Theme.TEXT_PRIMARY)
        pinSpeak.visibility = View.GONE
        pinLockText.text = "新设备需先在电视加入信任列表"
        pinLockText.setTextColor(StatusColors.secondaryText(highContrastUi))
        if ("trusted-only" == lastPinA11yKey) return
        lastPinA11yKey = "trusted-only"
        A11y.describe(pinDisplay, A11yCopy.pinTrustedOnly())
        A11y.describe(pinLockText, "新设备连接前需由机主在电视添加信任")
    }

    /** 投屏码面板：锁定期用占位符；描述只在换码/锁定翻转时改写与播报，每秒倒计时不打断读屏（R8）。 */
    private fun refreshCodePanel() {
        // PIN / 仅信任模式下 6 位码不参与认证，必须从主视觉区撤掉，避免被当成可用入口。
        val confirmMode = store.accessMode() == AccessMode.CONFIRM
        codeSlot.visibility = if (confirmMode) View.VISIBLE else View.GONE
        countdownText.visibility = if (confirmMode) View.VISIBLE else View.GONE
        if (!confirmMode) {
            lastPayload = ""
            return
        }
        val code = pairing.code
        if ((applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            // 只记录状态和长度，绝不把可用配对码写进 logcat/bug report。
            Log.d(
                "AirMirrorDebugCode",
                "codeLen=${code.code().length} locked=${code.state() == CastCode.State.LOCKED}",
            )
        }
        val locked = code.state() == CastCode.State.LOCKED
        // 锁定期内展示的数字输了也不认，宁可用占位符也不给一个「看着能用」的码
        renderCode(if (locked) LOCK_PLACEHOLDER else code.code())
        val seconds = code.secondsUntilRotation()
        updateCodeA11y(locked, if (locked) "" else code.code(), seconds)
        countdownText.text = if (locked) "投屏码已临时锁定" else "${seconds} 秒后更换投屏码"
        ring.fraction = if (locked) 0f else seconds / 60f
    }

    private fun updateCodeA11y(locked: Boolean, codeValue: String, seconds: Int) {
        val a11yKey = "$locked:$codeValue"
        if (a11yKey == lastCodeA11yKey) return
        val first = lastCodeA11yKey == null
        lastCodeA11yKey = a11yKey
        A11y.describe(activeCode, A11yCopy.code(codeValue, locked, seconds))
        if (first) return
        if (locked) A11y.announce(codeSlot, A11yCopy.codeLocked(), "code-locked")
        else A11y.announce(codeSlot, A11yCopy.codeRotated(codeValue, seconds), "code-rotated")
    }

    /** 浏览器投屏入口：没开浏览器投屏时两个视图都不占位，开了才按 URL 变化重画二维码。 */
    private fun refreshBrowserRow() {
        val browser = host.browserCastUrl()
        if (browser.isNullOrBlank()) {
            browserText.visibility = View.GONE
            browserNotice.visibility = View.GONE
            browserQr.visibility = View.GONE
            lastBrowserUrl = ""
            return
        }
        browserText.visibility = View.VISIBLE
        browserNotice.visibility = View.VISIBLE
        browserText.text = getString(R.string.browser_cast_url, browser)
        if (browser != lastBrowserUrl) {
            lastBrowserUrl = browser
            Qr.into(browserQr, browser, BROWSER_QR_PIXELS)
            A11y.describe(browserText, A11yCopy.browserUrl(browser))
        }
        browserQr.visibility = View.VISIBLE
    }

    private fun refreshPairingQr() {
        val address = localIpv4() ?: "127.0.0.1"
        val port = host.port
        val locked = pairing.code.state() == CastCode.State.LOCKED
        val payload = if (port > 0 && !locked) pairing.qrPayload(address, port, deviceNameText.text.toString()) else ""
        if (payload.isEmpty() || payload == lastPayload) return
        lastPayload = payload
        Qr.into(qrView, payload, QR_PIXELS)
    }

    private fun showPrompt(prompt: ReceiverSession.Prompt) {
        promptText.text = "允许「${prompt.deviceName}」投屏？"
        A11y.describe(promptDeny, A11yCopy.promptDeny(prompt.deviceName))
        A11y.describe(promptAllow, A11yCopy.promptAllow(prompt.deviceName))
        promptVisible = true
        // 小窗里不展示确认条（会被缩成看不清的小字）；记住待确认状态，退出小窗再显示。
        if (inPipMode) return
        promptBar.visibility = View.VISIBLE
        // T06103：配对确认默认落在「拒绝」上，D-pad 左右在拒绝/允许之间移动；
        // 不把焦点留在底层显示设置，否则遥控器用户看不到也操作不了这个确认条。
        TvFocus.chainHorizontal(promptDeny, promptAllow)
        promptDeny.post {
            if (promptBar.visibility == View.VISIBLE) {
                promptDeny.requestFocus()
                promptDeny.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
            }
        }
    }

    private fun respondToPrompt(allowed: Boolean) {
        PerfLog.get(this).event(
            PerfTrace.Event.CLICK,
            mapOf("action" to if (allowed) "allow" else "deny"),
        )
        promptVisible = false
        promptBar.visibility = View.GONE
        focusWaitingEntry()
        host.resolve(allowed)
    }

    /** 覆盖层关闭后把焦点送回待连接页右上角入口；投屏中入口隐藏时不抢焦点。 */
    private fun focusWaitingEntry() {
        if (!::settingsEntry.isInitialized || settingsEntry.visibility != View.VISIBLE) return
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) return
        if (::onboarding.isInitialized && onboarding.visibility == View.VISIBLE) return
        settingsEntry.requestFocus()
    }

    /**
     * T08620：投屏画面默认全面屏，轻触唤出系统栏、3 秒无操作自动回落。
     * 隐藏只作用于接收端窗口（[ImmersiveBars]），不触碰被投屏手机的系统设置；
     * 退出投屏必须恢复，保证投屏前后接收端表现一致。
     */
    private fun setSystemBarsHidden(hidden: Boolean) {
        systemBarsHidden = hidden
        if (hidden) ImmersiveBars.hide(this) else ImmersiveBars.show(this)
        // 设置入口与系统栏同显隐，避免全面屏画面里始终浮着一个按钮（TV 接收端同样默认隐藏）。
        if (isCasting && ::settingsEntry.isInitialized && !A11y.talkBackEnabled(this)) {
            settingsEntry.visibility = if (hidden) View.GONE else View.VISIBLE
        }
        // T09204：右下角横竖切换图标与设置入口保持同一显隐状态。
        updateOrientationToggleVisibility()
    }

    /** 横竖切换图标与设置入口同层：默认藏、轻触/遥控器确认键唤出；读屏开启时保留常驻入口。 */
    private fun updateOrientationToggleVisibility() {
        if (!::orientationToggle.isInitialized) return
        val keepControls = A11y.talkBackEnabled(this)
        val show = isCasting && orientationSwitchEnabled && (keepControls || !systemBarsHidden)
        orientationToggle.visibility = if (show) View.VISIBLE else View.GONE
    }

    private fun toggleSystemBars() {
        if (!isCasting) return
        main.removeCallbacks(autoHideSystemBars)
        if (systemBarsHidden) {
            setSystemBarsHidden(false)
            main.postDelayed(autoHideSystemBars, ImmersiveBars.AUTO_HIDE_MS)
        } else {
            setSystemBarsHidden(true)
        }
    }

    /**
     * 遥控器在控制栏隐藏时按确认键/MENU：先唤出控制栏并把焦点放到显示设置入口；
     * 否则 TV 端默认隐藏后，纯方向键用户没有触摸入口可点。
     */
    private fun revealCastingControlsForRemote() {
        main.removeCallbacks(autoHideSystemBars)
        setSystemBarsHidden(false)
        main.postDelayed(autoHideSystemBars, ImmersiveBars.AUTO_HIDE_MS)
        main.post {
            if (!isCasting || systemBarsHidden) return@post
            val target = when {
                ::settingsEntry.isInitialized && settingsEntry.visibility == View.VISIBLE -> settingsEntry
                ::orientationToggle.isInitialized && orientationToggle.visibility == View.VISIBLE -> orientationToggle
                else -> null
            }
            target?.requestFocus()
            target?.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
        }
    }

    private fun canRevealCastingControlsByKey(): Boolean {
        if (!isCasting || !systemBarsHidden) return false
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) return false
        if (::onboarding.isInitialized && onboarding.visibility == View.VISIBLE) return false
        if (::endBar.isInitialized && endBar.visibility == View.VISIBLE) return false
        if (::promptBar.isInitialized && promptBar.visibility == View.VISIBLE) return false
        return true
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 && canRevealCastingControlsByKey()) {
            val reveal = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER,
                KeyEvent.KEYCODE_MENU,
                -> true
                else -> false
            }
            if (reveal) {
                revealCastingControlsForRemote()
                return true
            }
        }
        if (isCasting && !systemBarsHidden && event.action == KeyEvent.ACTION_DOWN &&
            event.keyCode != KeyEvent.KEYCODE_BACK
        ) {
            // 遥控器/键盘操作期间重新计时，避免 3 秒自动收起在方向键导航途中把按钮藏掉。
            main.removeCallbacks(autoHideSystemBars)
            main.postDelayed(autoHideSystemBars, ImmersiveBars.AUTO_HIDE_MS)
        }
        if (isCasting && !systemBarsHidden && event.action == KeyEvent.ACTION_DOWN &&
            moveCastingControlFocus(event.keyCode)
        ) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    /** 投屏控制栏里的两个悬浮入口上下直达：设置入口 ↓ 翻转按钮，翻转按钮 ↑ 设置入口。 */
    private fun moveCastingControlFocus(keyCode: Int): Boolean {
        if (!::settingsEntry.isInitialized || !::orientationToggle.isInitialized) return false
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) return false
        val focused = currentFocus ?: window?.decorView?.findFocus()
        when {
            keyCode == KeyEvent.KEYCODE_DPAD_DOWN &&
                focused === settingsEntry &&
                orientationToggle.visibility == View.VISIBLE -> {
                if (!orientationToggle.requestFocus()) return false
                orientationToggle.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
                return true
            }
            keyCode == KeyEvent.KEYCODE_DPAD_UP &&
                focused === orientationToggle &&
                settingsEntry.visibility == View.VISIBLE -> {
                if (!settingsEntry.requestFocus()) return false
                settingsEntry.sendAccessibilityEvent(android.view.accessibility.AccessibilityEvent.TYPE_VIEW_FOCUSED)
                return true
            }
            else -> return false
        }
    }

    private fun onCasting(casting: Boolean, senderName: String) {
        val wasCasting = isCasting
        isCasting = casting
        // T09202：状态变化后重新派发一次 insets，让 root 内边距在进入/退出投屏时立即落到新规则。
        ViewCompat.requestApplyInsets(root)
        // 投屏中整屏只留画面；TV 接收端也默认隐藏，轻触或按遥控器确认键唤出。
        // TalkBack 用户无法通过普通触摸定位隐藏按钮，保留常驻入口（设计 §8.2）。
        val keepSettingsEntry = A11y.talkBackEnabled(this)
        // T08620：投屏中设置入口默认随系统栏一起隐藏，轻触画面才出现；读屏开启时保留可达性。
        settingsEntry.visibility = if (casting && !keepSettingsEntry && systemBarsHidden) View.GONE else View.VISIBLE
        updateOrientationToggleVisibility()
        A11y.describe(settingsEntry, A11yCopy.settingsEntry(casting))
        longPressCatcher.visibility = if (casting) View.VISIBLE else View.GONE
        refreshQualityBadge()
        if (!casting || !wasCasting) perfHudSnapshot = null
        refreshPerfHud()
        if (casting) onCastingStarted(senderName, wasCasting) else onCastingStopped()
    }

    private fun onCastingStarted(senderName: String, wasCasting: Boolean) {
        // T08620：新会话开始立即全面屏；同一会话的方向/画质变化不重置用户手动唤出的状态。
        if (!wasCasting) {
            // T09204：新会话从头按用户「旋转跟随」偏好走，不沿用上一场的手动横竖覆盖。
            orientationOverride = null
            tvQuarterTurns = 0
            gyroTracker.reset(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
            applyFollowRotation()
            refreshOrientationToggle()
            setSystemBarsHidden(true)
        }
        updatePipParams()
        // 会话对象在 host.start 后才有；每次投屏中补挂 A2P 监听，重连复用同一 session 也不丢。
        host.session?.a2pListener = a2pListener
        wireTextClipboard(host.session)
        // 镜像投屏要整屏显示画面；DLNA 的图片层留在上面会把它挡住
        dlnaImageView.visibility = View.GONE
        // 本地媒体的画幅作废：镜像按自己的 CONFIG 尺寸摆放，不能被上一部推送的尺寸带偏
        dlnaWidth = 0
        dlnaHeight = 0
        // CONFIG 每次换方向都会再报一次投屏中，设备名只在真正开始投屏时叠一次
        if (!wasCasting) showCasting(senderName)
        // 第一帧的 CONFIG 早于「投屏中」，方向提示在这里补一次
        showOrientationHintIfNeeded()
    }

    private fun showOrientationHintIfNeeded() {
        if (lastPortrait) return
        if (!modeHintShown && shownWidth > 0 && DisplayFit.mismatched(contentWidth, contentHeight, shownWidth, shownHeight)) {
            modeHintShown = true
            showCornerHint("比例与屏幕不同 · 长按可切换显示模式")
        }
    }

    private fun onCastingStopped() {
        main.removeCallbacks(autoHideSystemBars)
        if (systemBarsHidden) setSystemBarsHidden(false)
        orientationOverride = null
        tvQuarterTurns = 0
        gyroTracker.reset(resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE)
        applyFollowRotation()
        refreshOrientationToggle()
        updateOrientationToggleVisibility()
        updatePipParams()
        if (::root.isInitialized) root.post { refitVideo(); syncVirtualMouseCursor() }
        waiting.visibility = View.VISIBLE
        promptBar.visibility = View.GONE
        settingsScroller.visibility = View.GONE
        settingsOverlay.visibility = View.GONE
        main.removeCallbacks(hideNotice)
        main.removeCallbacks(hideCornerHint)
        noticeOverlay.visibility = View.GONE
        recoveryBar.visibility = View.GONE
        cornerHint.visibility = View.GONE
        cancelEndConfirm()
        // 断线/结束先收口本机控制态，避免浮层与触摸层停留在失效会话上。
        if (a2p.active || a2p.requestId.isNotEmpty()) endA2PLocal("error")
    }

    /** 投屏中整屏只留画面，连接成功时把「谁在投 + 通道 + 画质」叠 3 秒（PRD §11.2）。 */
    private fun showCasting(senderName: String) {
        waiting.visibility = View.GONE
        promptBar.visibility = View.GONE
        if (senderName.isEmpty()) return
        lastSenderName = senderName
        overlayName.text = castingOverlayText(senderName)
        overlayName.visibility = View.VISIBLE
        // PRD §11.5「连接成功 200ms 淡入」；C 级按 8.8 关闭动效，直接置终态
        val fadeMs = FocusPolicy.fadeDurationMs(DeviceProbe.policy(this).animationsEnabled)
        if (fadeMs == 0L) {
            overlayName.alpha = 1f
        } else {
            overlayName.alpha = 0f
            overlayName.animate().alpha(1f).setDuration(fadeMs).start()
        }
        main.removeCallbacks(hideOverlay)
        main.postDelayed(hideOverlay, OVERLAY_MS)
    }

    /**
     * PRD §11.2 要求这一行同时回答「谁在投、走哪条通道、什么画质」。
     * 文案本身归 [ProtocolBoundary]：那是全站用户可见口径的唯一出口，浮层不该另造一套。
     */
    private fun castingOverlayText(senderName: String): String =
        ProtocolBoundary.castingOverlayLine(senderName, host.qualityWidth, host.qualityHeight)

    /** 首帧读数到达时补齐浮层里的画质；浮层已淡出就不必再动。 */
    private fun refreshCastingOverlay() {
        if (overlayName.visibility != View.VISIBLE) return
        if (lastSenderName.isNotEmpty()) overlayName.text = castingOverlayText(lastSenderName)
    }

    private val hideOverlay = Runnable { overlayName.visibility = View.GONE }

    override fun surfaceCreated(holder: SurfaceHolder) {
        host.attachSurface(holder)
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // 只摘掉 Surface，会话继续收流；回到前台会重新挂载
        host.detachSurface(holder)
    }

    override fun onDestroy() {
        main.removeCallbacks(ticker)
        // 显式注销传感器监听：正常路径 onPause 已注销，这里兜底异常销毁路径，避免持有 Activity 引用。
        if (gyroListenerRegistered) {
            runCatching { sensorManager?.unregisterListener(gyroListener) }
            gyroListenerRegistered = false
            lastGyroTimestampNs = 0L
        }
        main.removeCallbacks(hideOverlay)
        main.removeCallbacks(hideNotice)
        main.removeCallbacks(hideCornerHint)
        a2pHandler.removeCallbacks(a2pCooldownTicker)
        if (controlListener != null && P2AControlInbox.listener === controlListener) {
            P2AControlInbox.listener = null
        }
        controlListener = null
        // 界面退出不结束监听：前台服务与宿主继续等待投屏（PRD FS-13）
        host.detachUi(hostUi)
        Log.i(TAG, "activity destroyed, host keeps listening")
        super.onDestroy()
    }

    private companion object {
        const val TAG = "AirMirrorUI"
        /** 文件任务对话框刷新间隔：进度与状态都在会话对象里，UI 只做定时拉取。 */
        const val FILE_TASK_REFRESH_MS = 500L
        const val TICK_MS = 500L
        const val OVERLAY_MS = 3_000L
        const val NOTICE_MS = 3_000L
        const val END_CONFIRM_MS = 10_000L
        const val QR_PIXELS = 420
        /** 访客入口二维码按 120dp 显示，240px 足够 TV 与手机摄像头识别 */
        const val BROWSER_QR_PIXELS = 240
        const val LOCK_PLACEHOLDER = "------"
        const val MORE_INFO_LABEL = "更多信息"
        const val MORE_INFO_COLLAPSE_LABEL = "收起信息"
    }
}

