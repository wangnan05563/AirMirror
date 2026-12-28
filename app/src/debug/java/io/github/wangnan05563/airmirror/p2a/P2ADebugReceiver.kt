package io.github.wangnan05563.airmirror.p2a

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec

/**
 * 仅 debug 包：把一条 P2A CONTROL 载荷从 adb 注入无障碍服务，用于在模拟器/真机上
 * 复核 TYPE_ACCESSIBILITY_OVERLAY 的授权弹窗与常驻 banner；release 不注册。
 */
class P2ADebugReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_ROUTE -> route(intent)
            ACTION_CONTROL_UI -> controlUi(intent)
        }
    }

    private fun route(intent: Intent) {
        val payload = intent.getStringExtra(EXTRA_PAYLOAD)
            ?: intent.getStringExtra(EXTRA_PAYLOAD64)?.let {
                android.util.Base64.decode(it, android.util.Base64.NO_WRAP).decodeToString()
            }
            ?: return
        // 仅 debug 源集：adb 本地注入入口，模拟一条已授权的安全会话（不经过网络明文门禁）。
        val error = P2AControlInbox.receive(payload.toByteArray(Charsets.UTF_8), secure = true)
        Log.i(TAG, "debug p2a payload len=${payload.length} routed error=${error.ifEmpty { "none" }}")
    }

    /**
     * T06956：不依赖另一台发送端，直接把 ReceiverActivity 的 ControlOverlayView
     * 推进到指定状态，供按钮级 bounds / InsetsSource 取证。
     */
    private fun controlUi(intent: Intent) {
        val listener = P2AControlInbox.listener ?: run {
            Log.w(TAG, "debug control ui ignored: no receiver activity listener")
            return
        }
        val requestId = DEBUG_REQUEST_ID
        when (intent.getStringExtra(EXTRA_PHASE) ?: PHASE_ACTIVE) {
            PHASE_REQUESTED -> listener.onRequest(
                P2ARouteEvent.Request(
                    requestId = requestId,
                    nonce = "debug-nonce-00000001",
                    from = intent.getStringExtra(EXTRA_DEVICE) ?: "调试电脑",
                    sid = "debug-session",
                    controllerType = ControlPacketCodec.ControllerType.DESKTOP,
                ),
            )
            PHASE_ACTIVE -> listener.onResult(P2ARouteEvent.Result(requestId, true, "ok"))
            PHASE_STOP -> listener.onStop("user")
            else -> Log.w(TAG, "debug control ui ignored: unknown phase")
        }
    }

    companion object {
        private const val TAG = "AirMirrorP2ADebug"
        const val ACTION_ROUTE = "io.github.wangnan05563.airmirror.DEBUG_P2A_ROUTE"
        const val ACTION_CONTROL_UI = "io.github.wangnan05563.airmirror.DEBUG_CONTROL_UI"
        const val EXTRA_PAYLOAD = "payload"
        const val EXTRA_PAYLOAD64 = "payload64"
        const val EXTRA_PHASE = "phase"
        const val EXTRA_DEVICE = "device"
        const val PHASE_REQUESTED = "requested"
        const val PHASE_ACTIVE = "active"
        const val PHASE_STOP = "stop"
        /** 必须满足协议层 16 字节下限，停止按钮才会真正回 control_stop。 */
        const val DEBUG_REQUEST_ID = "debug-control-active-0001"
    }
}
