package io.github.wangnan05563.airmirror.ui

/**
 * Android 息屏/锁屏注入门禁（FR-08 / AC-23）：
 * 屏幕关闭或 Keyguard 锁定后 1 秒内必须 0 注入并释放 PC 按键；解锁后不自动恢复，
 * 必须重新走授权。
 */
class ControlScreenStateGate(
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private var screenOn = true
    private var keyguardLocked = false
    private var stopped = false
    private var lastTransitionMs: Long? = null
    private var onInterrupt: (() -> Unit)? = null

    fun onInterrupt(listener: () -> Unit) {
        onInterrupt = listener
    }

    /** 返回当前是否允许注入；任一不安全条件成立即回调停止并释放。 */
    fun update(screenOn: Boolean, keyguardLocked: Boolean): Boolean {
        val safe = screenOn && !keyguardLocked
        if (!safe && !stopped) {
            stopped = true
            lastTransitionMs = nowMs()
            onInterrupt?.invoke()
        }
        this.screenOn = screenOn
        this.keyguardLocked = keyguardLocked
        // 解锁只恢复屏幕状态，不解除中断闩锁；必须由新的 control_result 调用 markAuthorized。
        return safe
    }

    fun canInject(): Boolean = screenOn && !keyguardLocked && !stopped

    /** 新的授权会话建立后显式解除闩锁；旧授权不得复用。 */
    fun markAuthorized() {
        stopped = false
    }

    /** 手机端收到 CONTROL_STOP 后置为停止；此后即使屏幕亮也不能继续注入。 */
    fun markStopped() {
        stopped = true
        lastTransitionMs = nowMs()
    }

    fun interruptedAtMs(): Long? = lastTransitionMs
}
