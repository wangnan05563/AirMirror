package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.pc.audio.AudioProfile
import io.github.wangnan05563.airmirror.pc.audio.AudioProfileStore
import io.github.wangnan05563.airmirror.pc.multi.MultiTerminalWorkspaceFrame
import io.github.wangnan05563.airmirror.pc.multi.TerminalCandidateCatalog
import io.github.wangnan05563.airmirror.pc.receiver.PcReceiveEngine
import io.github.wangnan05563.airmirror.pc.update.PcUpdateBanner
import io.github.wangnan05563.airmirror.pc.update.PcUpdateChecker
import io.github.wangnan05563.airmirror.pc.update.PcUpdateMenu
import io.github.wangnan05563.airmirror.pc.update.PcUpdateResult
import io.github.wangnan05563.airmirror.pc.update.PcVersionFile
import io.github.wangnan05563.airmirror.pc.update.UrlHttpText
import io.github.wangnan05563.airmirror.pc.usb.AdbClient
import io.github.wangnan05563.airmirror.pc.usb.AdbDeviceParser
import io.github.wangnan05563.airmirror.pc.usb.AdbDeviceState
import io.github.wangnan05563.airmirror.pc.usb.AdbLocator
import io.github.wangnan05563.airmirror.pc.usb.AdbUsbTransport
import io.github.wangnan05563.airmirror.pc.usb.UsbCastPhase
import io.github.wangnan05563.airmirror.pc.usb.UsbCastStatus
import io.github.wangnan05563.airmirror.pc.usb.UsbConnectBehavior
import io.github.wangnan05563.airmirror.pc.usb.UsbConnectionSettingsController
import io.github.wangnan05563.airmirror.pc.usb.UsbHostController
import java.awt.Dimension
import javax.swing.SwingConstants
import java.awt.Font
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JSlider
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.WindowConstants

private const val AUDIO_PROFILE_TIP = "音频档位，下次投屏生效"


/** 默认设备名：输入框初值、空名兜底与命令行缺省共用一处，避免三处文案漂移。 */
private const val DEFAULT_DEVICE_NAME = "AirMirror PC"

/** 型号名匹配：忽略大小写与非字母数字，允许 `galaxy-x9` 命中 `Galaxy X9` 这类前后缀。 */
internal fun deviceNamesMatch(a: String, b: String): Boolean {
    val na = a.lowercase().filter { it.isLetterOrDigit() }
    val nb = b.lowercase().filter { it.isLetterOrDigit() }
    if (na.isEmpty() || nb.isEmpty()) return false
    if (na == nb) return true
    val short = if (na.length <= nb.length) na else nb
    val long = if (na.length <= nb.length) nb else na
    return short.length >= 4 && long.endsWith(short)
}

private data class Preset(val label: String, val width: Int, val height: Int, val fps: Int) {
    override fun toString(): String = label
}

private data class DeviceChoice(val device: MdnsDiscovery.Device?, val label: String) {
    override fun toString(): String = label
}

private data class PairedChoice(val device: PairedDeviceStore.Device?, val label: String) {
    override fun toString(): String = label
}

class PcSenderFrame : JFrame("AirMirror PC 发送端") {
    init {
        BrandIcon.install(this)
    }

    private val hostField = JTextField("127.0.0.1", 14)
    private val portField = JTextField("41523", 6)
    private val codeField = JTextField(6)
    private val nameField = JTextField(DEFAULT_DEVICE_NAME, 12)
    private val deviceBox = JComboBox<DeviceChoice>()
    private val refreshButton = JButton("刷新发现")
    private val pairedBox = JComboBox<PairedChoice>()
    private val forgetButton = JButton("忘记设备")
    private val scanButton = JButton("扫码配对")
    private val wizardButton = JButton("设置向导")
    private val presetBox = JComboBox(
        arrayOf(
            Preset("1920x1080 @ 30fps", 1920, 1080, 30),
            Preset("1280x720 @ 30fps", 1280, 720, 30),
            Preset("960x540 @ 15fps", 960, 540, 15),
        ),
    )
    private val startButton = PcPrimaryButton("开始投屏")
    private val stopButton = JButton("停止").apply { isEnabled = false }
    private val audioBox = JCheckBox("投送系统声音", true)
    /** FR-07：被控总开关默认关闭；关闭时 Android 不显示控制入口，也不弹授权框。 */
    private val allowControlBox = JCheckBox("允许被控制", false).apply {
        toolTipText = "默认关闭；开启后收到控制请求仍需逐次人工允许，30 秒未操作自动拒绝"
    }
    /**
     * FR-17：文本输入独立授权，默认关闭；「允许被控制」不会带出这一项。
     * 勾选状态同步到原子量，读线程（逐帧判定）不直接碰 Swing 组件。
     */
    private val allowTextInputBox = JCheckBox("允许文本输入", false).apply {
        toolTipText = "默认关闭；开启后手机发来的文本才会键入本机，会话中途关闭立即生效"
    }
    /** FR-17：剪贴板同步独立授权，默认关闭；PC 侧只写不读，不读取本机剪贴板。 */
    private val allowClipboardSyncBox = JCheckBox("允许剪贴板同步", false).apply {
        toolTipText = "默认关闭；开启后手机发来的内容才会写入本机剪贴板（只写不读）"
    }
    private val textInputAllowed = java.util.concurrent.atomic.AtomicBoolean(false)
    private val clipboardSyncAllowed = java.util.concurrent.atomic.AtomicBoolean(false)
    /** FR-16：文件任务独立入口；手机未允许文件访问时保持灰色并说明原因。 */
    private val fileButton = JButton("文件").apply {
        isEnabled = false
        toolTipText = "未连接"
        addActionListener { openFileWindow() }
    }
    /** T09212：多终端控制工作区入口。 */
    private val workspaceButton = JButton("多终端控制").apply {
        name = "open-multi-terminal-workspace"
        addActionListener { openMultiTerminalWorkspace() }
    }
    private var workspaceFrame: MultiTerminalWorkspaceFrame? = null
    /** 双端常驻条（PC 侧）：被控时 always-on-top，停止/断线/关闭窗口都同步释放按键。 */
    private val controlIndicator = PcControlIndicatorController(
        PcControlIndicator(),
        stopSession = { engine?.stopActiveControl("user") ?: false },
        releaseAll = { engine?.releaseControlInputs() },
    )
    private val volumeSlider = JSlider(0, 100, 100).apply {
        toolTipText = "发送增益 0–100；不改变本机与电视的系统音量"
    }
    private val volumeLabel = JLabel("音量 100%")
    /** FR-09 音频档位：可配置 + 持久化；档位在建会话时定格，改档下次投屏生效。 */
    private val audioProfileStore = AudioProfileStore()
    private val savedAudioProfile = audioProfileStore.load()
    private var audioRates = profileChoices(AudioProfile.SAMPLE_RATES, savedAudioProfile.sampleRate)
    private var audioChannelChoices = profileChoices(AudioProfile.CHANNEL_CHOICES, savedAudioProfile.channels)
    private var audioBitRates = profileChoices(AudioProfile.BIT_RATES, savedAudioProfile.bitRateKbps)
    private val rateBox = JComboBox(audioRates.map { "${it} Hz" }.toTypedArray()).apply {
        toolTipText = AUDIO_PROFILE_TIP
    }
    private val channelBox = JComboBox(audioChannelChoices.map { if (it == 1) "单声道" else "双声道" }.toTypedArray()).apply {
        toolTipText = AUDIO_PROFILE_TIP
    }
    private val bitRateBox = JComboBox(audioBitRates.map { "${it} kbps" }.toTypedArray()).apply {
        toolTipText = AUDIO_PROFILE_TIP
    }
    private val statusLabel = JLabel("未连接")
    private val statsLabel = JLabel(" ")
    /** 发现新版本时冒出来的顶部更新条：一键下载安装，不点菜单也能看到。 */
    private val updateBanner = PcUpdateBanner()
    private val updateMenu = PcUpdateMenu(this, PcVersionFile.current(), updateBanner)
    /** T09230：关闭行为（弹窗询问 / 最小化到托盘 / 直接关闭）与托盘图标。 */
    private val closeBehavior = CloseBehaviorController()
    /** T09278：USB 连接行为设置（自动投屏 / 手动确认 / 仅文件传输）与 USB 直连投屏宿主控制器。 */
    private val usbSettings = UsbConnectionSettingsController()
    private var usbController: UsbHostController? = null
    private var exiting = false
    private var usbReceiver: UsbGuiReceiver? = null
    private val usbStatusLabel = JLabel("USB 未连接", PcIcons.of(PcIcon.USB, 15, PcTheme.textSecondary), SwingConstants.LEFT).apply {
        name = "usb-cast-status"
        font = PcTheme.font(12f)
        foreground = PcTheme.textSecondary
    }
    private val usbButton = JButton("开始 USB 投屏").apply {
        name = "usb-cast-button"
        isVisible = false
        addActionListener {
            val controller = usbController ?: return@addActionListener
            if (controller.status().isBusy) controller.stopManual() else controller.startManual()
        }
    }
    private val tray = PcTray(
        onShow = { SwingUtilities.invokeLater { restoreFromTray() } },
        onExit = { SwingUtilities.invokeLater { exitApplication() } },
    )
    private val settingsMenu = PcSettingsMenu(
        this,
        closeBehavior,
        usbSettings,
        onUsbBehaviorChanged = { behavior -> usbController?.setBehavior(behavior) },
    )
    /** T09230：关闭按钮流程；首次触发关闭时才创建询问框。 */
    private val closeCoordinator by lazy {
        CloseCoordinator(
            controller = closeBehavior,
            onMinimizeToTray = { minimizeToTray() },
            onExit = { exitApplication() },
            ask = { prefs -> CloseChoiceDialog(this, prefs).showPrompt() },
        )
    }
    private val logArea = JTextArea(8, 48).apply {
        isEditable = false
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        background = PcTheme.logBackground
        foreground = PcTheme.logText
        caretColor = PcTheme.logText
        border = javax.swing.border.EmptyBorder(
            PcTheme.scale(8), PcTheme.scale(12), PcTheme.scale(8), PcTheme.scale(12),
        )
    }
    /** T08621：连接/画质与授权分组的可视骨架；行为仍由本类挂监听。 */
    private val ui = PcMainLayout(
        PcMainControls(
            updateBanner = updateBanner,
            deviceBox = deviceBox,
            refreshButton = refreshButton,
            pairedBox = pairedBox,
            forgetButton = forgetButton,
            hostField = hostField,
            portField = portField,
            codeField = codeField,
            nameField = nameField,
            presetBox = presetBox,
            audioBox = audioBox,
            volumeSlider = volumeSlider,
            volumeLabel = volumeLabel,
            rateBox = rateBox,
            channelBox = channelBox,
            bitRateBox = bitRateBox,
            allowControlBox = allowControlBox,
            allowTextInputBox = allowTextInputBox,
            allowClipboardSyncBox = allowClipboardSyncBox,
            scanButton = scanButton,
            wizardButton = wizardButton,
            fileButton = fileButton,
            startButton = startButton,
            stopButton = stopButton,
            statusLabel = statusLabel,
            statsLabel = statsLabel,
            logArea = logArea,
            workspaceButton = workspaceButton,
            usbStatusLabel = usbStatusLabel,
            usbButton = usbButton,
        ),
    )
    private var engine: SenderEngine? = null
    /** 每次 start()/stop() 递增的连接代际；旧引擎的异步回调不得改动新一轮 UI 或持久化状态。 */
    @Volatile private var connectSeq = 0
    private val foundDevices = LinkedHashMap<String, MdnsDiscovery.Device>()
    private var updatingDevices = false
    private val pairedStore = PairedDeviceStore()
    private val onboardingStore = OnboardingStore()
    private var wizard: OnboardingWizard? = null
    private var pairedDevices: List<PairedDeviceStore.Device> = pairedStore.load()
    private var updatingPaired = false
    /** 扫码带出的接收端设备标识；授权成功后与地址一起写入最近设备。 */
    private var pendingPairId = ""
    private val discovery = MdnsDiscovery(
        onFound = { device -> SwingUtilities.invokeLater { onDeviceFound(device) } },
        onLost = { fingerprint -> SwingUtilities.invokeLater { onDeviceLost(fingerprint) } },
        onError = { message -> appendLog("发现异常：$message") },
    )
    private val tailscaleDiscovery = TailscaleDiscovery()
    @Volatile private var tailscaleScanning = false
    /** 仅在 Tailscale 状态/错误文案变化时写日志，避免定时轮询刷屏。 */
    private var lastTailscaleNotice: String? = null
    /** 后台驻留（含最小化到托盘）时周期性刷新 Tailscale 手机列表，晚开手机接收端也能自动出现。 */
    private val tailscalePollTimer = javax.swing.Timer(15_000) { scanTailscale() }

