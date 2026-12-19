package io.github.wangnan05563.airmirror.media

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log

/**
 * 接收端有没有能出声的地方（PRD FR-09 异常「未检测到扬声器」）。
 *
 * 判不出来时按「有」处理：老系统不给设备清单，不能因为查不到就把声音关掉。
 * 安卓电视盒子的系统输出枚举并不可靠：HDMI 已接通时 [AudioManager.getDevices] 仍可能返回空清单
 * 或只有 [AudioDeviceInfo.TYPE_UNKNOWN]，所以电视形态的设备一律按「有输出」放行，交给 [AudioOut] 尝试播放。
 */
object AudioDevices {

    private const val TAG = "AirMirrorAudio"

    fun hasOutput(context: Context): Boolean {
        val television = isTelevision(context)
        val manager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return true
        val volume = runCatching {
            manager.getStreamVolume(AudioManager.STREAM_MUSIC) to manager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        }.getOrNull()
        Log.i(TAG, "media volume=${volume?.first ?: -1}/${volume?.second ?: -1} tv=$television")
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return true
        val devices = runCatching { manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrNull() ?: return true
        if (devices.isEmpty()) {
            // 空清单只说明系统没枚举出来，不等于没有扬声器/HDMI 输出，不能因此跳过整条音频管线
            Log.i(TAG, "audio outputs: none reported, assume available")
            return true
        }
        Log.i(TAG, "audio outputs: ${devices.joinToString { it.type.toString() }}")
        if (television) return true
        // 只剩一个「耳机插着但没人听」之类的输出也不当有：至少要有一台能外放或已插入的输出
        return devices.any { it.type != AudioDeviceInfo.TYPE_UNKNOWN }
    }

    /** 电视盒子/Android TV：系统可能不把 HDMI 输出列进 getDevices，按电视形态兜底。 */
    private fun isTelevision(context: Context): Boolean {
        val pm = context.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
            pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION)
        ) {
            return true
        }
        val uiMode = context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        return uiMode == Configuration.UI_MODE_TYPE_TELEVISION
    }
}