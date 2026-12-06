package io.github.wangnan05563.airmirror.debug

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import io.github.wangnan05563.airmirror.media.AudioOut

/**
 * T07194：仅 debug 包，用 adb 切换接收端 AudioOut 的默认低延迟档，
 * 让同一构建能在真实会话里做「默认档 / 低延迟档」A/B，无需为每腿重装不同 APK。
 */
class DebugAudioModeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        // 空广播不能隐式开启；必须显式带 low_latency=true/false，避免 adb/第三方误触发。
        if (!intent.hasExtra(EXTRA_LOW_LATENCY)) {
            Log.w(TAG, "ignored $ACTION without $EXTRA_LOW_LATENCY")
            return
        }
        AudioOut.lowLatencyDefault = intent.getBooleanExtra(EXTRA_LOW_LATENCY, false)
        Log.i(TAG, "lowLatencyDefault=${AudioOut.lowLatencyDefault}")
    }

    companion object {
        private const val TAG = "AirMirrorDebugAudio"
        const val ACTION = "io.github.wangnan05563.airmirror.DEBUG_AUDIO_MODE"
        const val EXTRA_LOW_LATENCY = "low_latency"
    }
}
