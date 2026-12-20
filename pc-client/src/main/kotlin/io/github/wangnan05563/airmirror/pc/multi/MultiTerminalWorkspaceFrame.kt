package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.PairedDeviceStore
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.event.WindowAdapter
import java.awt.event.WindowEvent
import java.util.concurrent.ConcurrentHashMap
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JTextField
import javax.swing.SwingUtilities
import javax.swing.Timer
import javax.swing.WindowConstants

/**
 * T09212：多终端控制生产窗口。
 *
 * 从 PC 主窗口「多终端控制」进入，注入真实设备池、会话管理器、AMRC Socket 传输与解码管线；
 * 每台终端独立授权、独立视频帧解码；工作区画质档位变化会真实应用到解码器与发送端上限。
 *
 * [deviceCandidates] 允许主窗口复用已有的 mDNS 发现列表；未提供时回退到 [PairedDeviceStore]。
 */
class MultiTerminalWorkspaceFrame(
    private val pairedStore: PairedDeviceStore = PairedDeviceStore(),
    private val deviceCandidates: ((TerminalPoolModel) -> List<TerminalCandidate>)? = null,
    private val onRefreshDiscovery: () -> Unit = {},
    private val pairingCode: () -> String = { "" },
    private val pool: TerminalPoolModel = TerminalPoolModel(),
) : JFrame("AirMirror 多终端控制") {

    private val codeField = JTextField(6).apply {
        toolTipText = "当前投屏码：用于连接各台 Android 被控端（每台独立握手与授权）"
    }
    private val connectAllButton = JButton("连接全部").apply {
        name = "workspace-connect-all"
        toolTipText = "逐台建立独立 AMRC Socket 会话；单台失败不影响其他终端"
    }
    private val authorizeAllButton = JButton("逐台请求授权").apply {
        name = "workspace-authorize-all"
        toolTipText = "已连接终端逐台发送控制授权请求，每台独立 requestId/nonce"
    }
    private val statusLabel = JLabel("多终端控制 · 每台终端独立会话").apply {
        font = font.deriveFont(12f)
    }
    private val hubCodeLabel = JLabel("本机投屏码：------").apply {
        name = "hub-pairing-code"
        font = font.deriveFont(12f)
    }

    private val activeTransports = ConcurrentHashMap<String, AmrcTerminalTransport>()
    private val incomingTransports = ConcurrentHashMap<String, AmrcTerminalTransport>()
    private val sessionManager: TerminalSessionManager
    private val gestureController: BroadcastGestureController
    private val layoutController: WorkspaceLayoutController
    private val hub: MultiTerminalReceiveHub
    private val hubTimer: Timer?
    val workspaceView: MultiTerminalWorkspaceView

    private var viewRef: MultiTerminalWorkspaceView? = null
    private var managerRef: TerminalSessionManager? = null

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        minimumSize = Dimension(960, 640)
        size = Dimension(1280, 820)

        val widthProvider = { width.coerceAtLeast(1) }
        val controller = WorkspaceLayoutController(pool, windowWidth = widthProvider)
        layoutController = controller

        lateinit var manager: TerminalSessionManager
        manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry: TerminalEntry ->
                val incoming = incomingTransports.remove(entry.deviceId)
                val transport = incoming ?: AmrcTerminalTransport.connect(
                    entry = entry,
                    deviceName = "AirMirror PC",
                    credential = codeField.text.trim(),
                    onControlPayload = { payload -> managerRef?.handleControlPayload(entry.deviceId, payload) },
                    onDisconnected = { reason -> managerRef?.onPeerDisconnected(entry.deviceId, reason) },
                    onFrame = { image -> viewRef?.showVideoFrame(entry.deviceId, image) },
                )
                activeTransports[entry.deviceId] = transport
                viewRef?.lastQualityPlan?.get(entry.deviceId)?.let { transport.applyQuality(it) }
                transport
            },
            preconditionsProvider = { TerminalPreconditions.ALL_READY },
        )
        sessionManager = manager
        managerRef = manager

        val gesture = BroadcastGestureController(
            pool = pool,
            sessions = manager,
            onNotice = { notice -> SwingUtilities.invokeLater { statusLabel.text = notice } },
        )
        gestureController = gesture

        val syncController = TabSyncController(
            pool = pool,
            sessions = manager,
            layoutController = controller,
            onNotice = { notice -> SwingUtilities.invokeLater { statusLabel.text = notice } },
        )

        val view = MultiTerminalWorkspaceView(
            pool = pool,
            controller = controller,
            onPrimaryAction = { deviceId, action -> handlePrimaryAction(deviceId, action) },
            syncController = syncController,
            deviceCandidateSource = {
                deviceCandidates?.invoke(pool)
                    ?: TerminalCandidateCatalog.from(pairedStore.load(), emptyList(), pool.entries())
            },
            onRefreshDiscovery = onRefreshDiscovery,
            gestureController = gesture,
            onSyncNotice = { notice -> SwingUtilities.invokeLater { statusLabel.text = notice } },
            sessionManager = manager,
            onQualityPlanChanged = { plan, _ -> applyQualityPlan(plan) },
        )
        workspaceView = view
        viewRef = view

        if (pairingCode().isNotBlank()) codeField.text = pairingCode()
        val receiveHub = MultiTerminalReceiveHub(
            onIncoming = { descriptor, transport -> handleIncoming(descriptor, transport) },
            onError = { message -> SwingUtilities.invokeLater { statusLabel.text = message } },
        ).apply {
            onPeerControl = { deviceId, payload -> managerRef?.handleControlPayload(deviceId, payload) }
            onPeerDisconnected = { deviceId, reason -> managerRef?.onPeerDisconnected(deviceId, reason) }
            onPeerFrame = { deviceId, image -> viewRef?.showVideoFrame(deviceId, image) }
        }
        hub = receiveHub
        val hubStarted = receiveHub.start()
        var shownCode = receiveHub.currentCode()
        hubCodeLabel.text = if (hubStarted) {
            "本机投屏码：$shownCode · 端口 ${receiveHub.listeningPort}"
        } else {
            "多终端接收端未启动（端口 ${receiveHub.listeningPort} 占用）"
        }
        hubTimer = Timer(1_000) {
            val latest = receiveHub.currentCode()
            if (latest != shownCode) {
                shownCode = latest
                hubCodeLabel.text = "本机投屏码：$latest · 端口 ${receiveHub.listeningPort}"
            }
        }.apply {
            isRepeats = true
            start()
        }

        connectAllButton.addActionListener { connectAllAsync() }
        authorizeAllButton.addActionListener {
            statusLabel.text = "正在逐台请求控制授权…"
            val results = manager.requestControlAll()
            statusLabel.text = "已请求 ${results.values.count { it }} 台，其余需先连接"
            view.refresh()
        }

        val toolbar = JPanel(FlowLayout(FlowLayout.LEFT, 8, 4)).apply {
            border = BorderFactory.createEmptyBorder(6, 8, 0, 8)
            add(JLabel("投屏码"))
            add(codeField)
            add(connectAllButton)
            add(authorizeAllButton)
            add(hubCodeLabel)
            add(statusLabel)
        }
        contentPane.layout = BorderLayout()
        contentPane.add(toolbar, BorderLayout.NORTH)
        contentPane.add(view, BorderLayout.CENTER)

        addWindowListener(object : WindowAdapter() {
            override fun windowClosing(e: WindowEvent?) {
                shutdown()
            }

            override fun windowClosed(e: WindowEvent?) {
                shutdown()
            }
        })
    }

    /** 入站 Android 被控端认证通过：自动入池并走同一套会话管理器连接。 */
    private fun handleIncoming(descriptor: TerminalDescriptor, transport: AmrcTerminalTransport) {
        val deviceId = descriptor.deviceId
        val existing = pool.get(deviceId)
        if (existing != null && existing.sessionState in LIVE_STATES) {
            runCatching { transport.close() }
            SwingUtilities.invokeLater { statusLabel.text = "终端 ${descriptor.name} 已有活动会话，忽略重复连接" }
            return
        }
        if (existing == null) {
            when (val added = pool.add(descriptor)) {
                is AddTerminalResult.Rejected -> {
                    runCatching { transport.close() }
                    SwingUtilities.invokeLater { statusLabel.text = "终端 ${descriptor.name} 入池被拒：${added.reason}" }
                    return
                }
                else -> Unit
            }
        }
        incomingTransports[deviceId] = transport
        SwingUtilities.invokeLater {
            statusLabel.text = "终端 ${descriptor.name} 已完成 AMRC 握手，正在建立会话…"
            workspaceView.refresh()
        }
        Thread({
            val result = runCatching { sessionManager.connect(deviceId) }.getOrNull()
            if (result !is SessionConnectResult.Connected) {
                incomingTransports.remove(deviceId, transport)
                runCatching { transport.close() }
            }
            SwingUtilities.invokeLater {
                statusLabel.text = if (result is SessionConnectResult.Connected) {
                    "终端 ${descriptor.name} 已入池（只读），请点击「逐台请求授权」"
                } else {
                    "终端 ${descriptor.name} 会话建立失败"
                }
                workspaceView.refresh()
            }
        }, "airmirror-hub-connect-$deviceId").apply { isDaemon = true }.start()
    }

    private fun handlePrimaryAction(deviceId: String, action: TerminalPrimaryAction) {
        when (action) {
            TerminalPrimaryAction.CONNECT, TerminalPrimaryAction.RETRY -> connectAsync(deviceId)
            TerminalPrimaryAction.REQUEST_CONTROL, TerminalPrimaryAction.REAUTHORIZE -> {
                val sent = sessionManager.requestControl(deviceId)
                statusLabel.text = if (sent) "已发送控制授权请求：$deviceId" else "无法发送请求：终端不在只读态或未连接"
                workspaceView.refresh()
            }
            else -> Unit
        }
    }

    private fun connectAllAsync() {
        connectAllButton.isEnabled = false
        statusLabel.text = "正在逐台连接并握手…"
        Thread({
            val results = runCatching { sessionManager.connectAll() }
                .getOrElse { error ->
                    SwingUtilities.invokeLater {
                        statusLabel.text = "连接失败：${error.message ?: error.javaClass.simpleName}"
                        connectAllButton.isEnabled = true
                    }
                    return@Thread
                }
            val connected = results.values.count { it is SessionConnectResult.Connected }
            SwingUtilities.invokeLater {
                statusLabel.text = "连接完成：$connected/${results.size} 台已建立会话，可逐台请求授权"
                connectAllButton.isEnabled = true
                workspaceView.refresh()
            }
        }, "airmirror-multi-connect").apply { isDaemon = true }.start()
    }

    private fun connectAsync(deviceId: String) {
        statusLabel.text = "正在连接 $deviceId…"
        Thread({
            val result = runCatching { sessionManager.connect(deviceId) }.getOrNull()
            SwingUtilities.invokeLater {
                statusLabel.text = when (result) {
                    SessionConnectResult.Connected -> "$deviceId 已建立会话，等待控制授权"
                    is SessionConnectResult.Rejected -> "$deviceId 连接失败：${result.missing.joinToString("、")}"
                    null -> "$deviceId 连接异常"
                }
                workspaceView.refresh()
            }
        }, "airmirror-multi-connect-$deviceId").apply { isDaemon = true }.start()
    }

    /** 画质计划生效：真实更新每台传输的解码器档位，并下发发送端分辨率/帧率/码率上限。 */
    private fun applyQualityPlan(plan: Map<String, StreamQuality>) {
        for ((deviceId, quality) in plan) {
            val transport = activeTransports[deviceId] ?: continue
            runCatching { transport.applyQuality(quality) }
        }
    }

    /** 测试/退出时释放所有真实 Socket 与会话。 */
    fun shutdown() {
        runCatching { hubTimer?.stop() }
        runCatching { hub.close() }
        runCatching { sessionManager.closeAll() }
        for (transport in incomingTransports.values) {
            runCatching { transport.close() }
        }
        incomingTransports.clear()
        for (transport in activeTransports.values) {
            runCatching { transport.close() }
        }
        activeTransports.clear()
        runCatching { gestureController.dispose() }
    }

    private companion object {
        val LIVE_STATES = setOf(
            TerminalSessionState.CONNECTING,
            TerminalSessionState.READ_ONLY,
            TerminalSessionState.REQUESTING,
            TerminalSessionState.ACTIVE,
        )
    }
}