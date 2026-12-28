package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.p2a.P2AControlPackets
import io.github.wangnan05563.airmirror.pc.p2a.P2AController
import io.github.wangnan05563.airmirror.pc.p2a.P2AMetrics
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.Handshake

/** 单台终端的字节发送通道；生产环境由现有 AMRC 会话连接适配，测试用内存实现。 */
interface TerminalTransport {
    fun send(bytes: ByteArray): Boolean
    fun close()

    /**
     * 对端在 HELLO 中声明的能力位（不是双方协商交集）；默认 0 表示旧端/测试假通道，
     * 不发送可选 sync_state。
     */
    val peerCapabilities: Int get() = 0

    /** AMRC 会话是否已加密锚定；明文会话不允许远程控制（AC-13 / AC-26）。默认 true 供测试假通道使用。 */
    val secure: Boolean get() = true
}

/**
 * 出站连接被对端以授权原因拒绝（投屏码错误/已锁定等）；重试无意义，应落 AUTH_INVALID 提示重新配对，
 * 而不是当作网络失败落 OFFLINE。
 */
class AuthRejectedException(
    val reason: String,
    message: String = "授权被拒：$reason",
) : java.io.IOException(message)

sealed class SessionConnectResult {
    data object Connected : SessionConnectResult()
    data class Rejected(val missing: List<String>) : SessionConnectResult()
}

/**
 * 单台终端的 P2A 会话抽象（FR-02）。
 *
 * 每台终端各自持有独立控制器、独立 requestId/nonce；任何一台的连接失败或授权结果
 * 都不能影响其他终端，也不能把 A 设备的授权复用到 B 设备。
 */
interface TerminalSession {
    val deviceId: String
    val state: TerminalSessionState
    val controllerState: P2AController.State?

    fun connect(preconditions: TerminalPreconditions): SessionConnectResult
    fun requestControl(): Boolean
    fun handleControlPayload(payload: ByteArray): Boolean
    fun checkTimeout(nowMs: Long = System.currentTimeMillis()): Boolean

    /** FR-27 卡顿评估：>1.5s 无 input_stats 标滞后；连续 3 次超时或 >5s 无统计建议自动暂停。 */
    fun checkHealth(nowMs: Long = System.currentTimeMillis()): P2AMetrics.InputHealth

    fun tap(x: Double, y: Double, atNs: Long = System.nanoTime()): Boolean
    fun drag(points: List<Pair<Double, Double>>, atNs: Long = System.nanoTime()): Boolean
    fun longPress(x: Double, y: Double, atNs: Long = System.nanoTime()): Boolean
    fun scroll(dy: Int, atNs: Long = System.nanoTime()): Boolean
    fun global(action: ControlPacketCodec.InputAction, atNs: Long = System.nanoTime()): Boolean

    /** FR-18：该会话当前已发出的最后一条 input seq（无输入为 0），供批量任务按步骤核对 input_stats。 */
    fun currentInputSeq(): Long = 0L

    /** FR-18：读取指定 input seq 对应的有效 input_stats；未收到返回 null。 */
    fun inputStat(seq: Long): P2AMetrics.InputStat? = null

    /** FR-24：流式拖动（越过 8px 阈值后下发 DOWN → MOVE… → UP/CANCEL），供多瓦片同步控制器逐事件广播。 */
    fun dragBegin(x: Double, y: Double, atNs: Long = System.nanoTime()): Boolean = false
    fun dragMove(x: Double, y: Double, atNs: Long = System.nanoTime()): Boolean = false
    fun dragEnd(x: Double, y: Double, atNs: Long = System.nanoTime()): Boolean = false
    fun dragCancel(x: Double, y: Double, atNs: Long = System.nanoTime()): Boolean = false

    /** 释放进行中的手势；流式拖动已下发 DOWN 未闭合时补 CANCEL，无悬挂手势时返回 false。 */
    fun releaseAll(): Boolean
    fun stop(reason: String = "user"): Boolean

