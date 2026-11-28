package io.github.wangnan05563.airmirror.p2a

import android.content.Context
import android.os.Build
import io.github.wangnan05563.airmirror.pairing.DeviceStore
import io.github.wangnan05563.airmirror.protocol.Handshake

/** AC-14：P2A 权限门在 UI 与握手两处使用同一份判定。 */
enum class P2APermissionMode {
    READ_ONLY,
    NEEDS_CONTROL_OPT_IN,
    NEEDS_ACCESSIBILITY,
    READY,
}

data class P2APermissionState(
    val api: Int,
    val controlEnabled: Boolean,
    val accessibilityEnabled: Boolean,
) {
    val apiSupported: Boolean get() = api >= P2AInjectionPolicy.MIN_API

    /** 被控入口（PC 端“远程 Android”）是否可用：API 24+、总开关开启、无障碍已启用。 */
    val canControl: Boolean get() = apiSupported && controlEnabled && accessibilityEnabled

    val mode: P2APermissionMode
        get() = when {
            !apiSupported -> P2APermissionMode.READ_ONLY
            !controlEnabled -> P2APermissionMode.NEEDS_CONTROL_OPT_IN
            !accessibilityEnabled -> P2APermissionMode.NEEDS_ACCESSIBILITY
            else -> P2APermissionMode.READY
        }

    val capabilityBits: Int get() = if (canControl) Handshake.Capability.CONTROL_P2A else 0

    val statusText: String
        get() = when (mode) {
            P2APermissionMode.READ_ONLY ->
                "本机 Android 版本过低（需 7.0/API 24+），只能作为控制端查看，不能被电脑控制。"
            P2APermissionMode.NEEDS_CONTROL_OPT_IN ->
                "先开启「允许被控制」，电脑才能发起 P2A 请求。"
            P2APermissionMode.NEEDS_ACCESSIBILITY ->
                "已允许被控制；还需开启「AirMirror 控制服务」无障碍权限，否则入口保持灰色。"
            P2APermissionMode.READY ->
                "可被电脑控制；每次会话仍需你在授权弹窗确认。"
        }
}

object P2APermissionWizard {
    fun evaluate(api: Int, controlEnabled: Boolean, accessibilityEnabled: Boolean) =
        P2APermissionState(api, controlEnabled, accessibilityEnabled)

    /** 实时读系统无障碍开关；API 24 以下直接判不支持，不再读系统设置。 */
    fun state(context: Context, controlEnabled: Boolean = DeviceStore(context).controlEnabled()): P2APermissionState =
        evaluate(
            Build.VERSION.SDK_INT,
            controlEnabled,
            P2AInjectionPolicy.isServiceEnabled(context),
        )

    /** 只把已授权的 P2A 位并入握手能力；未满足门禁时一个位也不发。 */
    fun advertisedCapabilities(base: Int, state: P2APermissionState): Int = base or state.capabilityBits
}
