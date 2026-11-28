package io.github.wangnan05563.airmirror.p2a

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/**
 * 仅 debug 包：把一条 P2A CONTROL 载荷从 adb 注入无障碍服务，用于在模拟器/真机上
 * 复核 TYPE_ACCESSIBILITY_OVERLAY 的授权弹窗与常驻 banner；release 不注册。
 */
class P2ADebugReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_ROUTE) return
        val payload = intent.getStringExtra(EXTRA_PAYLOAD)
            ?: intent.getStringExtra(EXTRA_PAYLOAD64)?.let {
                android.util.Base64.decode(it, android.util.Base64.NO_WRAP).decodeToString()
            }
            ?: return
        val error = P2AControlInbox.receive(payload.toByteArray(Charsets.UTF_8))
        Log.i(TAG, "debug p2a payload len=${payload.length} routed error=${error.ifEmpty { "none" }}")
    }

    companion object {
        private const val TAG = "AirMirrorP2ADebug"
        const val ACTION_ROUTE = "io.github.wangnan05563.airmirror.DEBUG_P2A_ROUTE"
        const val EXTRA_PAYLOAD = "payload"
        const val EXTRA_PAYLOAD64 = "payload64"
    }
}
