package io.github.wangnan05563.airmirror.pc.usb

/** USB 投屏在主机侧的状态机阶段。 */
enum class UsbCastPhase {
    IDLE,
    UNAVAILABLE,
    DEVICE_NOT_READY,
    UNSUPPORTED,
    FILE_ONLY,
    READY,
    CONNECTING,
    CASTING,
    STOPPED,
    FAILED,
}

/**
 * 主界面 USB 状态指示与动作按钮的唯一数据源。
 * [displayText] 直接用于主窗口状态条文案；[canStart]/[canStop] 决定「开始/重试/停止 USB 投屏」按钮形态。
 */
data class UsbCastStatus(
    val phase: UsbCastPhase,
    val serial: String = "",
    val deviceName: String = "",
    val message: String = "",
    val canStart: Boolean = false,
    val canStop: Boolean = false,
) {
    val isBusy: Boolean get() = phase == UsbCastPhase.CONNECTING || phase == UsbCastPhase.CASTING

    fun displayText(): String = when (phase) {
        UsbCastPhase.IDLE -> "USB 未连接"
        UsbCastPhase.UNAVAILABLE -> "USB 投屏不可用：$message"
        UsbCastPhase.DEVICE_NOT_READY -> "USB 已接入 $deviceName · $message"
        UsbCastPhase.UNSUPPORTED -> "USB 设备 $deviceName · 不支持投屏（$message）"
        UsbCastPhase.FILE_ONLY ->
            if (message.isBlank()) "USB 设备 $deviceName · 仅文件传输" else "USB 设备 $deviceName · $message"
        UsbCastPhase.READY -> "检测到 USB 设备 $deviceName · 点击「开始 USB 投屏」"
        UsbCastPhase.CONNECTING -> "USB 投屏连接中：$deviceName · $message"
        UsbCastPhase.CASTING ->
            if (message.isBlank()) "USB 投屏中：$deviceName" else "USB 投屏中：$deviceName · $message"
        UsbCastPhase.STOPPED -> "USB 投屏已停止" + if (message.isBlank()) "" else "：$message"
        UsbCastPhase.FAILED -> "USB 投屏失败：$message"
    }

    companion object {
        fun idle(): UsbCastStatus = UsbCastStatus(UsbCastPhase.IDLE)
    }
}

/**
 * T09278：USB 直连投屏的纯状态机与编排（无 Swing / 无进程依赖，便于单测与 CLI 复用）。
 *
 * 链路：usb 插入 → `adb devices -l` 识别（未授权/离线给明确指引）→ 读厂商/型号/系统并判断
 * 是否具备投屏条件 → 按设置的行为（自动投屏 / 手动确认 / 仅文件传输）→ `adb reverse` 建通道 →
 * `am start` 拉起手机端投屏页 → 手机确认录屏后经 USB 隧道连回 PC 接收端 → 进入 CASTING。
 * 拔出时立即停止会话并提示；等待超时自动重试一次，仍失败给出可重试的失败状态。
 *
 * 说明：Android 系统要求每次录屏都要用户在手机上确认（MediaProjection 授权），所以「自动投屏」
 * 自动完成的是通道建立与拉起投屏页，最后一步仍需手机点一次「立即开始」，这一点在状态文案里
 * 如实写成「等待手机确认录屏…」，不伪装成完全无感。
 */