    private fun profileChoices(values: IntArray, saved: Int): IntArray =
        if (values.contains(saved)) values else (values.toList() + saved).sortedDescending().toIntArray()

    private fun selectedAudioProfile(): AudioProfile = AudioProfile.of(
        sampleRate = audioRates.getOrElse(rateBox.selectedIndex) { AudioProfile.DEFAULT.sampleRate },
        channels = audioChannelChoices.getOrElse(channelBox.selectedIndex) { AudioProfile.DEFAULT.channels },
        bitRateKbps = audioBitRates.getOrElse(bitRateBox.selectedIndex) { AudioProfile.DEFAULT.bitRateKbps },
    ) ?: AudioProfile.DEFAULT

    init {
        // T09230：关闭按钮不再直接销毁窗口，统一走「弹窗询问 / 记住后直接执行」流程。
        defaultCloseOperation = WindowConstants.DO_NOTHING_ON_CLOSE
        // PRD 通用需求「菜单新增在线更新」：仓库地址内置，入口在「帮助」菜单里；
        // 启动后还会静默查一次，发现新版本时顶部更新条自己冒出来（见 init 末尾）
        jMenuBar = updateMenu.build().apply { add(settingsMenu.build(), 0) }
        (rootPane as JComponent).border = BorderFactory.createEmptyBorder(
            PcTheme.scale(14),
            PcTheme.scale(14),
            PcTheme.scale(14),
            PcTheme.scale(14),
        )
        codeField.toolTipText = "运行中改码后按回车：不重启进程，下一轮重连即生效"
        codeField.addActionListener { engine?.updateCode(codeField.text.trim()) }

        // T08621：主窗口由 12 行单列改为「连接 / 画质与声音」两栏 + 独立「授权与安全」分组。
        // 布局随窗口宽度在双栏/单列之间重排，日志区吃掉多余高度，不再 pack() 定死。
        contentPane = ui.panel

        startButton.addActionListener { start() }
        stopButton.addActionListener { stop() }
        scanButton.addActionListener { scanPairing() }
        wizardButton.addActionListener { openWizard() }
        forgetButton.addActionListener { forgetSelectedDevice() }
        refreshButton.addActionListener {
            statusLabel.text = "正在搜索局域网与 Tailscale 接收端…"
            discovery.queryNow()
            scanTailscale()
        }
        audioBox.addActionListener { engine?.setAudioEnabled(audioBox.isSelected) }
        allowTextInputBox.addActionListener {
            textInputAllowed.set(allowTextInputBox.isSelected)
            // 关开关即撤销：立即清空去重缓存与已写入的剪贴板，不等会话结束。
            if (!allowTextInputBox.isSelected) engine?.revokeTextClipboard()
        }
        allowClipboardSyncBox.addActionListener {
            clipboardSyncAllowed.set(allowClipboardSyncBox.isSelected)
            if (!allowClipboardSyncBox.isSelected) engine?.revokeTextClipboard()
        }
        volumeSlider.addChangeListener {
            volumeLabel.text = "音量 ${volumeSlider.value}%"
            engine?.setVolume(volumeSlider.value)
        }
        rateBox.selectedIndex = audioRates.indexOf(savedAudioProfile.sampleRate).coerceAtLeast(0)
        channelBox.selectedIndex = audioChannelChoices.indexOf(savedAudioProfile.channels).coerceAtLeast(0)
        bitRateBox.selectedIndex = audioBitRates.indexOf(savedAudioProfile.bitRateKbps).coerceAtLeast(0)
        val persistProfile = java.awt.event.ActionListener {
            val profile = selectedAudioProfile()
            audioProfileStore.save(profile)
            statusLabel.text = "音频档位 ${profile.label()}，下次投屏生效"
        }
        rateBox.addActionListener(persistProfile)
        channelBox.addActionListener(persistProfile)
        bitRateBox.addActionListener(persistProfile)
        deviceBox.addActionListener {
            if (updatingDevices) return@addActionListener
            val device = (deviceBox.selectedItem as? DeviceChoice)?.device ?: return@addActionListener
            selectDiscoveredDevice(device)
        }
        pairedBox.addActionListener {
            if (updatingPaired) return@addActionListener
            val device = (pairedBox.selectedItem as? PairedChoice)?.device ?: return@addActionListener
            applyPairedSelection(device)
        }
        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent) {
                closeCoordinator.requestClose()
            }
        })

        rebuildDeviceChoices()
        rebuildPairedChoices(preferred = pairedDevices.firstOrNull())
        pairedDevices.firstOrNull()?.let { applyPairedSelection(it, announce = true) }
        pack()
        // 首屏尺寸只决定观感；布局随后续 resize 重排（两栏↔单列、日志区吃掉多余高度）。
        // pack() 的首选尺寸可能超过屏幕可用区（小屏/长文案时尤甚）；显式封顶到紧凑首屏 800×540
        // 与 maximumWindowBounds，避免窗口过大、顶出屏幕或底部按钮不可见。
        val screen = GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds
        val maxWidth = screen.width
        val maxHeight = screen.height
        setSize(
            minOf(PcTheme.scale(800), maxWidth),
            minOf(PcTheme.scale(540), maxHeight),
        )
        minimumSize = Dimension(
            minOf(PcTheme.scale(720), maxWidth),
            minOf(PcTheme.scale(480), maxHeight),
        )
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = ui.applyResponsive(width)

            override fun componentShown(e: ComponentEvent) {
                // 小屏单列时表单高于窗口，窗口显示后必须回到顶部；否则焦点/布局会把视口停在授权区。
                SwingUtilities.invokeLater { ui.formScroll.viewport.viewPosition = Point(0, 0) }
            }
        })
        ui.applyResponsive(width)
        setLocationRelativeTo(null)
        discovery.start()
        // 跨网自动发现：读取 Tailscale 在线 Android 节点并探测 41523；后台线程完成后再回到 EDT。
        scanTailscale()
        tailscalePollTimer.start()
        // 界面先站起来再查：检查走后台线程，但结果要落到已经存在的组件上。
        // 静默模式下只有「发现新版本」才会显示更新条，断网/已最新都不打扰。
        SwingUtilities.invokeLater { updateMenu.autoCheck() }
        // T09278：启动 USB 直连投屏监视（插线自动/手动拉起手机投屏，无需 Wi-Fi）。
        startUsbHost()
    }

    /** T09278：USB 直连投屏的 GUI 宿主：轮询 adb 找 USB 设备，按「USB 连接行为」设置拉起会话。 */
    private fun startUsbHost() {
        val receiver = UsbGuiReceiver()
        val controller = UsbHostController(
            receiverProvider = receiver,
            onStatus = { status -> SwingUtilities.invokeLater { applyUsbStatus(status) } },
            onLog = { line -> appendLog(line) },
            settings = usbSettings,
        )
        usbReceiver = receiver
        usbController = controller
        controller.start()
        applyUsbStatus(controller.status())
    }

    /** 主界面「USB 投屏」状态指示与按钮形态的唯一刷新入口（EDT）。 */
    private fun applyUsbStatus(status: UsbCastStatus) {
        val color = when (status.phase) {
            UsbCastPhase.CASTING -> PcTheme.ok
            UsbCastPhase.CONNECTING, UsbCastPhase.READY -> PcTheme.accent
            UsbCastPhase.FAILED, UsbCastPhase.UNSUPPORTED, UsbCastPhase.UNAVAILABLE, UsbCastPhase.DEVICE_NOT_READY -> PcTheme.warn
            else -> PcTheme.textSecondary
        }
        usbStatusLabel.text = status.displayText()
        usbStatusLabel.foreground = color
        usbStatusLabel.icon = PcIcons.of(PcIcon.USB, 15, color)
        usbStatusLabel.toolTipText = status.displayText()
        when {
            status.canStop -> {
                usbButton.isVisible = true
                usbButton.isEnabled = true
                usbButton.text = "停止 USB 投屏"
            }
            status.canStart -> {
                usbButton.isVisible = true
                usbButton.isEnabled = true
                usbButton.text = if (status.phase == UsbCastPhase.READY) "开始 USB 投屏" else "重试 USB 投屏"
            }
            else -> {
                usbButton.isVisible = false
                usbButton.isEnabled = false
            }
        }
        ui.panel.revalidate()
        ui.panel.repaint()
    }

    /** GUI 主机侧接收端：第一次需要 USB 投屏时按需启动 PC 接收引擎（不弹扫码页、不开 mDNS 通告）。 */
    private inner class UsbGuiReceiver : UsbHostController.ReceiverProvider {
        private var engine: PcReceiveEngine? = null

        override fun ensureReceiver(): Boolean {
            engine?.let { return true }
            val created = PcReceiveEngine(headless = false, advertise = false, onLine = { appendLog(it) })
            created.showPairingPage = false
            created.acceptSession = { session -> usbController?.acceptsPeer(session.peerName) ?: false }
            created.onSessionOpened = { session -> usbController?.onHostSessionOpened(session.peerName) }
            created.onSessionClosed = { session -> usbController?.onHostSessionClosed(session.peerName) }
            return try {
                created.start()
                engine = created
                true
            } catch (t: Throwable) {
                appendLog("[usb] 接收端启动失败：${t.javaClass.simpleName}: ${t.message}")
                false
            }
        }

        override fun receiverPort(): Int = engine?.listeningPort ?: PcReceiveEngine.DEFAULT_PORT

        override fun currentCode(): String = engine?.currentPairingCode().orEmpty()

        override fun stopActiveSession(reason: String) {
            engine?.stopActiveSession(reason)
        }

        fun close() {
            runCatching { engine?.close() }
            engine = null
        }
    }

    private fun appendLog(line: String) {
        SwingUtilities.invokeLater {
            logArea.append(line + "\n")
            logArea.caretPosition = logArea.document.length
        }
    }

    internal fun allowControlEnabled(): Boolean = allowControlBox.isSelected

    /** FR-17：文本输入授权实时读取；默认关闭，且与「允许被控制」互不隐含。 */
    internal fun allowTextInputEnabled(): Boolean = textInputAllowed.get()

    /** FR-17：剪贴板同步授权实时读取；默认关闭，且与「允许被控制」互不隐含。 */
    internal fun allowClipboardSyncEnabled(): Boolean = clipboardSyncAllowed.get()

    /**
     * 收到 control_request 后的 UI 入口：先过本地硬门禁，再显示 30 秒模态弹窗。
     * 门禁失败不创建弹窗、不显示「允许」按钮，返回 DENY。
     */
    fun requestControl(
        request: PcControlRequest,
        secure: Boolean,
        guest: Boolean,
        hasActiveControl: Boolean,
    ): PcControlDecision {
        val gate = PcControlAuthorizationPolicy.gate(allowControlBox.isSelected, secure, guest, hasActiveControl)
        if (!PcControlAuthorizationPolicy.canShowPrompt(gate)) {
            appendLog(PcControlAuthorizationPolicy.blockedMessage(gate))
            return PcControlDecision.DENY
        }
        val decision = PcControlAuthorizationDialog(this, request).showPrompt()
        appendLog(
            when (decision) {
                PcControlDecision.ALLOW -> "已允许「${request.requesterName}」控制"
                PcControlDecision.DENY -> "已拒绝「${request.requesterName}」控制"
                PcControlDecision.TIMEOUT -> "控制请求 30 秒未处理，已自动拒绝"
            },
        )
        return decision
    }

    /** 被控会话进入 ACTIVE 后显示 PC 常驻条；设备名来自 control_request/control_result。 */
    fun showControlIndicator(requestId: String, deviceName: String) {
        controlIndicator.show(requestId, deviceName)
    }

    /** 停止/断线/锁屏/切后台/关闭窗口统一入口；同步 releaseAll，返回实际释放耗时。 */
    fun stopControlIndicator(reason: String = "user"): Long = controlIndicator.stop(reason)

    private fun deviceLabel(device: MdnsDiscovery.Device): String =
        (if (device.fingerprint.startsWith("tailscale:")) "Tailscale · " else "") +
            "${device.name}  ${device.host}:${device.port}"

    private fun onDeviceFound(device: MdnsDiscovery.Device) {
        foundDevices[device.fingerprint] = device
        appendLog("发现接收端：${device.name}  ${device.host}:${device.port}")
        rebuildDeviceChoices()
        maybeAutoSelectDiscovered(device)
    }

    private fun onDeviceLost(fingerprint: String) {
        val removed = foundDevices.remove(fingerprint) ?: return
        appendLog("接收端离线：${removed.name}")
        rebuildDeviceChoices()
    }

    private fun rebuildDeviceChoices() {
        val selectedFingerprint = (deviceBox.selectedItem as? DeviceChoice)?.device?.fingerprint
        updatingDevices = true
        deviceBox.removeAllItems()
        val placeholder = if (foundDevices.isEmpty()) {
            "未发现接收端，可手动输入 IP"
        } else {
            "选择发现的接收端（${foundDevices.size}）"
        }
        deviceBox.addItem(DeviceChoice(null, placeholder))
        foundDevices.values.forEach { device ->
            deviceBox.addItem(DeviceChoice(device, deviceLabel(device)))
        }
        selectedFingerprint?.let { foundDevices[it] }?.let { device ->
            deviceBox.selectedItem = DeviceChoice(device, deviceLabel(device))
        }
        updatingDevices = false
    }

    /** 后台扫描 Tailscale：只保留在线 Android 且 41523 可达的节点。 */
    private fun scanTailscale() {
        if (tailscaleScanning) return
        tailscaleScanning = true
        Thread({
            val result = runCatching { tailscaleDiscovery.scanResult() }
                .getOrElse { TailscaleDiscovery.ScanResult.Failure(it.javaClass.simpleName) }
            SwingUtilities.invokeLater {
                tailscaleScanning = false
                val devices = when (result) {
                    is TailscaleDiscovery.ScanResult.Failure -> {
                        // 命令缺失/超时/异常时保留已有设备列表，不能把检测失败当成“设备都离线”。
                        val notice = "Tailscale 检测失败：${result.reason}（保留现有设备列表）"
                        if (notice != lastTailscaleNotice) {
                            lastTailscaleNotice = notice
                            appendLog(notice)
                        }
                        return@invokeLater
                    }
                    is TailscaleDiscovery.ScanResult.Success -> result.devices
                }
                val incoming = devices.associateBy { "tailscale:${it.hostname}" }
                val stale = foundDevices.keys.filter { it.startsWith("tailscale:") && it !in incoming.keys }
                var changed = stale.isNotEmpty()
                stale.forEach { fp ->
                    foundDevices.remove(fp)?.let { appendLog("接收端离线：${it.name}") }
                }
                val fresh = mutableListOf<MdnsDiscovery.Device>()
                for ((fp, d) in incoming) {
                    val mapped = MdnsDiscovery.Device(d.hostname, d.host, d.port, fp, d.lastSeenAt)
                    val old = foundDevices[fp]
                    if (old == null || old.host != mapped.host || old.port != mapped.port) {
                        foundDevices[fp] = mapped
                        changed = true
                        fresh += mapped
                        appendLog("发现接收端（Tailscale）：${d.hostname}  ${d.host}:${d.port}")
                    }
                }
                if (changed) rebuildDeviceChoices()
                fresh.forEach { maybeAutoSelectDiscovered(it) }
                val notice = if (devices.isEmpty()) {
                    "Tailscale：未发现在线手机（需手机端开启 Tailscale 且 AirMirror 接收服务运行）"
                } else {
                    null
                }
                if (notice != lastTailscaleNotice) {
                    lastTailscaleNotice = notice
                    if (notice != null) appendLog(notice)
                }
            }
        }, "airmirror-tailscale-discovery").apply {
            isDaemon = true
            start()
        }
    }

    /** 已发现设备若命中已配对设备（按设备号/地址/型号名），自动更新地址并选中；未配对时仅首次自动选中。 */
    private fun maybeAutoSelectDiscovered(device: MdnsDiscovery.Device) {
        if (engine != null) return
        val paired = findPairedForDiscovered(device)
        if (paired != null && paired.trusted) {
            val updated = paired.copy(host = device.host, port = device.port)
            pairedDevices = pairedStore.remember(updated)
            rebuildPairedChoices(preferred = updated)
            updatingDevices = true
            deviceBox.selectedItem = DeviceChoice(device, deviceLabel(device))
            updatingDevices = false
            applyPairedSelection(updated, announce = false)
            val source = if (device.fingerprint.startsWith("tailscale:")) "Tailscale " else ""
            statusLabel.text = "已发现 ${updated.name}（${source}${device.host}），点击开始投屏即可直连"
            appendLog("自动选择已配对设备：${updated.name}  ${device.host}:${device.port}")
            return
        }
        if (pairedDevices.isEmpty() && hostField.text.trim() == "127.0.0.1" && codeField.text.isBlank()) {
            updatingDevices = true
            deviceBox.selectedItem = DeviceChoice(device, deviceLabel(device))
            updatingDevices = false
            hostField.text = device.host
            portField.text = device.port.toString()
            pendingPairId = ""
            statusLabel.text = "已发现 ${device.name}，请输入当前投屏码或扫码"
        }
    }

    private fun findPairedForDiscovered(device: MdnsDiscovery.Device): PairedDeviceStore.Device? =
        pairedDevices.firstOrNull { it.deviceId.isNotBlank() && it.deviceId == device.fingerprint }
            ?: pairedDevices.firstOrNull { it.host == device.host && it.port == device.port }
            ?: pairedDevices.firstOrNull { deviceNamesMatch(it.name, device.name) }

    private fun selectDiscoveredDevice(device: MdnsDiscovery.Device) {
        hostField.text = device.host
        portField.text = device.port.toString()
        val paired = findPairedForDiscovered(device)
        if (paired != null) {
            pendingPairId = paired.deviceId
            if (paired.trusted) {
                codeField.text = ""
                statusLabel.text = "已选择 ${device.name}（已配对），点击开始投屏即可直连"
                return
            }
        } else {
            pendingPairId = ""
        }
        statusLabel.text = "已选择 ${device.name}"
    }

    private fun applyPairedSelection(device: PairedDeviceStore.Device, announce: Boolean = true) {
        hostField.text = device.host
        portField.text = device.port.toString()
        // 最近设备不保存投屏码；已配对设备可直接空凭据直连，未配对/未信任则仍需输入当前码。
        codeField.text = ""
        pendingPairId = device.deviceId
        if (announce) {
            statusLabel.text = if (device.trusted) {
                "已选择最近设备 ${device.name}，可直接点击开始投屏（免码直连）"
            } else {
                "已选择最近设备 ${device.name}，请输入当前投屏码或扫码"
            }
        }
    }

    private fun scanPairing() {
        QrScanDialog(this) { link -> applyPairingLink(link) }.isVisible = true
    }

    /** 首次启动进入四步向导；用户点“设置向导”时也复用同一入口。 */
    fun showOnboardingIfNeeded() {
        if (onboardingStore.shouldShow()) openWizard()
    }

    private fun openWizard() {
        wizard?.dispose()
        val dialog = OnboardingWizard(this, onboardingStore, onConnect = ::connectFromWizard)
        wizard = dialog
        dialog.isVisible = true
        wizard = null
    }

    private fun connectFromWizard(host: String, port: Int, code: String, pairId: String) {
        hostField.text = host
        portField.text = port.toString()
        codeField.text = code
        pendingPairId = pairId
        start()
    }

    private fun applyPairingLink(link: io.github.wangnan05563.airmirror.pairing.PairingLink.Link) {
        val host = link.host.ifBlank { hostField.text.trim() }
        if (host.isBlank()) {
            statusLabel.text = "二维码里没有接收端地址，请手动填写 IP"
            return
        }
        hostField.text = host
        portField.text = link.port.toString()
        codeField.text = link.token
        pendingPairId = link.deviceId
        statusLabel.text = "已扫码：${link.name.ifBlank { host }}，点击开始投屏"
        appendLog("扫码配对：${link.name.ifBlank { "未命名电视" }}  $host:${link.port}")
    }

    private fun forgetSelectedDevice() {
        val device = (pairedBox.selectedItem as? PairedChoice)?.device
        if (device == null) {
            statusLabel.text = "先在最近设备里选择要忘记的电视"
            return
        }
        val wasCurrent = device.host == hostField.text.trim() && device.port == portField.text.trim().toIntOrNull()
        pairedDevices = pairedStore.forget(device)
        if (wasCurrent) stop()
        rebuildPairedChoices()
        statusLabel.text = "已忘记 ${device.name}"
        appendLog("忘记最近设备：${device.name}  ${device.host}:${device.port}")
    }

    private fun pairedLabel(device: PairedDeviceStore.Device): String =
        "${device.name}  ${device.host}:${device.port}${if (device.trusted) "  [免码直连]" else ""}"

    private fun rebuildPairedChoices(preferred: PairedDeviceStore.Device? = null) {
        val selected = preferred ?: (pairedBox.selectedItem as? PairedChoice)?.device
        updatingPaired = true
        pairedBox.removeAllItems()
        pairedBox.addItem(
            PairedChoice(
                null,
                if (pairedDevices.isEmpty()) "暂无最近设备" else "选择最近设备（${pairedDevices.size}）",
            ),
        )
        pairedDevices.forEach { device ->
            pairedBox.addItem(PairedChoice(device, pairedLabel(device)))
        }
        selected?.let { old ->
            pairedDevices.firstOrNull {
                if (old.deviceId.isNotBlank() && it.deviceId.isNotBlank()) it.deviceId == old.deviceId
                else it.host == old.host && it.port == old.port
            }
        }?.let { device ->
            pairedBox.selectedItem = PairedChoice(device, pairedLabel(device))
        }
        updatingPaired = false
    }

    private fun start() {
        val host = hostField.text.trim()
        val port = portField.text.trim().toIntOrNull()
        val code = codeField.text.trim()
        val preset = presetBox.selectedItem as Preset
        if (host.isEmpty() || port == null) {
            statusLabel.text = "请填写接收端 IP 和端口"
            return
        }
        val pairHint = pendingPairId
        // 已按设备号绑定时只认该设备：即使同一 host/port 被其它设备复用，也不能回退成免码直连。
        val paired = if (pairHint.isNotBlank()) {
            pairedDevices.firstOrNull { it.deviceId == pairHint && it.trusted }
        } else {
            pairedDevices.firstOrNull { it.host == host && it.port == port && it.trusted }
        }
        val direct = code.isEmpty() && paired != null
        if (code.isEmpty() && !direct) {
            statusLabel.text = "请填写当前投屏码/扫码，或选择已配对设备直接连接"
            return
        }
        val pairIdSnapshot = pairHint.ifBlank { paired?.deviceId.orEmpty() }
        val directStart = direct
        val pairedAtStart = paired
        val seq = ++connectSeq
        startButton.isEnabled = false
        stopButton.isEnabled = true
        fileButton.isEnabled = false
        fileButton.toolTipText = "文件：未连接"
        statusLabel.text = "连接中…"
        statsLabel.text = " "
        val modeLabel = when {
            code.isEmpty() -> "免码直连"
            code.length == 6 -> "code=******"
            else -> "扫码令牌"
        }
        appendLog("开始：$host:$port  ${preset.label}  $modeLabel")
        var connectedName = "电视"
        var senderRef: SenderEngine? = null
        val sender = SenderEngine(
            SenderEngine.Config(
                host = host,
                port = port,
                code = code,
                allowEmptyCredential = direct,
                deviceName = nameField.text.trim().ifEmpty { DEFAULT_DEVICE_NAME },
                width = preset.width,
                height = preset.height,
                fps = preset.fps,
                audioEnabled = audioBox.isSelected,
                volumePercent = volumeSlider.value,
                audioProfile = selectedAudioProfile(),
                // 会话建立时取开关快照：中途切换只影响下一次握手，避免同一会话能力位反复变化。
                allowControl = allowControlEnabled(),
                // 文本/剪贴板授权逐帧实时读取：会话中途关掉立即拒绝后续请求。
                allowTextInput = ::allowTextInputEnabled,
                allowClipboardSync = ::allowClipboardSyncEnabled,
                // 控制审计落用户目录，7 天/10MB 上限由 ControlAuditLog 维护。
                auditDir = java.io.File(System.getProperty("user.home"), ".airmirror"),
            ),
            onStatus = { message ->
                if (seq == connectSeq) {
                    SwingUtilities.invokeLater {
                        if (seq == connectSeq && engine === senderRef) statusLabel.text = message
                    }
                    appendLog(message)
                }
            },
            onStats = { stats ->
                SwingUtilities.invokeLater {
                    if (seq != connectSeq || engine !== senderRef) return@invokeLater
                    statsLabel.text = "帧=${stats.frames}  ${"%.1f".format(stats.fps)}fps  " +
                        "${stats.label()}  " +
                        "${"%.1f".format(stats.bytes / 1024.0 / 1024.0)}MB"
                }
            },
            onAuthorized = { session ->
                connectedName = session.deviceName
                SwingUtilities.invokeLater {
                    if (seq != connectSeq || engine !== senderRef) return@invokeLater
                    val existing = if (pairIdSnapshot.isNotBlank()) {
                        pairedDevices.firstOrNull { it.deviceId == pairIdSnapshot }
                    } else {
                        pairedDevices.firstOrNull { it.host == session.host && it.port == session.port }
                            ?: pairedDevices.firstOrNull { deviceNamesMatch(it.name, session.deviceName) }
                    }
                    val device = PairedDeviceStore.Device(
                        deviceId = pairIdSnapshot.ifBlank { existing?.deviceId.orEmpty() },
                        name = session.deviceName,
                        host = session.host,
                        port = session.port,
                        lastUsedAt = System.currentTimeMillis(),
                        trusted = true,
                    )
                    pairedDevices = pairedStore.remember(device)
                    rebuildPairedChoices(preferred = device)
                    pendingPairId = ""
                    // 一次性令牌已消费，清空输入避免下次重连拿旧令牌再撞一次拒绝；
                    // 已记住的设备下次可直接空凭据重连。
                    codeField.text = ""
                    statusLabel.text = if (modeLabel == "免码直连") {
                        "已连接：${session.deviceName}（免码直连）"
                    } else {
                        "配对成功：${session.deviceName}，下次可免码直连"
                    }
                    appendLog("配对成功并记住：${session.deviceName}  ${session.host}:${session.port}  trusted=true")
                    // 文件能力独立于控制：只看本轮握手有没有拿到手机端的能力位。
                    // 这里用 engine 字段而不是构造中的局部 sender，避免在初始化表达式里自引用。
                    val fileReason = engine?.fileTransferUnavailableReason() ?: "未连接"
                    fileButton.isEnabled = fileReason.isEmpty()
                    fileButton.toolTipText = "文件：${fileReason.ifEmpty { "打开双栏文件传输" }}"
                    if (fileReason.isNotEmpty()) appendLog("文件传输不可用：$fileReason")
                }
            },
            onFirstFrame = {
                if (seq == connectSeq && engine === senderRef && !onboardingStore.load().completed) {
                    onboardingStore.markCompleted(connectedName, host, port)
                    appendLog("首帧已送达，首次设置完成")
                }
            },
            onAuthRejected = {
                SwingUtilities.invokeLater {
                    if (seq != connectSeq || engine !== senderRef) return@invokeLater
                    // 仅免码直连收到鉴权拒绝时降级该绑定设备；普通断线/超时不改信任状态。
                    if (!directStart) return@invokeLater
                    val targetId = pairedAtStart?.deviceId.orEmpty()
                    val failed = pairedDevices.firstOrNull {
                        it.trusted && (if (targetId.isNotBlank()) it.deviceId == targetId else it.host == host && it.port == port)
                    } ?: return@invokeLater
                    val demoted = failed.copy(trusted = false)
                    pairedDevices = pairedStore.remember(demoted)
                    rebuildPairedChoices(preferred = demoted)
                }
            },
            onStopped = { message ->
                SwingUtilities.invokeLater {
                    if (seq != connectSeq || engine !== senderRef) return@invokeLater
                    engine = null
                    startButton.isEnabled = true
                    stopButton.isEnabled = false
                    fileButton.isEnabled = false
                    fileButton.toolTipText = "文件：未连接"
                    if (controlIndicator.isActive()) stopControlIndicator("error")
                    statusLabel.text = message
                    codeField.requestFocusInWindow()
                }
            },
        )
        senderRef = sender
        engine = sender
        // 其他设备申请接管当前投屏：必须由本机用户表态并回执，不能沉默到接收端 60 秒超时。
        sender.takeoverDecider = { from ->
            var allow = false
            try {
                SwingUtilities.invokeAndWait {
                    allow = javax.swing.JOptionPane.showConfirmDialog(
                        null,
                        "「$from」请求接管当前投屏会话，是否让出？",
                        "接管请求",
                        javax.swing.JOptionPane.YES_NO_OPTION,
                        javax.swing.JOptionPane.QUESTION_MESSAGE,
                    ) == javax.swing.JOptionPane.YES_OPTION
                }
            } catch (_: Exception) {
                allow = false
            }
            allow
        }
        // 被控授权在 EDT 弹窗；decide 可晚到，状态机在 REQUESTED 期间不会注入。
        // PC 发送端没有访客会话类型，guest 固定 false，明文与总开关仍由 gate 拦截。
        sender.controlRequestHandler = { request, secure, decide ->
            SwingUtilities.invokeLater {
                // 这里的“已有控制”不能读 sender.hasActiveControl()：router.onRequest 已把本次
                // 请求登记成 REQUESTED，再查会把本次请求当成他人会话而自锁在 CONTROL_BUSY；
                // 同向重入/反向冲突已由状态机 request() 在进入本回调前拒绝。
                decide(requestControl(request, secure, guest = false, hasActiveControl = false))
            }
        }
        sender.controlActiveHandler = { requestId, name ->
            SwingUtilities.invokeLater { showControlIndicator(requestId, name) }
        }
        // 本端 stopActiveControl 已先置空 activeRequestId，回流时不能递归再停一次；
        // 手机端 OP_STOP/断线由引擎回调到这里，才需要收起 PC 常驻条。
        sender.controlStoppedHandler = { reason ->
            SwingUtilities.invokeLater {
                if (controlIndicator.isActive()) stopControlIndicator(reason)
            }
        }
        sender.start()
    }

    private fun stop() {
        connectSeq++
        engine?.stop()
        engine = null
        startButton.isEnabled = true
        stopButton.isEnabled = false
        fileButton.isEnabled = false
        fileButton.toolTipText = "文件：未连接"
        statusLabel.text = "已停止"
    }

    /** T09230：最小化到托盘——隐藏主窗口但保留投屏会话与进程；托盘不可用时退化为最小化到任务栏。 */
    private fun minimizeToTray() {
        if (tray.show()) {
            isVisible = false
            return
        }
        extendedState = extendedState or Frame.ICONIFIED
        appendLog("系统托盘不可用，已最小化到任务栏")
    }

    /** T09230：从托盘恢复主窗口（双击托盘图标或右键「显示主窗口」）。 */
    private fun restoreFromTray() {
        tray.hide()
        isVisible = true
        extendedState = extendedState and Frame.ICONIFIED.inv()
        toFront()
        requestFocus()
    }

    /** T09230：真正退出——收尾多终端窗口、被控常驻条、投屏会话、发现线程与托盘图标后结束进程。 */
    private fun exitApplication() {
        if (exiting) return
        exiting = true
        workspaceFrame?.let { frame ->
            runCatching { frame.shutdown() }
            runCatching { frame.dispose() }
        }
        workspaceFrame = null
        controlIndicator.stop("app_close")
        stop()
        val usb = usbController
        usbController = null
        val receiver = usbReceiver
        usbReceiver = null
        val discoveryRef = discovery
        tray.hide()
        dispose()
        // USB 收尾可能等待 adb 子进程结束，必须离开 EDT 执行；全部关闭后再退出进程。
        Thread({
            runCatching { usb?.close() }
            runCatching { receiver?.close() }
            runCatching { discoveryRef.close() }
            System.exit(0)
        }, "airmirror-exit").apply {
            isDaemon = false
            start()
        }
    }

    /** T09212：打开多终端控制窗口，复用主窗口的发现结果与配对码输入。 */
    private fun openMultiTerminalWorkspace() {
        val existing = workspaceFrame
        if (existing != null && existing.isDisplayable) {
            existing.toFront()
            existing.requestFocus()
            return
        }
        val frame = MultiTerminalWorkspaceFrame(
            pairedStore = pairedStore,
            deviceCandidates = { pool ->
                TerminalCandidateCatalog.from(
                    paired = pairedStore.load(),
                    discovered = foundDevices.values.toList(),
                    existing = pool.entries(),
                )
            },
            onRefreshDiscovery = { discovery.queryNow() },
            pairingCode = { codeField.text.trim() },
        )
        workspaceFrame = frame
        frame.setLocationRelativeTo(this)
        frame.isVisible = true
    }

    private fun openFileWindow() {
        val sender = engine
        if (sender == null) {
            statusLabel.text = "未连接"
            return
        }
        val reason = sender.fileTransferUnavailableReason()
        val session = sender.fileTransferSession()
        if (session == null || reason.isNotEmpty()) {
            val text = reason.ifEmpty { "未连接" }
            statusLabel.text = "文件传输不可用：$text"
            appendLog("文件入口不可用：$text")
            return
        }
        FileTransferWindow(this, session, sender.peerName()).isVisible = true
    }
}

