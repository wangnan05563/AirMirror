package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.p2a.P2AControlPackets
import io.github.wangnan05563.airmirror.pc.p2a.P2AController
import io.github.wangnan05563.airmirror.pc.p2a.P2AMetrics
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec

/** 单台终端的字节发送通道；生产环境由现有 AMRC 会话连接适配，测试用内存实现。 */
interface TerminalTransport {
    fun send(bytes: ByteArray): Boolean
    fun close()
}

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

    fun tap(x: Double, y: Double, atNs: Long = System.nanoTime()): Boolean
    fun drag(points: List<Pair<Double, Double>>, atNs: Long = System.nanoTime()): Boolean
    fun longPress(x: Double, y: Double, atNs: Long = System.nanoTime()): Boolean
    fun scroll(dy: Int, atNs: Long = System.nanoTime()): Boolean
    fun global(action: ControlPacketCodec.InputAction, atNs: Long = System.nanoTime()): Boolean

    /** 释放进行中的手势；当前 P2A 手势接口每次调用都发送完整 DOWN/UP，无悬挂指针时返回 false。 */
    fun releaseAll(): Boolean
    fun stop(reason: String = "user"): Boolean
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
) : TerminalSession {
    private val lock = Any()
    private var controller: P2AController? = null

    @Volatile
    private var sessionState: TerminalSessionState = TerminalSessionState.DISCONNECTED

    @Volatile
    private var peerDisconnected: Boolean = false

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
        synchronized(lock) { controller = null }
        setState(TerminalSessionState.CONNECTING, "连接中")
        setState(TerminalSessionState.READ_ONLY, "媒体会话已建立，等待控制授权")
        return SessionConnectResult.Connected
    }

    override fun requestControl(): Boolean {
        val requestController: P2AController
        synchronized(lock) {
            if (sessionState != TerminalSessionState.READ_ONLY) return false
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
            )
            controller = requestController
        }
        return runCatching { requestController.start() }.getOrElse { error ->
            setState(TerminalSessionState.READ_ONLY, "控制请求发送失败：${error.message ?: error.javaClass.simpleName}")
            false
        }
    }

    override fun handleControlPayload(payload: ByteArray): Boolean {
        val active = synchronized(lock) { controller } ?: return false
        return active.onControlPayload(payload)
    }

    override fun checkTimeout(nowMs: Long): Boolean {
        val active = synchronized(lock) { controller } ?: return false
        return active.checkTimeout(nowMs)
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

    override fun releaseAll(): Boolean = false

    override fun stop(reason: String): Boolean {
        val active = synchronized(lock) { controller } ?: return false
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
        runCatching { active?.stop("close") }
        runCatching { transport.close() }
        peerDisconnected = true
        setState(TerminalSessionState.DISCONNECTED, "已关闭")
    }

    private fun activeControllerForInput(): P2AController? = synchronized(lock) {
        if (sessionState != TerminalSessionState.ACTIVE) return null
        controller
    }

    private fun onControllerState(state: P2AController.State, message: String) {
        when (state) {
            P2AController.State.REQUESTING -> setState(TerminalSessionState.REQUESTING, message)
            P2AController.State.ACTIVE -> setState(TerminalSessionState.ACTIVE, message)
            P2AController.State.DENIED -> setState(TerminalSessionState.READ_ONLY, message)
            P2AController.State.TIMEOUT -> setState(TerminalSessionState.READ_ONLY, message)
            P2AController.State.STOPPED ->
                if (peerDisconnected) setState(TerminalSessionState.OFFLINE, message) else setState(TerminalSessionState.READ_ONLY, message)
            P2AController.State.IDLE -> Unit
        }
    }

    private fun setState(state: TerminalSessionState, message: String) {
        val changed = sessionState != state
        sessionState = state
        if (changed) onState(state, message)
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
    private val nowNs: () -> Long = System::nanoTime,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val sessions = LinkedHashMap<String, TerminalSession>()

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

    fun connect(deviceId: String): SessionConnectResult {
        val entry = pool.get(deviceId) ?: return SessionConnectResult.Rejected(listOf("终端不存在：$deviceId"))
        val existing = synchronized(lock) { sessions[deviceId] }
        if (existing != null && existing.state in LIVE_STATES) return SessionConnectResult.Connected
        if (existing != null) {
            runCatching { existing.close() }
            synchronized(lock) { sessions.remove(deviceId) }
        }
        val currentState = pool.get(deviceId)?.sessionState
        if (currentState != null && currentState !in CONNECTABLE_STATES) {
            return SessionConnectResult.Rejected(listOf("当前状态不可连接：${currentState.label}"))
        }
        pool.transition(deviceId, TerminalSessionState.CONNECTING, "连接中")

        val transport = try {
            transportFactory(entry)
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
            onState = { state, message -> pool.transition(deviceId, state, message) },
            metrics = metricsFactory(entry),
            nowNs = nowNs,
            nowMs = nowMs,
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

    fun handleControlPayload(deviceId: String, payload: ByteArray): Boolean =
        session(deviceId)?.handleControlPayload(payload) ?: false

    fun checkTimeout(deviceId: String, nowMs: Long = System.currentTimeMillis()): Boolean =
        session(deviceId)?.checkTimeout(nowMs) ?: false

    fun onPeerDisconnected(deviceId: String, reason: String = "disconnected"): Boolean {
        val active = session(deviceId) ?: return false
        return active.onPeerDisconnected(reason)
    }

    fun stopAll(reason: String = "close") {
        synchronized(lock) { sessions.values.toList() }.forEach { runCatching { it.stop(reason) } }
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