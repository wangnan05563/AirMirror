package io.github.wangnan05563.airmirror.pc.usb

/**
 * T09278：把 adb 轮询、USB 状态机与主机接收端接到一起的宿主控制器。
 * GUI（主窗口 USB 状态指示 + 开始按钮）与 CLI（`--receive --usb auto`）共用同一套逻辑。
 */
class UsbHostController(
    private val receiverProvider: ReceiverProvider,
    private val onStatus: (UsbCastStatus) -> Unit,
    private val onLog: (String) -> Unit,
    private val settings: UsbConnectionSettingsController? = null,
    initialBehavior: UsbConnectBehavior? = null,
    private val adbPath: String? = AdbLocator.locate(),
    private val runner: AdbRunner = ProcessAdbRunner(),
    private val monitorIntervalMs: Long = DEFAULT_MONITOR_INTERVAL_MS,
    connectTimeoutMs: Long = UsbCastCoordinator.DEFAULT_CONNECT_TIMEOUT_MS,
) : AutoCloseable {

    /** 主机侧接收端适配：由 GUI/CLI 各自实现「按需启动接收引擎」或复用已启动的引擎。 */
    interface ReceiverProvider {
        fun ensureReceiver(): Boolean
        fun receiverPort(): Int
        fun currentCode(): String
        fun stopActiveSession(reason: String)
    }

    private val coordinator = UsbCastCoordinator(
        host = object : UsbCastCoordinator.Host {
            override fun ensureReceiver(): Boolean = receiverProvider.ensureReceiver()
            override fun receiverPort(): Int = receiverProvider.receiverPort()
            override fun currentCode(): String = receiverProvider.currentCode()
            override fun stopActiveSession(reason: String) = receiverProvider.stopActiveSession(reason)
        },
        transport = adbPath?.let { AdbUsbTransport(AdbClient(it, runner)) } ?: object : UsbCastCoordinator.Transport {
            override fun probe(device: AdbDevice): UsbDeviceDescriptor? = null
            override fun setupReverse(serial: String, port: Int): Boolean = false
            override fun removeReverse(serial: String, port: Int) = Unit
            override fun launchSender(serial: String, host: String, port: Int, credential: String): Boolean = false
            override fun forceStopSender(serial: String) = Unit
        },
        initialBehavior = initialBehavior ?: settings?.behavior() ?: UsbConnectBehavior.MANUAL_CONFIRM,
        connectTimeoutMs = connectTimeoutMs,
        onStatus = onStatus,
        onLog = onLog,
    )

    private val monitor: AdbUsbMonitor? = adbPath?.let { path ->
        AdbUsbMonitor(
            adbPath = path,
            runner = runner,
            intervalMs = monitorIntervalMs,
            onPoll = { devices, now ->
                coordinator.onDevices(devices, now)
                coordinator.tick(now)
            },
        )
    }

    fun start() {
        if (adbPath == null) {
            coordinator.markUnavailable("未检测到 adb，请安装 Android Platform Tools 并开启手机的 USB 调试")
            onLog("[usb] 未找到 adb（可设置环境变量 ANDROID_HOME 或 AIRMIRROR_ADB）")
            return
        }
        onLog("[usb] adb=$adbPath 行为=${coordinator.behavior().label}")
        monitor?.start()
    }

    fun status(): UsbCastStatus = coordinator.status()

    fun behavior(): UsbConnectBehavior = coordinator.behavior()

    fun setBehavior(behavior: UsbConnectBehavior) {
        settings?.setBehavior(behavior)
        coordinator.setBehavior(behavior)
    }

    fun startManual(): Boolean = coordinator.startManual()

    fun stopManual() {
        coordinator.stopManual()
    }

    fun onHostSessionOpened(peer: String) {
        coordinator.onHostSessionOpened(peer)
    }

    fun onHostSessionClosed(peer: String) {
        coordinator.onHostSessionClosed(peer)
    }

    override fun close() {
        monitor?.close()
        coordinator.shutdown()
    }

    companion object {
        const val DEFAULT_MONITOR_INTERVAL_MS = 1_500L
    }
}