object Main {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.firstOrNull() == "--self-check") {
            runSelfCheck()
            return
        }
        // 无界面跑一次在线更新检查：用于发版后冒烟，也是「菜单能查到东西」的可脚本化证据
        if (args.firstOrNull() == "--check-update") {
            runUpdateCheck()
            return
        }
        if (args.firstOrNull() == "--discover") {
            runDiscovery(args.drop(1))
            return
        }
        if (args.firstOrNull() == "--list-windows") {
            WindowCatalog.list().forEach { println(it.displayLine()) }
            return
        }
        // T09278：`--usb list` 列出经 adb 识别的 USB 设备（供自检与取证脚本 grep）。
        if (args.firstOrNull() == "--usb") {
            runUsbCommand(args.drop(1))
            return
        }
        // T05762：PC 作为接收端（Android → PC）。headless 1 只收流统计，供 soak/脚本取证。
        if (args.firstOrNull() == "--receive") {
            runReceiver(args.drop(1))
            return
        }
        if (args.isNotEmpty()) {
            runCli(args)
            return
        }
        SwingUtilities.invokeLater {
            // T08621：FlatLaf 必须先于任何 Swing 组件安装，否则已创建控件的 UI 委托不会切换。
            PcTheme.install()
            val frame = PcSenderFrame()
            frame.isVisible = true
            frame.showOnboardingIfNeeded()
        }
    }

    /**
     * `--check-update`：只查不做，把结论打到 stdout。
     *
     * 菜单是 Swing 的，自动化测不到；这条通道让「内置仓库地址可用、解析口径正确」
     * 能在发版后用一条命令验证，也能被安装后的自检脚本调用。
     *
     * 输出一律 ASCII：Windows 控制台按 GBK 解码 JDK 的 UTF-8 输出，中文会变成乱码，
     * 而这段文本的用途恰好是被脚本 grep。
     */
    private fun runUpdateCheck() {
        val version = PcVersionFile.current()
        println("airmirror-pc version=${version ?: "(dev)"}")
        if (version.isNullOrBlank()) {
            println("AIRMIRROR_PC_UPDATE_SKIP no VERSION file (dev run)")
            return
        }
        when (val result = PcUpdateChecker(UrlHttpText(), version).check()) {
            is PcUpdateResult.UpToDate ->
                println("AIRMIRROR_PC_UPDATE_UP_TO_DATE version=$version")
            is PcUpdateResult.Failed -> {
                val code = when (result.reason) {
                    PcUpdateChecker.NETWORK_ERROR -> "network"
                    PcUpdateChecker.NO_PC_ASSET -> "no-pc-asset"
                    else -> "other"
                }
                println("AIRMIRROR_PC_UPDATE_FAIL reason=$code")
                kotlin.system.exitProcess(2)
            }
            is PcUpdateResult.Available ->
                println(
                    "AIRMIRROR_PC_UPDATE_AVAILABLE version=$version tag=${result.release.tag} " +
                        "asset=${result.release.asset.name} size=${result.release.asset.sizeBytes} " +
                        "url=${result.release.asset.url}",
                )
        }
    }

    /** 安装脚本用的无界面自检：只验证打包进去的运行时与 jar，不启动 UI。 */
    private fun runSelfCheck() {        try {
            listOf(
                "io.github.wangnan05563.airmirror.protocol.Protocol",
                "io.github.wangnan05563.airmirror.pairing.PairingLink",
                "com.google.zxing.Result",
                "com.github.sarxos.webcam.Webcam",
                "kotlin.Unit",
            ).forEach { Class.forName(it, false, Main::class.java.classLoader) }
            println(
                "AIRMIRROR_PC_SELF_CHECK_OK version=${System.getProperty("java.version")} " +
                    "java_home=${System.getProperty("java.home")} os=${System.getProperty("os.name")} " +
                    "arch=${System.getProperty("os.arch")}",
            )
        } catch (t: Throwable) {
            println("AIRMIRROR_PC_SELF_CHECK_FAIL ${t.javaClass.simpleName}: ${t.message}")
            kotlin.system.exitProcess(1)
        }
    }

    /**
     * PC 作为接收端（T05762）：`java -jar airmirror-pc.jar --receive port 41523 seconds 120`。
     * 投屏码打在 `[code]` 行，手机用手输 IP+码即可连；`headless 1` 只收流统计、不建窗口（供脚本用）。
     * `p2a 1` 额外承担 P2A 控制器（授权后窗口可反向控制），`metrics-file` 落机器可读指标供 soak 读取。
     * `p2a-soak <hz>` 授权后按固定频率发真实 tap（无人值守 soak 的输入驱动），`0`/缺省关闭。
     */
    private fun runReceiver(args: List<String>) {
        val options = args.chunked(2).filter { it.size == 2 }.associate { it[0].removePrefix("--") to it[1] }
        val seconds = options["seconds"]?.toLongOrNull() ?: 0L
        val engine = PcReceiveEngine(
            port = options["port"]?.toIntOrNull() ?: PcReceiveEngine.DEFAULT_PORT,
            deviceName = options["name"]?.takeIf { it.isNotBlank() } ?: PcReceiveEngine.defaultDeviceName(),
            ceiling = PcReceiveEngine.Ceiling(
                width = options["width"]?.toIntOrNull() ?: 1920,
                height = options["height"]?.toIntOrNull() ?: 1080,
                fps = options["fps"]?.toIntOrNull() ?: 30,
                bitRateKbps = options["bitrate"]?.toIntOrNull() ?: 8_000,
            ),
            headless = options["headless"] == "1" || options["headless"] == "true",
            advertise = options["advertise"] != "0",
            p2a = options["p2a"] == "1" || options["p2a"] == "true",
            p2aHomeOnce = options["p2a-home"] == "1" || options["p2a-home"] == "true",
            p2aSoakHz = options["p2a-soak"]?.toIntOrNull() ?: 0,
            metricsFile = options["metrics-file"]?.takeIf { it.isNotBlank() },
        )
        // T09278：--usb auto|manual|file 打开 USB 直连投屏宿主（插线即自动/手动识别、adb reverse、拉起手机投屏）。
        val usbRequested = options.containsKey("usb")
        val usbBehavior = UsbConnectBehavior.fromCli(options["usb"])
        if (usbRequested && usbBehavior == null) {
            println("[error] --usb 只支持 auto / manual / file")
            kotlin.system.exitProcess(2)
        }
        Runtime.getRuntime().addShutdownHook(Thread { println(engine.summary()); runCatching { engine.close() } })
        try {
            engine.start()
        } catch (t: Throwable) {
            println("[error] ${t.javaClass.simpleName}: ${t.message}")
            println("提示：Windows 防火墙首次会弹窗询问，需要允许入站；被拦时可用手机 USB 走 adb reverse tcp:${engine.listeningPort} tcp:${engine.listeningPort}")
            kotlin.system.exitProcess(1)
        }
        println("提示：手机「投屏到电脑」填本机 IPv4 与上面的码；首次连接需在防火墙弹窗点「允许访问」。")
        var usbController: UsbHostController? = null
        if (usbBehavior != null) {
            if (options["headless"] == "1" || options["headless"] == "true") engine.showPairingPage = false
            val adbPath = options["adb"] ?: AdbLocator.locate()
            val provider = object : UsbHostController.ReceiverProvider {
                override fun ensureReceiver(): Boolean = true
                override fun receiverPort(): Int = engine.listeningPort
                override fun currentCode(): String = engine.currentPairingCode()
                override fun stopActiveSession(reason: String) {
                    engine.stopActiveSession(reason)
                }
            }
            val controller = UsbHostController(
                receiverProvider = provider,
                onStatus = { status -> println("[usb] phase=${status.phase} text=${status.displayText()}") },
                onLog = { line -> println(line) },
                initialBehavior = usbBehavior,
                adbPath = adbPath,
            )
            usbController = controller
            engine.acceptSession = { session -> controller.acceptsPeer(session.peerName) }
            engine.onSessionOpened = { session -> controller.onHostSessionOpened(session.peerName) }
            engine.onSessionClosed = { session -> controller.onHostSessionClosed(session.peerName) }
            controller.start()
            Runtime.getRuntime().addShutdownHook(Thread { runCatching { controller.close() } })
        }
        val deadline = if (seconds <= 0L) Long.MAX_VALUE else System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < deadline) {
            Thread.sleep(500L)
        }
        runCatching { usbController?.close() }
        println(engine.summary())
        engine.close()
    }

    /**
     * T09278：`--usb list [--adb <path>]` —— 列出当前经 adb 识别的 USB 设备（状态、厂商、型号、系统、
     * 是否具备 USB 投屏条件）。输出为可 grep 的 `[usb]` 行，不弹窗口、不改任何状态。
     */
    private fun runUsbCommand(args: List<String>) {
        val options = args.toList().chunked(2)
            .filter { it.size == 2 && it[0].startsWith("--") }
            .associate { it[0].removePrefix("--") to it[1] }
        val adbPath = options["adb"] ?: AdbLocator.locate()
        println("[usb] adb=${adbPath ?: "not-found"}")
        if (adbPath == null) {
            println("[usb] summary devices=0 eligible=0 reason=adb-not-found")
            kotlin.system.exitProcess(2)
        }
        val client = AdbClient(adbPath)
        val listed = client.listDevices()
        if (!listed.ok) {
            val why = listed.stderr.ifBlank { "exit=${listed.exitCode}" }
            println("[usb] error=${why.lineSequence().firstOrNull().orEmpty()}")
            println("[usb] summary devices=0 eligible=0 reason=adb-devices-failed")
            kotlin.system.exitProcess(2)
        }
        val devices = AdbDeviceParser.parseDevices(listed.stdout).filter { !it.isNetwork }
        val transport = AdbUsbTransport(client)
        var eligible = 0
        for (device in devices) {
            if (device.state == AdbDeviceState.DEVICE) {
                val desc = transport.probe(device)
                if (desc != null) {
                    if (desc.castingCapable) eligible++
                    val reason = if (desc.unsupportedReason.isNotBlank()) " reason=\"${desc.unsupportedReason}\"" else ""
                    println(
                        "[usb] device serial=${device.serial} state=${device.state.raw} " +
                            "vendor=\"${desc.vendor}\" model=\"${desc.model}\" system=\"${desc.system}\" " +
                            "casting=${desc.castingCapable}$reason",
                    )
                    continue
                }
            }
            println(
                "[usb] device serial=${device.serial} state=${device.state.raw} " +
                    "model=\"${device.displayModel}\" casting=false",
            )
        }
        println("[usb] summary devices=${devices.size} eligible=$eligible")
    }

    private fun runDiscovery(args: List<String>) {
        val options = args.chunked(2).filter { it.size == 2 }.associate { it[0].removePrefix("--") to it[1] }
        val seconds = options["seconds"]?.toLongOrNull() ?: 5L
        val startedAt = System.nanoTime()
        val firstMs = java.util.concurrent.atomic.AtomicLong(-1)
        val seen = java.util.Collections.synchronizedSet(mutableSetOf<String>())
        val tailscaleSeen = java.util.concurrent.atomic.AtomicInteger(0)
        val discovery = MdnsDiscovery(
            onFound = { device ->
                seen += device.fingerprint
                val elapsed = (System.nanoTime() - startedAt) / 1_000_000
                if (firstMs.compareAndSet(-1, elapsed)) {
                    println("[found] ${device.name} ${device.host}:${device.port} fp=${device.fingerprint} first=${elapsed}ms")
                } else {
                    println("[found] ${device.name} ${device.host}:${device.port} fp=${device.fingerprint}")
                }
            },
            onLost = { println("[lost] $it") },
            onError = { println("[error] $it") },
        )
        println("mDNS 搜索 ${MdnsDiscovery.DEFAULT_SERVICE_TYPE} + Tailscale 节点，最长 ${seconds}s…")
        discovery.start()
        val tailscaleWorker = Thread({
            val tsDevices = runCatching { TailscaleDiscovery().scan() }.getOrElse { emptyList() }
            for (d in tsDevices) {
                tailscaleSeen.incrementAndGet()
                seen += "tailscale:${d.hostname}"
                val elapsed = (System.nanoTime() - startedAt) / 1_000_000
                if (firstMs.compareAndSet(-1, elapsed)) {
                    println("[found] ${d.hostname} ${d.host}:${d.port} fp=tailscale:${d.hostname} source=tailscale first=${elapsed}ms")
                } else {
                    println("[found] ${d.hostname} ${d.host}:${d.port} fp=tailscale:${d.hostname} source=tailscale")
                }
            }
        }, "airmirror-discovery-tailscale").apply { isDaemon = true; start() }
        Thread.sleep(seconds * 1_000)
        tailscaleWorker.join(1_500)
        discovery.stop()
        val first = firstMs.get()
        println("发现 ${seen.size} 台接收端（Tailscale ${tailscaleSeen.get()} 台）；首台耗时 ${if (first < 0) "未发现" else "${first}ms"}。")
    }

    private fun parseWindowHwnd(raw: String?): Long? = when {
        raw == null -> null
        raw.startsWith("0x", ignoreCase = true) -> raw.substring(2).toLongOrNull(16)
        else -> raw.toLongOrNull()
    }

    private fun parseCaptureMode(
        raw: String?,
        windowHwnd: Long?,
        windowTitle: String?,
    ): FfmpegCaptureEncoder.CaptureMode = when (raw?.lowercase()) {
        "wgc" -> FfmpegCaptureEncoder.CaptureMode.WINDOW_WGC
        "gdi" -> FfmpegCaptureEncoder.CaptureMode.WINDOW_GDIGRAB
        "desktop" -> FfmpegCaptureEncoder.CaptureMode.GDIGRAB
        "auto", null -> when {
            windowHwnd != null -> FfmpegCaptureEncoder.CaptureMode.WINDOW_WGC
            windowTitle != null -> FfmpegCaptureEncoder.CaptureMode.WINDOW_GDIGRAB
            else -> FfmpegCaptureEncoder.CaptureMode.AUTO
        }
        else -> error("--capture 只支持 auto/wgc/gdi/desktop（auto=ddagrab 全 HD 真机实测 1920x1080@60 可稳持（600s 均值 60.0fps，T06870）；" +
            "gdi/desktop 抓整屏，1920x1080 桌面吞吐上限待复核（旧口径写约 15fps，2026-12-01 显式 gdi 腿实测 29.9fps，见 T06819）且与输出分辨率无关，高于上限会被自动夹住）")
    }

    private fun runCli(args: Array<String>) {
        val options = args.toList().chunked(2)
            .filter { it.size == 2 }
            .associate { it[0].removePrefix("--") to it[1] }
        val host = options["host"] ?: error("--host required")
        val port = options["port"]?.toIntOrNull() ?: 41523
        val code = options["code"] ?: ""
        val codeFile = options["code-file"]?.let { java.io.File(it) }
        val trusted = options["trusted"] == "1" || options["trusted"] == "true"
        if (code.isBlank() && codeFile == null && !trusted) error("--code 或 --code-file required（已配对设备可加 --trusted 1 免码直连）")
        // T06925：接收端静默窗跨过投屏码有效期时，发送端必须能在同一进程里换码再试。
        // 每次重连都重新读文件，测试/自动化只需要改文件，不必重启进程。
        val codeProvider: (() -> String)? = codeFile?.let { file ->
            {
                runCatching { file.readText().trim() }.getOrNull() ?: ""
            }
        }
        val width = options["width"]?.toIntOrNull() ?: 1920
        val height = options["height"]?.toIntOrNull() ?: 1080
        val fps = options["fps"]?.toIntOrNull() ?: 30
        val bitrate = options["bitrate"]?.toIntOrNull() ?: 8000
        val name = options["name"] ?: DEFAULT_DEVICE_NAME
        // T08698：无界面联调需要显式打开被控/文本/剪贴板授权，默认仍全关，与 GUI 口径一致。
        val allowControl = options["allow-control"] == "1" || options["allow-control"] == "true"
        val allowTextInput = options["allow-text-input"] == "1" || options["allow-text-input"] == "true"
        val allowClipboardSync = options["allow-clipboard-sync"] == "1" || options["allow-clipboard-sync"] == "true"
        val auditDir = options["audit-dir"]?.takeIf { it.isNotBlank() }?.let { path -> java.io.File(path) }
        val deviceIdOverride = options["device-id"]?.trim()?.takeIf { it.isNotEmpty() }
        val bindAddress = options["bind-address"]?.trim()?.takeIf { it.isNotEmpty() }
        val audio = options["audio"]?.toBooleanStrictOrNull() ?: true
        val volume = options["volume"]?.toIntOrNull() ?: 100
        val profileStore = AudioProfileStore()
        val storedProfile = profileStore.load()
        val audioRate = options["audio-rate"]?.toIntOrNull() ?: storedProfile.sampleRate
        val audioChannels = options["audio-channels"]?.toIntOrNull() ?: storedProfile.channels
        val audioBitrate = options["audio-bitrate"]?.toIntOrNull() ?: storedProfile.bitRateKbps
        val audioProfile = AudioProfile.of(audioRate, audioChannels, audioBitrate) ?: error(
            "音频档位不合法：$audioRate Hz / $audioChannels 声道 / $audioBitrate kbps。" +
                "采样率需在 AAC 采样率表内，声道 1 或 2，码率 ${AudioProfile.MIN_BIT_RATE_KBPS}" +
                "–${AudioProfile.MAX_BIT_RATE_KBPS}kbps",
        )
        // 只有显式传参才写回：临时试验不应把用户长期保存的档位改掉。
        if (listOf("audio-rate", "audio-channels", "audio-bitrate").any { options.containsKey(it) }) {
            profileStore.save(audioProfile)
        }
        val windowHwnd = parseWindowHwnd(options["window-hwnd"])
        val windowTitle = options["window-title"]
        if (windowHwnd != null && windowTitle != null) {
            error("--window-hwnd 与 --window-title 只能二选一")
        }
        options["wgc-helper"]?.takeIf { it.isNotBlank() }?.let {
            System.setProperty("airmirror.wgcHelper", it)
        }
        val captureMode = parseCaptureMode(options["capture"], windowHwnd, windowTitle)
        if (captureMode == FfmpegCaptureEncoder.CaptureMode.WINDOW_WGC && windowHwnd == null) {
            error("--capture wgc 需要 --window-hwnd（WGC 只按 HWND 捕获，title 仅用于 GDI 回退）")
        }
        val sender = SenderEngine(
            SenderEngine.Config(
                host, port, code, name, width, height, fps, bitrate,
                audioEnabled = audio, volumePercent = volume,
                audioProfile = audioProfile,
                captureMode = captureMode,
                windowHwnd = windowHwnd ?: 0L,
                windowTitle = windowTitle,
                codeProvider = codeProvider,
                allowEmptyCredential = trusted,
                deviceId = deviceIdOverride,
                bindAddress = bindAddress,
                allowControl = allowControl,
                allowTextInput = { allowTextInput },
                allowClipboardSync = { allowClipboardSync },
                auditDir = auditDir,
            ),
            onStatus = { println("[status] $it") },
            onStats = { println("[stats] frames=${it.frames} fps=${"%.1f".format(it.fps)} req=$fps ${it.label()}") },
        )
        println("[status] 请求档 ${width}x$height@$fps 采集档 $captureMode（实际出帧率见 [stats] 的 fps=/req= 对照）")
        if (allowControl && (options["auto-allow-control"] == "1" || options["auto-allow-control"] == "true")) {
            sender.controlRequestHandler = { _, _, respond -> respond(PcControlDecision.ALLOW) }
        }
        sender.start()
        Runtime.getRuntime().addShutdownHook(Thread { sender.stop() })
        Thread.sleep(Long.MAX_VALUE)
    }
}
