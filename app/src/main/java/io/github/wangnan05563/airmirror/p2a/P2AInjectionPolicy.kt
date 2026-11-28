package io.github.wangnan05563.airmirror.p2a

import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.provider.Settings
import io.github.wangnan05563.airmirror.protocol.ControlErrorCode

/** P2A 注入权限门：API 24+、无障碍服务已连接、锁屏/安全窗口不可注入。 */
object P2AInjectionPolicy {
    const val MIN_API = 24

    fun apiSupported(api: Int = Build.VERSION.SDK_INT): Boolean = api >= MIN_API

    fun isServiceEnabled(context: Context): Boolean {
        if (!apiSupported()) return false
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ).orEmpty()
        val expected = ComponentName(context, P2AAccessibilityService::class.java)
        return enabled.split(':').mapNotNull(ComponentName::unflattenFromString).any { it == expected }
    }

    /** P2A 总开关（设备本地），默认关闭；路由层每次请求/注入都实时读取。 */
    fun isControlEnabled(context: Context): Boolean =
        io.github.wangnan05563.airmirror.pairing.DeviceStore(context).controlEnabled()

    /** null 表示可以注入；否则返回 UI 可直接展示的拒绝码。 */
    fun denial(context: Context, screenInteractive: Boolean, keyguardLocked: Boolean): String? {
        if (!apiSupported()) return ControlErrorCode.UNSUPPORTED.wire
        if (!isServiceEnabled(context)) return ControlErrorCode.ACCESSIBILITY_REVOKED.wire
        if (!P2AAccessibilityService.isConnected()) return ControlErrorCode.ACCESSIBILITY_REVOKED.wire
        if (!screenInteractive || keyguardLocked) return ControlErrorCode.DESKTOP_LOCKED.wire
        return null
    }
}
