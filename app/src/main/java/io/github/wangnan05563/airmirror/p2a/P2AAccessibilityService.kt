package io.github.wangnan05563.airmirror.p2a

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Build
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.annotation.RequiresApi
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine

/** Android 被控端与授权 UI 的最小桥；只传事件，不暴露节点内容。 */
object P2AControlInbox {
    interface Listener {
        fun onRequest(event: P2ARouteEvent.Request)
        fun onResult(event: P2ARouteEvent.Result)
        fun onStop(reason: String)
        fun onRevoked(reason: String)
    }

    @Volatile
    var listener: Listener? = null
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
    private var gestureRetried = false
    private var lastFailure = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        connected = true
        val metrics = resources.displayMetrics
        translator = P2AGestureTranslator(metrics.widthPixels, metrics.heightPixels)
        Log.i(TAG, "accessibility connected api=${Build.VERSION.SDK_INT}")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        connected = false
        P2AControlInbox.listener?.onRevoked("accessibility_revoked")
        translator?.reset()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        connected = false
        P2AControlInbox.listener?.onRevoked("accessibility_revoked")
        super.onDestroy()
    }

    /** 由传输层拿到 CONTROL payload 后调用；返回错误码供 PC 回写。 */
    fun onControlPayload(payload: ByteArray): String = router.route(payload).error

    override fun onRequest(event: P2ARouteEvent.Request) {
        P2AControlInbox.listener?.onRequest(event)
    }

    override fun onResult(event: P2ARouteEvent.Result) {
        P2AControlInbox.listener?.onResult(event)
    }

    override fun onInput(event: P2ARouteEvent.Input) {
        val denial = P2AInjectionPolicy.denial(
            this,
            getSystemService(android.os.PowerManager::class.java).isInteractive,
            getSystemService(android.app.KeyguardManager::class.java).isKeyguardLocked,
        )
        if (denial != null) {
            lastFailure = denial
            Log.w(TAG, "input blocked: $denial")
            return
        }
        val command = translator?.translate(event) ?: return
        when (command) {
            is P2AGestureCommand.Global -> {
                val action = when (command.action) {
                    ControlPacketCodec.InputAction.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
                    ControlPacketCodec.InputAction.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
                    ControlPacketCodec.InputAction.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
                    else -> return
                }
                if (!performGlobalAction(action)) lastFailure = "injection_failed"
            }
            is P2AGestureCommand.Path -> dispatch(command)
        }
    }

    override fun onStop(reason: String) {
        translator?.reset()
        P2AControlInbox.listener?.onStop(reason)
    }

    override fun onStats(event: P2ARouteEvent.Stats) = Unit

    private fun dispatch(command: P2AGestureCommand.Path) {
        gestureRetried = false
        dispatchOnce(command)
    }

    private fun dispatchOnce(command: P2AGestureCommand.Path) {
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
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                if (gestureRetried) {
                    lastFailure = "injection_failed"
                    Log.w(TAG, "gesture cancelled after retry")
                    return
                }
                gestureRetried = true
                dispatchOnce(command)
            }
        }
        val accepted = dispatchGesture(gesture, callback, null)
        if (!accepted && !gestureRetried) {
            gestureRetried = true
            dispatchOnce(command)
        } else if (!accepted) {
            lastFailure = "injection_failed"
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
