package io.github.wangnan05563.airmirror.pc.usb

import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/**
 * T09278：把 adb 轮询、USB 状态机与主机接收端接到一起的宿主控制器。
 * GUI（主窗口 USB 状态指示 + 开始按钮）与 CLI（`--receive --usb auto`）共用同一套逻辑。
 *
 * 线程模型：所有可能阻塞的 adb/USB 状态机操作都串行提交到单独的 [usbIoExecutor]，
 * 主窗口 EDT 只做 submit，不会因为 `adb shell` 卡住 UI；PcReceiveEngine 的会话回调
 * 也进入同一队列，与 startManual/stopManual/onPoll 保持严格顺序。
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

    private val closed = AtomicBoolean(false)
    private val usbIoExecutor = Executors.newSingleThreadExecutor { task ->
        Thread(task, "airmirror-usb-io").apply { isDaemon = true }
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

    @Volatile
    private var currentBehavior: UsbConnectBehavior = initialBehavior ?: settings?.behavior() ?: UsbConnectBehavior.MANUAL_CONFIRM

    private val monitor: AdbUsbMonitor? = adbPath?.let { path ->
        AdbUsbMonitor(
            adbPath = path,
            runner = runner,
            intervalMs = monitorIntervalMs,
            onPoll = { devices, now ->
                submit {
                    coordinator.onDevices(devices, now)
                    coordinator.tick(now)
                }
            },
        )
    }

    private fun submit(task: () -> Unit): Boolean {
        if (closed.get()) return false
        return try {
            usbIoExecutor.execute {
                if (closed.get()) return@execute
                runCatching { task() }.onFailure { e ->
                    onLog("[usb] 后台任务异常 ${e.javaClass.simpleName}: ${e.message}")
                }
            }
            true
        } catch (_: RejectedExecutionException) {
            false
        }
    }

    fun start() {
        if (closed.get()) return
        if (adbPath == null) {
            // 无 adb 纯本地提示，不涉及子进程，保持同步以便界面立即显示不可用原因。
            coordinator.markUnavailable("未检测到 adb，请安装 Android Platform Tools 并开启手机的 USB 调试")
            onLog("[usb] 未找到 adb（可设置环境变量 ANDROID_HOME 或 AIRMIRROR_ADB）")
            return
        }
        onLog("[usb] adb=$adbPath 行为=${currentBehavior.label}")
        monitor?.start()
    }

    fun status(): UsbCastStatus = coordinator.status()

    fun behavior(): UsbConnectBehavior = currentBehavior

    /** 仅供线程安全的会话准入过滤：把当前 USB 状态机期望连接的手机型号暴露给接收端。 */
    fun acceptsPeer(peer: String): Boolean = coordinator.acceptsPeer(peer)

    fun setBehavior(behavior: UsbConnectBehavior) {
        currentBehavior = behavior
        // 持久化由设置菜单/UsbConnectionSettingsController 负责；这里只切换运行期状态机，避免重复写盘。
        submit { coordinator.setBehavior(behavior) }
    }

    fun startManual(): Boolean = submit { coordinator.startManual() }

    fun stopManual() {
        submit { coordinator.stopManual() }
    }

    fun onHostSessionOpened(peer: String) {
        submit { coordinator.onHostSessionOpened(peer) }
    }

    fun onHostSessionClosed(peer: String) {
        submit { coordinator.onHostSessionClosed(peer) }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        monitor?.close()
        try {
            // 关闭前已接受的 USB 任务因 closed 跳过；这里排队执行一次状态机收尾（停会话/force-stop/remove reverse）。
            usbIoExecutor.execute {
                runCatching { coordinator.shutdown() }.onFailure { e ->
                    onLog("[usb] 关闭收尾异常 ${e.javaClass.simpleName}: ${e.message}")
                }
            }
        } catch (_: RejectedExecutionException) {
            // executor 已关闭，无需再收尾。
        }
        usbIoExecutor.shutdown()
        val waitMs = if (SwingUtilities.isEventDispatchThread()) 150L else 5_000L
        try {
            usbIoExecutor.awaitTermination(waitMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    companion object {
        const val DEFAULT_MONITOR_INTERVAL_MS = 1_500L
    }
}