    /** 四期可选 sync_state（PRD §6.2）：仅对端声明 MULTI_SYNC_V1 且当前 ACTIVE 时发送。 */
    fun sendSyncState(
        active: Boolean,
        mode: ControlPacketCodec.SyncStateMode,
        role: ControlPacketCodec.SyncRouteRole,
        group: Int,
        count: Int,
    ): Boolean = false
    fun onPeerDisconnected(reason: String = "disconnected"): Boolean
    fun close()
}

/**
 * 真实 P2A 逐台会话：把现有 [P2AController] 收口为可入池的终端会话。
 * - connect() 先校验五项前置条件，再进入 READ_ONLY（媒体已连、控制未授权）；
 * - requestControl() 每次新建独立 [P2AController] 并发送 control_request；
 * - 授权结果按本会话 requestId 匹配，其他设备的 result/stop 一律不消费；
 * - DENIED / TIMEOUT / STOPPED 回到 READ_ONLY，需重新逐台请求授权；
 * - 对端断开映射 OFFLINE，重连后仍需重新授权（由 manager 重新 connect 到 READ_ONLY）。
 */
class P2ATerminalSession(
    override val deviceId: String,
    private val transport: TerminalTransport,
    private val from: String = "PC",
    private val sid: String = "pc-airmirror",
    private val newRequestId: () -> String = { P2AControlPackets.newRequestId() },
    private val newNonce: () -> String = { P2AControlPackets.newNonce() },
    private val onState: (TerminalSessionState, String) -> Unit = { _, _ -> },
    val metrics: P2AMetrics = P2AMetrics(),
    private val nowNs: () -> Long = System::nanoTime,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val securityProvider: () -> TerminalSecurity = { TerminalSecurity.SECURE },
    private val onSecurityBlocked: (String) -> Unit = {},
    private val onHealth: (P2AMetrics.InputHealth) -> Unit = {},
    private val onInputStat: (P2AMetrics.InputStat) -> Unit = {},
) : TerminalSession {
    private val lock = Any()
    private var controller: P2AController? = null
    private var lastStopReason: String = ""

    @Volatile
    private var sessionState: TerminalSessionState = TerminalSessionState.DISCONNECTED

    @Volatile
    private var peerDisconnected: Boolean = false

    @Volatile
    private var lastHealth: P2AMetrics.InputHealth = P2AMetrics.InputHealth()

    override val state: TerminalSessionState get() = sessionState
    override val controllerState: P2AController.State? get() = synchronized(lock) { controller?.state }

    override fun connect(preconditions: TerminalPreconditions): SessionConnectResult {
        if (sessionState == TerminalSessionState.READ_ONLY ||
            sessionState == TerminalSessionState.ACTIVE ||
            sessionState == TerminalSessionState.REQUESTING
        ) {
            return SessionConnectResult.Connected
        }
        val missing = preconditions.missing
        if (missing.isNotEmpty()) {
            setState(TerminalSessionState.OFFLINE, "不满足入池前置条件：缺少${missing.joinToString("、")}")
            return SessionConnectResult.Rejected(missing)
        }
        peerDisconnected = false
        lastStopReason = ""
        synchronized(lock) { controller = null }
        metrics.resetHealth()
        setState(TerminalSessionState.CONNECTING, "连接中")
        setState(TerminalSessionState.READ_ONLY, "媒体会话已建立，等待控制授权")
        return SessionConnectResult.Connected
    }

    override fun requestControl(): Boolean {
        securityProvider().denialReason()?.let { denial ->
            setState(TerminalSessionState.READ_ONLY, denial)
            onSecurityBlocked(denial)
            return false
        }
        val requestController: P2AController
        synchronized(lock) {
            if (sessionState != TerminalSessionState.READ_ONLY) return false
            lastStopReason = ""
            requestController = P2AController(
                requestId = newRequestId(),
                nonce = newNonce(),
                from = from,
                sid = sid,
                send = { bytes ->
                    if (!transport.send(bytes)) throw IllegalStateException("terminal transport send failed")
                },
                metrics = metrics,
                nowNs = nowNs,
                nowMs = nowMs,
                onState = { state, message -> onControllerState(state, message) },
                onInputStat = { stat ->
                    onInputStat(stat)
                    handleInputStatFailure(stat)
                    handleHealth(nowMs())
                },
            )
            controller = requestController
        }
        return runCatching { requestController.start() }.getOrElse { error ->
            setState(TerminalSessionState.READ_ONLY, "控制请求发送失败：${error.message ?: error.javaClass.simpleName}")
            false
        }
    }

    override fun handleControlPayload(payload: ByteArray): Boolean {
        securityProvider().denialReason()?.let { denial ->
            onSecurityBlocked(denial)
            return false
        }
        val active = synchronized(lock) { controller } ?: return false
        val packet = runCatching { ControlPacketCodec.decode(payload) }.getOrNull()
        if (packet?.op == ControlPacketCodec.OP_STOP) {
            lastStopReason = packet.reason.ifEmpty { "user" }
        }
        val consumed = active.onControlPayload(payload)
        if (consumed && packet?.op == ControlPacketCodec.OP_STATS) {
            handleHealth(nowMs())
        }
        return consumed
    }

    override fun checkTimeout(nowMs: Long): Boolean {
        val active = synchronized(lock) { controller } ?: return false
        return active.checkTimeout(nowMs)
    }

    override fun checkHealth(nowMs: Long): P2AMetrics.InputHealth = handleHealth(nowMs)

    /**
     * FR-27：`input_stats(injected=0)` 表示确定性注入失败，立即停止该台控制并映射权限失效（≤1s 移出同步组）。
     * 协议 control_stop 的 reason 枚举不含 injection_failed，线上仍发合法 reason=error，本地保留精确原因码。
     */
    private fun handleInputStatFailure(stat: P2AMetrics.InputStat) {
        if (stat.injected > 0L) return
        val active = synchronized(lock) {
            if (sessionState != TerminalSessionState.ACTIVE) return
            lastStopReason = STOP_REASON_INJECTION_FAILED
            controller
        } ?: return
        // NFR-07：权限撤销停止前先闭合流式拖动，保证已经 DOWN 的手势在 1s 内收到 CANCEL。
        runCatching { active.releaseAll() }
        runCatching { active.stop("error") }
    }

    private fun handleHealth(nowMs: Long): P2AMetrics.InputHealth {
        val health = metrics.evaluateHealth(nowMs)
        if (health != lastHealth) {
            lastHealth = health
            onHealth(health)
        }
        return health
    }

    override fun tap(x: Double, y: Double, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.tap(x, y, atNs)
    }

    override fun drag(points: List<Pair<Double, Double>>, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.drag(points, atNs)
    }

    override fun longPress(x: Double, y: Double, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.longPress(x, y, atNs)
    }

    override fun scroll(dy: Int, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.scroll(dy, atNs)
    }

    override fun global(action: ControlPacketCodec.InputAction, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.global(action, atNs)
    }

    override fun currentInputSeq(): Long = synchronized(lock) { controller?.currentInputSeq() ?: 0L }

    override fun inputStat(seq: Long): P2AMetrics.InputStat? = metrics.latestStat(seq)

    override fun dragBegin(x: Double, y: Double, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.dragBegin(x, y, atNs)
    }

    override fun dragMove(x: Double, y: Double, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.dragMove(x, y, atNs)
    }

    override fun dragEnd(x: Double, y: Double, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.dragEnd(x, y, atNs)
    }

    override fun dragCancel(x: Double, y: Double, atNs: Long): Boolean {
        val active = activeControllerForInput() ?: return false
        return active.dragCancel(x, y, atNs)
    }

    override fun releaseAll(): Boolean {
        val active = synchronized(lock) { controller } ?: return false
        return active.releaseAll()
    }

    override fun sendSyncState(
        active: Boolean,
        mode: ControlPacketCodec.SyncStateMode,
        role: ControlPacketCodec.SyncRouteRole,
        group: Int,
        count: Int,
    ): Boolean {
        if (transport.peerCapabilities and Handshake.Capability.MULTI_SYNC_V1 == 0) return false
        val controller = synchronized(lock) { if (sessionState == TerminalSessionState.ACTIVE) controller else null } ?: return false
        return controller.sendSyncState(active, mode, role, group, count)
    }

    override fun stop(reason: String): Boolean {
        val active = synchronized(lock) { controller } ?: return false
        // 主动停止/移除/关窗路径统一先释放未闭合流式拖动，再发送 control_stop。
        runCatching { active.releaseAll() }
        return active.stop(reason)
    }

    override fun onPeerDisconnected(reason: String): Boolean {
        peerDisconnected = true
        val active = synchronized(lock) { controller }
        val stopped = active?.onPeerDisconnected(reason) ?: false
        setState(TerminalSessionState.OFFLINE, "已离线 · ${reason.ifBlank { "disconnected" }}")
        return stopped
    }

    override fun close() {
        val active = synchronized(lock) { controller.also { controller = null } }
        // 协议 control_stop 的 reason 枚举不含 close，关闭会话统一按 user 发送，避免对端 bad_payload。
        runCatching { active?.releaseAll() }
        runCatching { active?.stop("user") }
        runCatching { transport.close() }
        peerDisconnected = true
        setState(TerminalSessionState.DISCONNECTED, "已关闭")
    }

    private fun activeControllerForInput(): P2AController? = synchronized(lock) {
        securityProvider().denialReason()?.let { denial ->
            if (sessionState == TerminalSessionState.ACTIVE) {
                setState(TerminalSessionState.READ_ONLY, denial)
            }
            onSecurityBlocked(denial)
            return null
        }
        if (sessionState != TerminalSessionState.ACTIVE) return null
        controller
    }

    private fun onControllerState(state: P2AController.State, message: String) {
        when (state) {
            P2AController.State.REQUESTING -> setState(TerminalSessionState.REQUESTING, message)
            P2AController.State.ACTIVE -> {
                val denial = securityProvider().denialReason()
                if (denial != null) {
                    runCatching { controller?.stop("error") }
                    setState(TerminalSessionState.READ_ONLY, denial)
                    onSecurityBlocked(denial)
                } else {
                    setState(TerminalSessionState.ACTIVE, message)
                }
            }
            P2AController.State.DENIED -> setState(TerminalSessionState.READ_ONLY, message)
            P2AController.State.TIMEOUT -> setState(TerminalSessionState.READ_ONLY, message)
            P2AController.State.STOPPED ->
                when {
                    peerDisconnected -> setState(TerminalSessionState.OFFLINE, message)
                    lastStopReason in AUTH_INVALIDATING_STOP_REASONS ->
                        setState(TerminalSessionState.AUTH_INVALID, "权限失效 · ${lastStopReason.ifBlank { "revoked" }}")
                    else -> setState(TerminalSessionState.READ_ONLY, message)
                }
            P2AController.State.IDLE -> Unit
        }
    }

    private fun setState(state: TerminalSessionState, message: String) {
        val changed = sessionState != state
        sessionState = state
        if (changed) {
            if (state != TerminalSessionState.ACTIVE) metrics.resetHealth()
            lastHealth = if (state == TerminalSessionState.ACTIVE) lastHealth else P2AMetrics.InputHealth()
            onState(state, message)
        }
    }

    private companion object {
        const val STOP_REASON_INJECTION_FAILED = "injection_failed"

        /** 确定性失效类停止原因（FR-27）：映射 AUTH_INVALID 并立刻移出同步组。 */
        val AUTH_INVALIDATING_STOP_REASONS =
            setOf("lock", "projection_revoked", "accessibility_revoked", "error", STOP_REASON_INJECTION_FAILED)
    }
}

