package io.github.wangnan05563.airmirror.ui

/**
 * T08698 / T09199：FLAG_SECURE 的判定从这里出，便于纯 JVM 单测覆盖，不用把 Activity 拖进测试。
 *
 * 调试包默认不挂 FLAG_SECURE，让测试人员可以直接截图记录现场，不需要先执行 adb 命令；
 * 正式包 `android:debuggable` 为 false，恒受保护，避免投屏码/二维码/PIN 进入相册、最近任务与录屏。
 * 调试包如果确实需要临时开启保护，可在设备上写全局设置 [DEBUG_SECURE_KEY]=1。
 */
object SecureWindowPolicy {

    /** 调试包临时恢复保护的全局设置键；默认 0（允许截图）。 */
    const val DEBUG_SECURE_KEY = "airmirror_debug_secure_window_on"

    fun shouldApply(debuggable: Boolean, debugSecureOn: Boolean): Boolean = !debuggable || debugSecureOn
}