class UsbCastCoordinator(
    private val host: Host,
    private val transport: Transport,
    initialBehavior: UsbConnectBehavior,
    private val now: () -> Long = System::currentTimeMillis,
    private val connectTimeoutMs: Long = DEFAULT_CONNECT_TIMEOUT_MS,
    private val onStatus: (UsbCastStatus) -> Unit = {},
    private val onLog: (String) -> Unit = {},
) {
    /** 主机侧接收端能力：按需启动监听、给出当前端口/投屏码、结束会话。 */
    interface Host {
        fun ensureReceiver(): Boolean
        fun receiverPort(): Int
        fun currentCode(): String
        fun stopActiveSession(reason: String)
    }

    /** adb 侧动作：探测设备、建/拆反向隧道、拉起/停止手机端投屏页。 */
    interface Transport {
        fun probe(device: AdbDevice): UsbDeviceDescriptor?
        fun setupReverse(serial: String, port: Int): Boolean
        fun removeReverse(serial: String, port: Int)
        fun launchSender(serial: String, host: String, port: Int, credential: String): Boolean
        fun forceStopSender(serial: String)
    }

    private val lock = Any()
    private var behavior: UsbConnectBehavior = initialBehavior
    @Volatile
    private var status: UsbCastStatus = UsbCastStatus.idle()
    /** 本次 USB 投屏期望连回来的手机型号（规范化小写）；未处于 USB 投屏流程时为 null。 */
    @Volatile
    private var expectedPeer: String? = null
    /** 已通过 peer 校验的当前会话型号；用于关闭回调归属判断。 */
    @Volatile
    private var activePeer: String? = null
    private var attached: List<AdbDevice> = emptyList()
    private val probes = HashMap<String, UsbDeviceDescriptor>()
    private val probeFailed = HashSet<String>()
    private var trackedSerial: String? = null
    private var connectDeadlineMs: Long = 0L
    private var castStartedMs: Long = 0L
    private var retriesLeft: Int = 0
    private var autoAttemptedSerial: String? = null
    private var peerMismatchLogged: Boolean = false

    fun behavior(): UsbConnectBehavior = synchronized(lock) { behavior }

    fun status(): UsbCastStatus = status

    /** adb 设备快照更新（每轮询一次）：处理插入、拔出、授权状态变化与自动/手动分支。 */
    fun onDevices(devices: List<AdbDevice>, atMs: Long = now()): UsbCastStatus = synchronized(lock) {
        attached = devices.filter { !it.isNetwork }
        val tracked = trackedSerial
        if (tracked != null && attached.none { it.serial == tracked }) {
            handleDetachLocked(tracked)
        }
        evaluateLocked(atMs, allowRestartFromError = false)
        status
    }

    /** 轮询心跳：只负责「等待手机确认录屏」超时判定；超时先自动重试一次，再失败。 */
    fun tick(atMs: Long = now()): UsbCastStatus = synchronized(lock) {
        if (status.phase == UsbCastPhase.CONNECTING && atMs >= connectDeadlineMs) {
            val desc = probes[status.serial]
            if (retriesLeft > 0 && desc != null) {
                retriesLeft--
                onLog("[usb] 等待手机确认录屏超时，自动重试一次 serial=${desc.serial}")
                startCastLocked(desc, atMs, isRetry = true, resetRetries = false)
            } else {
                val serial = desc?.serial ?: status.serial
                runCatching { host.stopActiveSession("usb_connect_timeout") }
                if (serial.isNotBlank()) {
                    runCatching { transport.forceStopSender(serial) }
                    val port = runCatching { host.receiverPort() }.getOrDefault(-1)
                    if (port > 0) runCatching { transport.removeReverse(serial, port) }
                }
                clearPeerBindingsLocked()
                connectDeadlineMs = 0L
                castStartedMs = 0L
                retriesLeft = 0
                publishLocked(
                    UsbCastStatus(
                        phase = UsbCastPhase.FAILED,
                        serial = desc?.serial ?: status.serial,
                        deviceName = desc?.displayName ?: status.deviceName,
                        message = "未收到手机画面：请在手机上允许录屏后点击重试",
                        canStart = canRestartLocked(),
                    ),
                )
                onLog("[usb] 等待手机画面超时 serial=${status.serial}")
            }
        }
        status
    }

    /** 无锁线程安全：PcReceiveEngine 的会话线程在握手后调用，只接受与当前 USB 期望型号一致的 peer。 */
    fun acceptsPeer(peer: String): Boolean {
        val normalized = normalizePeer(peer)
        if (normalized.isEmpty()) return false
        val expected = expectedPeer ?: return false
        return normalized == expected || normalized == activePeer
    }

    /** 设置界面切换行为后立即生效：必要时开始投屏、给出等待按钮或停止当前会话。 */
    fun setBehavior(next: UsbConnectBehavior, atMs: Long = now()): UsbCastStatus = synchronized(lock) {
        if (behavior == next) return status
        behavior = next
        onLog("[usb] USB 连接行为切换为「${next.label}」")
        if (next == UsbConnectBehavior.FILE_ONLY) {
            val wasBusy = status.isBusy
            val serial = status.serial.ifBlank { trackedSerial.orEmpty() }
            val port = runCatching { host.receiverPort() }.getOrDefault(-1)
            if (wasBusy) runCatching { host.stopActiveSession("usb_file_only") }
            if (wasBusy && serial.isNotBlank()) runCatching { transport.forceStopSender(serial) }
            if (serial.isNotBlank() && port > 0) runCatching { transport.removeReverse(serial, port) }
            clearPeerBindingsLocked()
            connectDeadlineMs = 0L
            castStartedMs = 0L
            retriesLeft = 0
            val desc = probes[status.serial]
            publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.FILE_ONLY,
                    serial = status.serial,
                    deviceName = desc?.displayName ?: status.deviceName,
                    message = if (wasBusy) "仅文件传输（已停止 USB 投屏）" else "仅文件传输",
                ),
            )
        } else {
            if (next == UsbConnectBehavior.AUTO_CAST) autoAttemptedSerial = null
            evaluateLocked(atMs, allowRestartFromError = true)
        }
        status
    }

    /** 主界面「开始 / 重试 USB 投屏」按钮。返回是否真的发起了投屏。 */
    fun startManual(atMs: Long = now()): Boolean = synchronized(lock) {
        if (behavior == UsbConnectBehavior.FILE_ONLY) return false
        if (status.phase == UsbCastPhase.CONNECTING || status.phase == UsbCastPhase.CASTING) return false
        val serial = trackedSerial ?: return false
        val pick = attached.firstOrNull { it.serial == serial } ?: return false
        if (pick.state != AdbDeviceState.DEVICE) return false
        val desc = probes[serial] ?: return false
        if (!desc.castingCapable) return false
        autoAttemptedSerial = serial
        val isRetry = status.phase == UsbCastPhase.FAILED || status.phase == UsbCastPhase.STOPPED
        startCastLocked(desc, atMs, isRetry = isRetry, resetRetries = true)
        true
    }

    /** 主界面「停止 USB 投屏」按钮：结束会话并回到可重新开始的状态。 */
    fun stopManual(): UsbCastStatus = synchronized(lock) {
        if (!status.isBusy) return status
        val serial = status.serial.ifBlank { trackedSerial.orEmpty() }
        val port = runCatching { host.receiverPort() }.getOrDefault(-1)
        runCatching { host.stopActiveSession("usb_user_stop") }
        // 手动停止必须同时收掉手机端采集服务与 reverse 隧道，否则页面上会残留“半连接”状态。
        if (serial.isNotBlank()) runCatching { transport.forceStopSender(serial) }
        if (serial.isNotBlank() && port > 0) runCatching { transport.removeReverse(serial, port) }
        clearPeerBindingsLocked()
        connectDeadlineMs = 0L
        castStartedMs = 0L
        retriesLeft = 0
        val desc = probes[status.serial]
        publishLocked(
            UsbCastStatus(
                phase = UsbCastPhase.STOPPED,
                serial = status.serial,
                deviceName = desc?.displayName ?: status.deviceName,
                message = "已停止，可重新开始",
                canStart = canRestartLocked(),
            ),
        )
        onLog("[usb] 用户停止 USB 投屏 serial=${status.serial}")
        status
    }

    /**
     * PC 接收端回调：一笔投屏会话握手授权成功。
     * 只接受「正在等待 USB 投屏且 peer 型号与当前 USB 设备一致」的会话，不劫持 Wi-Fi 会话或其它手机。
     */
    fun onHostSessionOpened(peer: String, atMs: Long = now()): UsbCastStatus = synchronized(lock) {
        if (status.phase != UsbCastPhase.CONNECTING) return status
        val expected = expectedPeer
        val normalized = normalizePeer(peer)
        if (expected == null || normalized != expected) {
            if (!peerMismatchLogged) {
                peerMismatchLogged = true
                onLog("[usb] 忽略不匹配的投屏会话 peer=$peer，期望=${expected ?: "无"}")
            }
            return status
        }
        activePeer = normalized
        peerMismatchLogged = false
        val elapsed = if (castStartedMs > 0L) (atMs - castStartedMs).coerceAtLeast(0L) else -1L
        val desc = probes[status.serial]
        publishLocked(
            UsbCastStatus(
                phase = UsbCastPhase.CASTING,
                serial = status.serial,
                deviceName = desc?.displayName ?: status.deviceName,
                message = if (elapsed >= 0L) "通道就绪 ${elapsed}ms" else "",
                canStop = true,
            ),
        )
        onLog("[usb] USB 投屏已建立 peer=$peer 用时=${elapsed}ms")
        status
    }

    /** PC 接收端回调：会话结束（手机主动停止 / 对端关闭）。只认当前已建立的 peer。 */
    fun onHostSessionClosed(peer: String, atMs: Long = now()): UsbCastStatus = synchronized(lock) {
        if (status.phase != UsbCastPhase.CASTING) return status
        val active = activePeer
        if (active == null || normalizePeer(peer) != active) return status
        activePeer = null
        val desc = probes[status.serial]
        publishLocked(
            UsbCastStatus(
                phase = UsbCastPhase.STOPPED,
                serial = status.serial,
                deviceName = desc?.displayName ?: status.deviceName,
                message = MSG_PHONE_STOPPED,
                canStart = canRestartLocked(),
            ),
        )
        onLog("[usb] USB 投屏会话结束 peer=$peer")
        status
    }

    /** 无 adb 或初始化失败时的明确提示（由控制器在启动阶段调用）。 */
    fun markUnavailable(reason: String): UsbCastStatus = synchronized(lock) {
        clearPeerBindingsLocked()
        publishLocked(UsbCastStatus(UsbCastPhase.UNAVAILABLE, message = reason))
        status
    }

    /** 宿主退出时的收尾：停掉进行中的会话并撤掉本端口反向映射，不在手机上留半连接。 */
    fun shutdown(): UsbCastStatus = synchronized(lock) {
        val serial = trackedSerial ?: status.serial.ifBlank { null }
        val wasBusy = status.isBusy
        val port = runCatching { host.receiverPort() }.getOrDefault(-1)
        if (serial != null) {
            if (wasBusy) {
                runCatching { host.stopActiveSession("usb_host_close") }
                runCatching { transport.forceStopSender(serial) }
            }
            if (port > 0) runCatching { transport.removeReverse(serial, port) }
        }
        clearPeerBindingsLocked()
        trackedSerial = null
        connectDeadlineMs = 0L
        castStartedMs = 0L
        retriesLeft = 0
        autoAttemptedSerial = null
        publishLocked(UsbCastStatus.idle())
        status
    }

    private fun evaluateLocked(atMs: Long, allowRestartFromError: Boolean) {
        val tracked = trackedSerial
        val pick = attached.firstOrNull { it.serial == tracked } ?: attached.firstOrNull()
        if (pick == null) {
            if (status.phase == UsbCastPhase.DEVICE_NOT_READY) publishLocked(UsbCastStatus.idle())
            return
        }
        if (pick.serial != tracked) {
            trackedSerial = pick.serial
            probes.remove(pick.serial)
            probeFailed.remove(pick.serial)
            autoAttemptedSerial = null
            retriesLeft = 0
            if (!status.isBusy) publishLocked(UsbCastStatus.idle())
        }
        val name = pick.displayModel
        when (pick.state) {
            AdbDeviceState.DEVICE -> Unit
            AdbDeviceState.UNAUTHORIZED -> {
                abortBusyForNotReadyLocked()
                publishLocked(
                    UsbCastStatus(
                        phase = UsbCastPhase.DEVICE_NOT_READY,
                        serial = pick.serial,
                        deviceName = name,
                        message = "请在手机上允许 USB 调试（勾选「一律允许」后重新插拔）",
                    ),
                )
                return
            }
            AdbDeviceState.OFFLINE -> {
                abortBusyForNotReadyLocked()
                publishLocked(
                    UsbCastStatus(
                        phase = UsbCastPhase.DEVICE_NOT_READY,
                        serial = pick.serial,
                        deviceName = name,
                        message = "设备离线，请重新插拔数据线",
                    ),
                )
                return
            }
            AdbDeviceState.NO_PERMISSIONS -> {
                abortBusyForNotReadyLocked()
                publishLocked(
                    UsbCastStatus(
                        phase = UsbCastPhase.DEVICE_NOT_READY,
                        serial = pick.serial,
                        deviceName = name,
                        message = "电脑没有 USB 访问权限，请检查 adb 驱动或 udev 规则",
                    ),
                )
                return
            }
            else -> {
                abortBusyForNotReadyLocked()
                publishLocked(
                    UsbCastStatus(
                        phase = UsbCastPhase.DEVICE_NOT_READY,
                        serial = pick.serial,
                        deviceName = name,
                        message = "当前状态（${pick.state.raw.ifBlank { "未知" }}）无法投屏，请回到正常系统后重新插拔",
                    ),
                )
                return
            }
        }
        val desc = probes[pick.serial] ?: if (probeFailed.contains(pick.serial)) {
            null
        } else {
            val probed = runCatching { transport.probe(pick) }.getOrNull()
            if (probed == null) {
                probeFailed.add(pick.serial)
                null
            } else {
                probes[pick.serial] = probed
                probed
            }
        }
        if (desc == null) {
            publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.FAILED,
                    serial = pick.serial,
                    deviceName = name,
                    message = "无法读取 USB 设备信息，请重新插拔数据线后重试",
                    canStart = canRestartLocked(),
                ),
            )
            return
        }
        if (!desc.castingCapable) {
            publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.UNSUPPORTED,
                    serial = pick.serial,
                    deviceName = desc.displayName,
                    message = desc.unsupportedReason,
                ),
            )
            return
        }
        val holdPhase = status.phase == UsbCastPhase.CONNECTING || status.phase == UsbCastPhase.CASTING ||
            (!allowRestartFromError && (status.phase == UsbCastPhase.FAILED || status.phase == UsbCastPhase.STOPPED))
        if (holdPhase) return
        when (behavior) {
            UsbConnectBehavior.FILE_ONLY -> publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.FILE_ONLY,
                    serial = pick.serial,
                    deviceName = desc.displayName,
                ),
            )
            UsbConnectBehavior.MANUAL_CONFIRM -> publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.READY,
                    serial = pick.serial,
                    deviceName = desc.displayName,
                    canStart = true,
                ),
            )
            UsbConnectBehavior.AUTO_CAST -> if (allowRestartFromError || autoAttemptedSerial != pick.serial) {
                autoAttemptedSerial = pick.serial
                startCastLocked(desc, atMs, isRetry = false, resetRetries = true)
            }
        }
    }

    private fun startCastLocked(desc: UsbDeviceDescriptor, atMs: Long, isRetry: Boolean, resetRetries: Boolean) {
        if (resetRetries) retriesLeft = 1
        expectedPeer = normalizePeer(desc.model)
        activePeer = null
        peerMismatchLogged = false
        if (!runCatching { host.ensureReceiver() }.getOrDefault(false)) {
            clearPeerBindingsLocked()
            publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.FAILED,
                    serial = desc.serial,
                    deviceName = desc.displayName,
                    message = "电脑端接收服务启动失败（端口被占用或权限不足）",
                    canStart = canRestartLocked(),
                ),
            )
            onLog("[usb] 接收端启动失败 serial=${desc.serial}")
            return
        }
        val port = host.receiverPort()
        if (isRetry) runCatching { transport.forceStopSender(desc.serial) }
        if (!runCatching { transport.setupReverse(desc.serial, port) }.getOrDefault(false)) {
            clearPeerBindingsLocked()
            publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.FAILED,
                    serial = desc.serial,
                    deviceName = desc.displayName,
                    message = "无法建立 USB 通道（adb reverse 失败，请检查 USB 调试授权）",
                    canStart = canRestartLocked(),
                ),
            )
            onLog("[usb] adb reverse 失败 serial=${desc.serial} port=$port")
            return
        }
        val code = runCatching { host.currentCode() }.getOrDefault("")
        if (!runCatching { transport.launchSender(desc.serial, USB_LOOPBACK_HOST, port, code) }.getOrDefault(false)) {
            // 拉起失败时回滚刚建立的 reverse 映射，避免手机端口残留指向无人监听的本地端口。
            runCatching { transport.removeReverse(desc.serial, port) }
            clearPeerBindingsLocked()
            publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.FAILED,
                    serial = desc.serial,
                    deviceName = desc.displayName,
                    message = "无法在手机上打开 AirMirror 投屏页（请确认已安装最新版 AirMirror 并开启 USB 调试）",
                    canStart = canRestartLocked(),
                ),
            )
            onLog("[usb] 拉起手机投屏页失败 serial=${desc.serial}")
            return
        }
        connectDeadlineMs = atMs + connectTimeoutMs
        castStartedMs = atMs
        publishLocked(
            UsbCastStatus(
                phase = UsbCastPhase.CONNECTING,
                serial = desc.serial,
                deviceName = desc.displayName,
                message = "等待手机确认录屏…",
                canStop = true,
            ),
        )
        onLog("[usb] USB 通道已建立 serial=${desc.serial} port=$port，已拉起手机投屏页")
    }

    private fun handleDetachLocked(serial: String) {
        val desc = probes[serial]
        val wasBusy = status.isBusy
        // 真机拔出时常见时序：手机侧进程先死 → 接收端先收到会话关闭（onHostSessionClosed），
        // 约 1s 后 adb 快照里设备才消失。此时把「手机已停止投屏」升级为明确的 USB 断开提示。
        val justStoppedByPhone = status.phase == UsbCastPhase.STOPPED &&
            status.serial == serial &&
            status.message == MSG_PHONE_STOPPED
        val port = runCatching { host.receiverPort() }.getOrDefault(-1)
        if (wasBusy || justStoppedByPhone) {
            if (wasBusy) runCatching { host.stopActiveSession("usb_removed") }
            publishLocked(
                UsbCastStatus(
                    phase = UsbCastPhase.STOPPED,
                    serial = serial,
                    deviceName = desc?.displayName ?: status.deviceName,
                    message = MSG_USB_DISCONNECTED,
                ),
            )
            onLog("[usb] USB 数据线已断开：serial=$serial，已停止投屏")
        } else {
            if (status.phase != UsbCastPhase.IDLE) {
                onLog("[usb] USB 设备已移除：serial=$serial")
                publishLocked(UsbCastStatus.idle())
            }
        }
        if (port > 0) runCatching { transport.removeReverse(serial, port) }
        clearPeerBindingsLocked()
        trackedSerial = null
        connectDeadlineMs = 0L
        castStartedMs = 0L
        retriesLeft = 0
        probes.remove(serial)
        probeFailed.remove(serial)
        if (autoAttemptedSerial == serial) autoAttemptedSerial = null
    }

    /** 设备进入非 DEVICE 状态或拔出前，若仍有连接/投屏中的会话，先让接收端收口并清掉 peer 绑定。 */
    private fun abortBusyForNotReadyLocked() {
        if (!status.isBusy) return
        runCatching { host.stopActiveSession("usb_not_ready") }
        clearPeerBindingsLocked()
        if (autoAttemptedSerial == status.serial) autoAttemptedSerial = null
        connectDeadlineMs = 0L
        castStartedMs = 0L
        retriesLeft = 0
    }

    private fun clearPeerBindingsLocked() {
        expectedPeer = null
        activePeer = null
        peerMismatchLogged = false
    }

    private fun normalizePeer(peer: String): String = peer.trim().lowercase(java.util.Locale.ROOT)

    private fun canRestartLocked(): Boolean {
        if (behavior == UsbConnectBehavior.FILE_ONLY) return false
        val serial = trackedSerial ?: status.serial
        if (serial.isEmpty()) return false
        val pick = attached.firstOrNull { it.serial == serial } ?: return false
        val desc = probes[serial] ?: return false
        return pick.state == AdbDeviceState.DEVICE && desc.castingCapable
    }

    private fun publishLocked(next: UsbCastStatus) {
        if (next == status) return
        status = next
        onStatus(next)
    }

    companion object {
        const val DEFAULT_CONNECT_TIMEOUT_MS = 30_000L
        const val USB_LOOPBACK_HOST = "127.0.0.1"
        const val MSG_USB_DISCONNECTED = "USB 数据线已断开，投屏已停止"
        const val MSG_PHONE_STOPPED = "手机已停止投屏"
    }
}

/** 生产用 Transport：把协调器的动作落到 [AdbClient]。 */
class AdbUsbTransport(
    private val adb: AdbClient,
    private val targetPackage: String = AdbClient.TARGET_PACKAGE,
) : UsbCastCoordinator.Transport {
    override fun probe(device: AdbDevice): UsbDeviceDescriptor? {
        val props = adb.readProperties(device.serial)
        if (props.isEmpty()) return null
        val installed = adb.isAppInstalled(device.serial, targetPackage)
        return AdbDeviceParser.describe(device, props, installed)
    }

    override fun setupReverse(serial: String, port: Int): Boolean = adb.setupReverse(serial, port)

    override fun removeReverse(serial: String, port: Int) {
        adb.removeReverse(serial, port)
    }

    override fun launchSender(serial: String, host: String, port: Int, credential: String): Boolean =
        adb.launchSender(serial, host, port, credential)

    override fun forceStopSender(serial: String) {
        adb.forceStopSender(serial)
    }
}