/**
 * 多终端会话编排（FR-02 / AC-01）：为设备池每台终端建立独立会话并逐台连接。
 * connectAll() 中任意一台创建传输失败、前置条件缺失或抛出异常，只影响该台（标 OFFLINE），
 * 其余终端的连接、授权状态与数据包路由完全不受影响。
 */
class TerminalSessionManager(
    private val pool: TerminalPoolModel,
    private val transportFactory: (TerminalEntry) -> TerminalTransport,
    private val preconditionsProvider: (TerminalEntry) -> TerminalPreconditions = { TerminalPreconditions.ALL_READY },
    private val from: String = "PC",
    private val sid: String = "pc-airmirror",
    private val metricsFactory: (TerminalEntry) -> P2AMetrics = { P2AMetrics() },
    private val newRequestId: () -> String = { P2AControlPackets.newRequestId() },
    private val newNonce: () -> String = { P2AControlPackets.newNonce() },
    private val nowNs: () -> Long = System::nanoTime,
    private val nowMs: () -> Long = System::currentTimeMillis,
    val eventLog: EventLogModel = EventLogModel(nowMs = nowMs),

    /**
     * 连接前的快速拒绝守卫：返回非空原因时不再调用 [transportFactory]（如入站终端无法回拨）。
     * 默认放行，保持既有行为。
     */
    private val connectGuard: (TerminalEntry) -> String? = { null },
) {
    private val lock = Any()

    /** 每台设备独立的连接互斥锁：避免 UI/连接全部/入站线程同时为同一设备建立双会话。 */
    private val deviceLocks = java.util.concurrent.ConcurrentHashMap<String, Any>()
    private val sessions = LinkedHashMap<String, TerminalSession>()
    private var pendingSyncDisabledReason: String? = null

    private fun deviceLock(deviceId: String): Any = deviceLocks.computeIfAbsent(deviceId) { Any() }

    init {
        pool.addListener { event -> recordPoolAuditEvent(event) }
    }

    /** FR-29 / AC-12：将同步状态变化映射为脱敏审计事件，只落事件/结果码/台数/耗时。 */
    private fun recordPoolAuditEvent(event: TerminalPoolEvent) {
        when (event) {
            is TerminalPoolEvent.SyncDisabled -> {
                pendingSyncDisabledReason = event.reason
            }
            is TerminalPoolEvent.SyncEnabledChanged -> {
                if (event.enabled) {
                    pendingSyncDisabledReason = null
                    eventLog.record(EVENT_SYNC_ENABLED, "ok", pool.syncMembers().size)
                } else {
                    val reason = pendingSyncDisabledReason
                    pendingSyncDisabledReason = null
                    eventLog.record(EVENT_SYNC_DISABLED, syncDisabledResult(reason), pool.syncMembers().size)
                }
            }
            is TerminalPoolEvent.SyncModeChanged -> {
                eventLog.record(EVENT_SYNC_MODE, event.mode.name.lowercase(), pool.syncMembers().size)
            }
            is TerminalPoolEvent.Updated -> {
                val count = pool.syncMembers().size
                when {
                    event.reason == "sync_joined" ->
                        eventLog.record(EVENT_SYNC_JOIN, "ok", count)
                    event.reason == "sync_left" ->
                        eventLog.record(EVENT_SYNC_LEAVE, "ok", count)
                    event.reason == "sync_paused" ->
                        eventLog.record(EVENT_SYNC_PAUSE, "ok", count)
                    event.reason == "sync_resumed" ->
                        eventLog.record(EVENT_SYNC_RESUME, "ok", count)
                    event.reason == "sync_master_set" ->
                        eventLog.record(EVENT_SYNC_MASTER, "set", count)
                    event.reason.startsWith("sync_removed:") ->
                        eventLog.record(
                            EVENT_SYNC_REMOVED,
                            event.reason.substringAfter(":").lowercase(),
                            maxOf(1, count),
                        )
                }
            }
            is TerminalPoolEvent.Notice -> {
                if (event.eventType == "sync_master_auto") {
                    eventLog.record(EVENT_SYNC_MASTER, "auto", pool.syncMembers().size)
                }
            }
            else -> Unit
        }
    }

    private fun syncDisabledResult(reason: String?): String = when (reason) {
        null -> "off"
        TerminalPoolModel.SYNC_NEED_TWO_MESSAGE -> "need_two"
        TerminalPoolModel.NO_BROADCASTABLE_MESSAGE -> "no_broadcastable"
        else -> EventLogModel.sanitizeToken(reason, "auto")
    }

    fun session(deviceId: String): TerminalSession? = synchronized(lock) { sessions[deviceId] }

    fun sessionStates(): Map<String, TerminalSessionState> = synchronized(lock) {
        sessions.mapValues { it.value.state }
    }

    /** 逐台连接：任何失败都只落回该终端，不中断其他终端。 */
    fun connectAll(): Map<String, SessionConnectResult> {
        val results = LinkedHashMap<String, SessionConnectResult>()
        for (entry in pool.entries()) {
            results[entry.deviceId] = try {
                connect(entry.deviceId)
            } catch (t: Throwable) {
                val reason = "连接异常：${t.message ?: t.javaClass.simpleName}"
                pool.transition(entry.deviceId, TerminalSessionState.OFFLINE, reason)
                SessionConnectResult.Rejected(listOf(reason))
            }
        }
        return results
    }

    fun connect(deviceId: String): SessionConnectResult = synchronized(deviceLock(deviceId)) { connectLocked(deviceId) }

    private fun connectLocked(deviceId: String): SessionConnectResult {
        val entry = pool.get(deviceId) ?: return SessionConnectResult.Rejected(listOf("终端不存在：$deviceId"))
        val existing = synchronized(lock) { sessions[deviceId] }
        if (existing != null && existing.state in LIVE_STATES) return SessionConnectResult.Connected
        if (existing != null) {
            runCatching { existing.close() }
            synchronized(lock) { sessions.remove(deviceId) }
        }
        connectGuard(entry)?.let { reason ->
            return SessionConnectResult.Rejected(listOf(reason))
        }
        val currentState = pool.get(deviceId)?.sessionState
        if (currentState != null && currentState !in CONNECTABLE_STATES) {
            return SessionConnectResult.Rejected(listOf("当前状态不可连接：${currentState.label}"))
        }
        pool.transition(deviceId, TerminalSessionState.CONNECTING, "连接中")

        val transport = try {
            transportFactory(entry)
        } catch (t: AuthRejectedException) {
            val reason = t.message ?: "授权被拒：${t.reason}"
            pool.transition(deviceId, TerminalSessionState.AUTH_INVALID, reason)
            return SessionConnectResult.Rejected(listOf(reason))
        } catch (t: Throwable) {
            val reason = "创建会话失败：${t.message ?: t.javaClass.simpleName}"
            pool.transition(deviceId, TerminalSessionState.OFFLINE, reason)
            return SessionConnectResult.Rejected(listOf(reason))
        }
        val session = P2ATerminalSession(
            deviceId = deviceId,
            transport = transport,
            from = from,
            sid = sid,
            newRequestId = newRequestId,
            newNonce = newNonce,
            onState = { state, message ->
                pool.transition(deviceId, state, message)
                if (state == TerminalSessionState.AUTH_INVALID || state == TerminalSessionState.OFFLINE) {
                    eventLog.record("terminal_lost", state.name.lowercase(), 1)
                }
            },
            metrics = metricsFactory(entry),
            nowNs = nowNs,
            nowMs = nowMs,
            securityProvider = { pool.get(deviceId)?.security ?: TerminalSecurity.SECURE },
            onSecurityBlocked = { reason ->
                eventLog.record("security_blocked", reason.substringBefore("："), 1)
            },
            onHealth = { health -> pool.setLagging(deviceId, health.lagging) },
        )
        synchronized(lock) { sessions[deviceId] = session }
        val result = try {
            session.connect(preconditionsProvider(entry))
        } catch (t: Throwable) {
            val reason = "连接异常：${t.message ?: t.javaClass.simpleName}"
            pool.transition(deviceId, TerminalSessionState.OFFLINE, reason)
            runCatching { session.close() }
            SessionConnectResult.Rejected(listOf(reason))
        }
        if (result is SessionConnectResult.Rejected && pool.get(deviceId)?.sessionState == TerminalSessionState.CONNECTING) {
            pool.transition(deviceId, TerminalSessionState.OFFLINE, "不满足入池前置条件：缺少${result.missing.joinToString("、")}")
        }
        return result
    }

    fun requestControl(deviceId: String): Boolean = session(deviceId)?.requestControl() ?: false

    /** 逐台请求控制授权：每台独立 requestId/nonce，互不复用；不可请求的终端返回 false。 */
    fun requestControlAll(): Map<String, Boolean> =
        pool.entries().associate { entry -> entry.deviceId to requestControl(entry.deviceId) }

    fun handleControlPayload(deviceId: String, payload: ByteArray): Boolean =
        session(deviceId)?.handleControlPayload(payload) ?: false

    fun checkTimeout(deviceId: String, nowMs: Long = System.currentTimeMillis()): Boolean =
        session(deviceId)?.checkTimeout(nowMs) ?: false

    /**
     * 评估全部终端卡顿状态（由 UI 定时器周期调用）：
     * >1.5s 无统计仅标「滞后」；连续 3 次超时或 >5s 无统计自动暂停该台同步（保留连接，可恢复）。
     */
    fun checkHealthAll(nowMs: Long = System.currentTimeMillis()): Map<String, P2AMetrics.InputHealth> {
        val result = LinkedHashMap<String, P2AMetrics.InputHealth>()
        for ((deviceId, session) in synchronized(lock) { sessions.toMap() }) {
            val health = runCatching { session.checkHealth(nowMs) }.getOrNull() ?: continue
            result[deviceId] = health
            val entry = pool.get(deviceId) ?: continue
            if (entry.sessionState != TerminalSessionState.ACTIVE) {
                pool.setLagging(deviceId, false)
                continue
            }
            pool.setLagging(deviceId, health.lagging)
            if (health.autoPauseSuggested && entry.syncRole != SyncRole.NOT_IN_GROUP && entry.syncRole != SyncRole.PAUSED) {
                val paused = pool.autoPauseLagging(deviceId)
                if (paused is SyncPauseResult.Ok) {
                    eventLog.record("sync_auto_paused", "lagging", 1)
                }
            }
        }
        return result
    }

    /** 显式恢复同步该台时重置卡顿计时并清滞后，避免下一个健康检查周期立刻再次自动暂停。 */
    fun resetHealth(deviceId: String) {
        pool.setLagging(deviceId, false)
        (session(deviceId) as? P2ATerminalSession)?.metrics?.resetHealth()
    }

    fun onPeerDisconnected(deviceId: String, reason: String = "disconnected"): Boolean {
        val active = session(deviceId) ?: return false
        val result = active.onPeerDisconnected(reason)
        if (result) eventLog.record("terminal_disconnected", reason.ifBlank { "disconnected" }, 1)
        return result
    }

    /** 移除终端（FR-05）：先停止并关闭会话，再移除工作区条目；不删除 PairedDeviceStore 信任记录。 */
    fun remove(deviceId: String): TerminalEntry? {
        val session = synchronized(lock) { sessions.remove(deviceId) }
        if (session != null) {
            runCatching { session.stop("user") }
            runCatching { session.close() }
        }
        val removed = pool.remove(deviceId)
        if (removed != null) eventLog.record("terminal_removed", "user_removed", 1)
        return removed
    }

    /** 重连（FR-15/FR-27）：重新建立媒体会话并回到 READ_ONLY，不恢复旧授权、不自动回同步组。 */
    fun reconnect(deviceId: String): SessionConnectResult = synchronized(deviceLock(deviceId)) {
        val existing = synchronized(lock) { sessions[deviceId] }
        if (existing != null) {
            runCatching { existing.close() }
            synchronized(lock) { sessions.remove(deviceId) }
        }
        val result = try {
            connectLocked(deviceId)
        } catch (t: Throwable) {
            val reason = "重连异常：${t.message ?: t.javaClass.simpleName}"
            pool.transition(deviceId, TerminalSessionState.OFFLINE, reason)
            SessionConnectResult.Rejected(listOf(reason))
        }
        eventLog.record(
            "terminal_reconnected",
            if (result is SessionConnectResult.Connected) "connected_read_only" else "failed",
            1,
        )
        result
    }

    /**
     * FR-28 全部停止：只向在线且已授权的 ACTIVE 会话发送 `control_stop(reason=user)` 并结束控制会话，
     * 先补齐未闭合流式拖动的 CANCEL；只读/请求中/离线会话不发送。返回实际结束的会话数。
     */
    fun stopAll(reason: String = "user"): Int {
        val safeReason = reason.ifBlank { "user" }
        val targets = synchronized(lock) {
            sessions.filterValues { it.state == TerminalSessionState.ACTIVE }.values.toList()
        }
        var stopped = 0
        targets.forEach { session ->
            runCatching { session.releaseAll() }
            if (runCatching { session.stop(safeReason) }.getOrDefault(false)) stopped++
        }
        return stopped
    }

    /**
     * 四期可选 sync_state 广播（PRD §4.5.3 / §6.2）：只发给同步组内 ACTIVE 且对端声明能力位的会话。
     * active=0 时 count 恒为 0；角色按当前模式映射（全广播成员统一 member）。
     */
    fun notifySyncState(): Int {
        val group = pool.syncMembers()
        if (group.isEmpty()) return 0
        // FR-21：批量任务暂停期间对端收到 active=0、count=0，结束后恢复 active=1。
        val active = pool.syncBroadcastActive
        val mode = when (pool.syncMode) {
            SyncBroadcastMode.MASTER_SLAVE -> ControlPacketCodec.SyncStateMode.MASTER
            SyncBroadcastMode.ALL_BROADCAST -> ControlPacketCodec.SyncStateMode.BROADCAST
        }
        val broadcastCount = if (active) {
            group.count { it.sessionState == TerminalSessionState.ACTIVE && it.syncRole != SyncRole.PAUSED }
        } else {
            0
        }
        var sent = 0
        val poolMaster = group.firstOrNull { it.syncRole == SyncRole.MASTER }?.deviceId
        for (entry in group) {
            if (entry.sessionState != TerminalSessionState.ACTIVE) continue
            val role = when {
                mode == ControlPacketCodec.SyncStateMode.BROADCAST -> ControlPacketCodec.SyncRouteRole.MEMBER
                entry.deviceId == poolMaster -> ControlPacketCodec.SyncRouteRole.MASTER
                else -> ControlPacketCodec.SyncRouteRole.SLAVE
            }
            val session = session(entry.deviceId) ?: continue
            if (runCatching { session.sendSyncState(active, mode, role, group.size, broadcastCount) }.getOrDefault(false)) sent++
        }
        return sent
    }

    fun closeAll() {
        val active = synchronized(lock) {
            val list = sessions.values.toList()
            sessions.clear()
            list
        }
        active.forEach { runCatching { it.close() } }
    }

    companion object {
        const val EVENT_SYNC_ENABLED = "sync_enabled"
        const val EVENT_SYNC_DISABLED = "sync_disabled"
        const val EVENT_SYNC_MODE = "sync_mode"
        const val EVENT_SYNC_MASTER = "sync_master"
        const val EVENT_SYNC_JOIN = "sync_join"
        const val EVENT_SYNC_LEAVE = "sync_leave"
        const val EVENT_SYNC_PAUSE = "sync_pause"
        const val EVENT_SYNC_RESUME = "sync_resume"
        const val EVENT_SYNC_REMOVED = "sync_removed"

        private val LIVE_STATES = setOf(
            TerminalSessionState.READ_ONLY,
            TerminalSessionState.REQUESTING,
            TerminalSessionState.ACTIVE,
        )
        private val CONNECTABLE_STATES = setOf(
            TerminalSessionState.DISCONNECTED,
            TerminalSessionState.CONNECTING,
            TerminalSessionState.OFFLINE,
            TerminalSessionState.AUTH_INVALID,
            TerminalSessionState.READ_ONLY,
        )
    }
}