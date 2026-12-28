package io.github.wangnan05563.airmirror.p2a

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Path
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine

/** Android 被控端与传输层/授权 UI 的最小桥；只传事件，不暴露节点内容。 */
object P2AControlInbox {
    interface Listener {
        fun onRequest(event: P2ARouteEvent.Request)
        fun onResult(event: P2ARouteEvent.Result)
        fun onStop(reason: String)
        fun onRevoked(reason: String)

        /** 锁屏/息屏：采集端据此暂停并广播 control_stop。 */
        fun onLock(reason: String) {
            // 默认空实现：未订阅锁屏事件的实现可忽略此回调。
        }
    }

    @Volatile
    var listener: Listener? = null

    /** 当前已授权 P2A 请求；control_stop 必须带同一个 requestId，PC 才能收口。 */
    @Volatile
    var activeRequestId: String = ""

    /** ReceiverSession 注册的 CONTROL 回包通道；无障碍未连接时保持 null。 */
    @Volatile
    var sender: ((ByteArray) -> Unit)? = null

    /** 页面「停止控制」的本地入口：由服务收口 router、回 control_stop 并隐藏授权浮层。 */
    @Volatile
    var stopper: (() -> Unit)? = null

    /** 返回是否已交给无障碍服务；未连接时由调用方按本地终态兜底。 */
    fun stop(): Boolean {
        val action = stopper ?: return false
        action()
        return true
    }

    /** 无障碍服务注册的载荷入口；未连接时返回 accessibility_revoked。 */
    @Volatile
    var controller: ((ByteArray) -> String)? = null

    /**
     * 所有 P2A CONTROL 的生产入口都先经过明文门禁（FR-08 / AC-26）：
     * 非安全会话在进入 controller/router 前直接拒绝，确保无法创建授权或调用注入层。
     *
     * [secure] 无默认值：门禁必须 fail-closed，由每个调用点按所处理连接/会话的真实安全属性显式传入
     * （避免新增调用点漏传时静默放行明文请求）。
     */
    fun receive(payload: ByteArray, secure: Boolean): String =
        if (!secure) ControlErrorCode.INSECURE_SESSION.wire
        else controller?.invoke(payload) ?: ControlErrorCode.ACCESSIBILITY_REVOKED.wire

    /**
     * 统一构造门禁拒绝时的 `control_result(allow=false, reason=error)` 回包载荷：
     * 仅当 [error] 非空且 [control] 是 `control_request` 时返回非空（其余 op 没有等待回执的一方）。
     * CaptureService 与 ReceiverSession 两条生产路径共用，避免明文请求方白等 35s 超时。
     */
    fun rejectResultPayload(control: ControlPacketCodec.Packet, error: String): ByteArray? {
        if (error.isEmpty() || control.op != ControlPacketCodec.OP_REQUEST) return null
        return runCatching {
            ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_RESULT,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = control.requestId,
                nonce = control.nonce,
                allow = false,
                reason = error,
            ).encode()
        }.getOrNull()
    }

    fun send(payload: ByteArray) {
        sender?.invoke(payload)
    }
}

/**
 * P2A 注入服务：只声明手势能力，canRetrieveWindowContent=false，不读取节点树。
 * 所有输入必须经过 P2AControlRouter 的 ACTIVE + P2A + requestId 门禁。
 */
@RequiresApi(Build.VERSION_CODES.N)
class P2AAccessibilityService : AccessibilityService(), P2AInputSink {

    private val router = P2AControlRouter(
        ControlSessionStateMachine(),
        this,
        requestAllowed = { P2AInjectionPolicy.isControlEnabled(this) },
    )
    private var translator: P2AGestureTranslator? = null
    private var statsReporter: P2AInputStatsReporter? = null
    private var gestureRetried = false
    private var lastFailure = ""
    private var overlay: P2AControlOverlayController? = null
    private var pendingRequest: P2ARouteEvent.Request? = null
    private var activeRequest: P2ARouteEvent.Request? = null
    private var tornDown = false
    private var revokeNotified = false
    private val mainHandler = Handler(Looper.getMainLooper())

