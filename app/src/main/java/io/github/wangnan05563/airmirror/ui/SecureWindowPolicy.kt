package io.github.wangnan05563.airmirror.ui

/**
 * T08698：FLAG_SECURE 的判定从这里出，便于纯 JVM 单测覆盖，不用把 Activity 拖进测试。
 *
 * 规则很窄——只有「可调试构建」且「设备上显式写了逃生开关」两个条件同时成立才放行；
 * 正式包 `android:debuggable` 为 false，第一项永远不成立，因此正式包无论如何都带 FLAG_SECURE。
 */
object SecureWindowPolicy {

    /** 全局设置键；adb 写 1 生效，删掉或写 0 立即恢复保护。 */
    const val DEBUG_DISABLE_KEY = "airmirror_debug_secure_window_off"

    fun shouldApply(debuggable: Boolean, debugFlagSet: Boolean): Boolean = !(debuggable && debugFlagSet)
}