    /** 锁屏/息屏监听；只用于停止注入，不恢复授权。 */
    private var screenReceiver: BroadcastReceiver? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        tornDown = false
        revokeNotified = false
        connected = true
        val metrics = resources.displayMetrics
        translator = P2AGestureTranslator(metrics.widthPixels, metrics.heightPixels)
        statsReporter = P2AInputStatsReporter(
            send = { payload ->
                if (P2AControlInbox.sender != null) {
                    P2AControlInbox.send(payload)
                    true
                } else {
                    false
                }
            },
        )
        P2AControlInbox.controller = { payload -> onControlPayload(payload) }
        P2AControlInbox.stopper = { localStop() }
        overlay = P2AControlOverlayController(this).apply {
            onAllow = { allowPending() }
            onDeny = { denyPending("denied") }
            onTimeout = { denyPending("timeout") }
            onStop = { localStop() }
        }
        registerScreenReceiver()
        Log.i(TAG, "accessibility connected api=${Build.VERSION.SDK_INT}")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // ACTION_SCREEN_OFF 之外再兜一层：系统锁屏界面出现时立即停止，不依赖广播时序。
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        if (event.packageName?.toString() != "com.android.systemui") return
        if (getSystemService(KeyguardManager::class.java).isKeyguardLocked) {
            onScreenLocked()
        }
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        connected = false
        unregisterScreenReceiver()
        // 先广播撤销（control_stop 需要当前 requestId），再拆控制器。
        Log.i(TAG, "accessibility unbound; revoke active=${P2AControlInbox.activeRequestId.ifBlank { "none" }}")
        notifyRevokedOnce()
        teardown()
        translator?.reset()
        statsReporter = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        connected = false
        unregisterScreenReceiver()
        notifyRevokedOnce()
        teardown()
        super.onDestroy()
    }

    /** onUnbind 与 onDestroy 会先后触发，一次解绑只允许广播一次撤销并记一次 STOP 审计。 */
    private fun notifyRevokedOnce() {
        if (revokeNotified) return
        revokeNotified = true
        P2AControlInbox.listener?.onRevoked("accessibility_revoked")
    }

    /** 由传输层拿到 CONTROL payload 后调用；返回错误码供 PC 回写。 */
    fun onControlPayload(payload: ByteArray): String {
        val error = router.route(payload).error
        when {
            error.startsWith(ControlErrorCode.BAD_PAYLOAD.wire) -> statsReporter?.recordBadPayload()
            error.startsWith(ControlErrorCode.BAD_EVENT.wire) -> statsReporter?.recordBadEvent()
        }
        return error
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        overlay?.onConfigurationChanged()
    }

    override fun onRequest(event: P2ARouteEvent.Request) {
        runOnMain {
            if (tornDown) {
                runCatching { router.deny(event.requestId) }
                sendResult(event, false, "error")
                return@runOnMain
            }
            pendingRequest = event
            P2AControlInbox.activeRequestId = ""
            val current = overlay
            if (current == null) {
                denyPending("error")
                return@runOnMain
            }
            current.showRequest(event.from) { shown ->
                if (shown) {
                    P2AControlInbox.listener?.onRequest(event)
                } else {
                    // 浮层 attach 失败必须立刻拒绝并清掉 REQUESTED，不能把 PC 挂在 35 秒超时上。
                    denyPending("error")
                }
            }
        }
    }

    override fun onResult(event: P2ARouteEvent.Result) {
        P2AControlInbox.listener?.onResult(event)
    }

    private fun registerScreenReceiver() {
        if (screenReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> onScreenLocked()
                    // 解锁不自动恢复；必须由 PC 重新发 control_request 并重新授权。
                    Intent.ACTION_USER_PRESENT -> Unit
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        try {
            if (Build.VERSION.SDK_INT >= 33) {
                registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(receiver, filter)
            }
            screenReceiver = receiver
        } catch (error: Throwable) {
            Log.w(TAG, "screen receiver register failed: ${error.javaClass.simpleName}")
        }
    }

    private fun unregisterScreenReceiver() {
        val receiver = screenReceiver ?: return
        screenReceiver = null
        runCatching { unregisterReceiver(receiver) }
            .onFailure { Log.w(TAG, "screen receiver unregister failed: ${it.javaClass.simpleName}") }
    }

    /**
     * 锁屏/息屏：先停路由与手势，再让采集端暂停并广播 control_stop reason=lock。
     * 同时清空 requestId；解锁后旧 requestId 不得复用。
     */
    private fun onScreenLocked() {
        val active = activeRequest
        val pending = pendingRequest
        val listener = P2AControlInbox.listener
        activeRequest = null
        pendingRequest = null
        translator?.reset()
        gestureRetried = false
        when {
            active != null -> {
                // router.stop 会回调 onStop -> overlay 终止态；采集端负责暂停并广播 control_stop。
                Log.i(TAG, "screen locked; stop active request=${active.requestId}")
                router.stop(active.requestId, "lock")
                if (listener != null) listener.onLock("lock") else sendStop(active, "lock")
            }
            pending != null -> {
                Log.i(TAG, "screen locked; deny pending request=${pending.requestId}")
                router.deny(pending.requestId)
                sendResult(pending, false, "lock")
                listener?.onLock("lock")
            }
            else -> listener?.onLock("lock")
        }
        P2AControlInbox.activeRequestId = ""
        overlay?.hide()
    }

    private fun allowPending() {
        runOnMain {
            val request = pendingRequest ?: return@runOnMain
            pendingRequest = null
            if (tornDown) {
                sendResult(request, false, "error")
                return@runOnMain
            }
            val current = overlay
            if (current == null || !current.showActive(request.from)) {
                router.deny(request.requestId)
                current?.showTerminal("error")
                sendResult(request, false, "error")
                P2AControlInbox.listener?.onResult(P2ARouteEvent.Result(request.requestId, false, "error"))
                return@runOnMain
            }
            if (!router.authorize(request.requestId)) {
                current.showTerminal("error")
                sendResult(request, false, "error")
                P2AControlInbox.listener?.onResult(P2ARouteEvent.Result(request.requestId, false, "error"))
                return@runOnMain
            }
            activeRequest = request
            P2AControlInbox.activeRequestId = request.requestId
            sendResult(request, true, "ok")
            P2AControlInbox.listener?.onResult(P2ARouteEvent.Result(request.requestId, true, "ok"))
        }
    }

    private fun denyPending(reason: String) {
        runOnMain {
            val request = pendingRequest ?: return@runOnMain
            pendingRequest = null
            router.deny(request.requestId)
            overlay?.showTerminal(reason)
            sendResult(request, false, reason)
            P2AControlInbox.listener?.onResult(P2ARouteEvent.Result(request.requestId, false, reason))
        }
    }

    private fun localStop() {
        runOnMain {
            val request = activeRequest
            activeRequest = null
            pendingRequest = null
            if (request != null) {
                router.stop(request.requestId, "user")
                sendStop(request)
            }
            P2AControlInbox.activeRequestId = ""
            overlay?.hide()
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun sendResult(request: P2ARouteEvent.Request, allow: Boolean, reason: String) {
        val payload = runCatching {
            ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_RESULT,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = request.requestId,
                nonce = request.nonce,
                allow = allow,
                reason = reason,
            ).encode()
        }.getOrElse {
            Log.w(TAG, "result encode failed: ${it.javaClass.simpleName}")
            return
        }
        P2AControlInbox.send(payload)
    }

    private fun sendStop(request: P2ARouteEvent.Request, reason: String = "user") {
        val payload = runCatching {
            ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_STOP,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = request.requestId,
                reason = reason,
            ).encode()
        }.getOrElse {
            Log.w(TAG, "stop encode failed: ${it.javaClass.simpleName}")
            return
        }
        P2AControlInbox.send(payload)
    }

    private fun teardown() {
        tornDown = true
        mainHandler.removeCallbacksAndMessages(null)
        P2AControlInbox.controller = null
        P2AControlInbox.stopper = null
        P2AControlInbox.activeRequestId = ""
        pendingRequest = null
        activeRequest = null
        statsReporter = null
        overlay?.destroy()
        overlay = null
    }

    override fun onInput(event: P2ARouteEvent.Input) {
        val receivedAtNs = System.nanoTime()
        val reporter = statsReporter
        val denial = P2AInjectionPolicy.denial(
            this,
            getSystemService(android.os.PowerManager::class.java).isInteractive,
            getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked,
        )
        if (denial != null) {
            lastFailure = denial
            Log.w(TAG, "input blocked: $denial")
            reporter?.reportRejected(event.requestId, event.seq)
            return
        }
        val command = translator?.translate(event)
        if (command == null) {
            // 中间事件（down/move/cancel）已被翻译器受理；不手机构建的非法动作按失败上报。
            val acceptedIntermediate = event.action == ControlPacketCodec.InputAction.DOWN ||
                event.action == ControlPacketCodec.InputAction.MOVE ||
                event.action == ControlPacketCodec.InputAction.CANCEL ||
                (event.kind == ControlPacketCodec.InputKind.SCROLL && event.action != ControlPacketCodec.InputAction.UP)
            if (acceptedIntermediate) {
                reporter?.reportAccepted(event.requestId, event.seq)
            } else {
                reporter?.reportRejected(event.requestId, event.seq)
            }
            return
        }
        when (command) {
            is P2AGestureCommand.Global -> {
                val action = when (command.action) {
                    ControlPacketCodec.InputAction.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
                    ControlPacketCodec.InputAction.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
                    ControlPacketCodec.InputAction.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
                    else -> {
                        reporter?.reportRejected(event.requestId, event.seq)
                        return
                    }
                }
                val ok = performGlobalAction(action)
                if (!ok) lastFailure = "injection_failed"
                reporter?.reportGlobal(event.requestId, event.seq, receivedAtNs, ok)
            }
            is P2AGestureCommand.Path -> dispatch(event.requestId, event.seq, receivedAtNs, command)
        }
    }

    override fun onStop(reason: String) {
        runOnMain {
            val wasActive = activeRequest != null
            activeRequest = null
            pendingRequest = null
            // lock 的 control_stop 仍在 onScreenLocked 中发送；其余停止立即失效 requestId。
            if (reason != "lock") P2AControlInbox.activeRequestId = ""
            translator?.reset()
            if (wasActive) overlay?.showTerminal(reason)
            P2AControlInbox.listener?.onStop(reason)
        }
    }

    override fun onStats(event: P2ARouteEvent.Stats) = Unit

    private fun dispatch(requestId: String, seq: Long, receivedAtNs: Long, command: P2AGestureCommand.Path) {
        gestureRetried = false
        dispatchOnce(requestId, seq, receivedAtNs, command, java.util.concurrent.atomic.AtomicBoolean(false))
    }

    private fun dispatchOnce(
        requestId: String,
        seq: Long,
        receivedAtNs: Long,
        command: P2AGestureCommand.Path,
        reported: java.util.concurrent.atomic.AtomicBoolean,
    ) {
        val path = Path().apply {
            val first = command.points.first()
            moveTo(first.x, first.y)
            for (point in command.points.drop(1)) lineTo(point.x, point.y)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, command.durationMs))
            .build()
        val callback = object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                gestureRetried = false
                lastFailure = ""
                if (reported.compareAndSet(false, true)) {
                    statsReporter?.reportPath(requestId, seq, receivedAtNs, true)
                }
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (reported.get()) return
                if (gestureRetried) {
                    lastFailure = "injection_failed"
                    Log.w(TAG, "gesture cancelled after retry")
                    if (reported.compareAndSet(false, true)) {
                        statsReporter?.reportPath(requestId, seq, receivedAtNs, false)
                    }
                    return
                }
                gestureRetried = true
                dispatchOnce(requestId, seq, receivedAtNs, command, reported)
            }
        }
        val accepted = dispatchGesture(gesture, callback, null)
        if (!accepted && !gestureRetried) {
            gestureRetried = true
            dispatchOnce(requestId, seq, receivedAtNs, command, reported)
        } else if (!accepted) {
            lastFailure = "injection_failed"
            if (reported.compareAndSet(false, true)) {
                statsReporter?.reportPath(requestId, seq, receivedAtNs, false)
            }
        }
    }

    fun lastFailure(): String = lastFailure

    companion object {
        private const val TAG = "AirMirrorP2AInput"

        @Volatile
        private var connected = false

        fun isConnected(): Boolean = connected

        /** 测试/授权页可重置连接态。 */
        fun setConnectedForTest(value: Boolean) {
            connected = value
        }
    }
}
