package io.github.wangnan05563.airmirror.p2a

/**
 * P2A 采集生命周期硬口径（PRD FR-13.9）：
 * IDLE → CONSENT_REQUIRED → FOREGROUND → CAPTURING → STOPPING → RELEASED。
 * 只允许前台点击“开始共享”进入 CONSENT_REQUIRED；撤销/系统回收必须同步停编码并释放。
 */
enum class P2ACaptureState {
    IDLE,
    CONSENT_REQUIRED,
    FOREGROUND,
    CAPTURING,
    STOPPING,
    RELEASED,
}

class P2ACaptureLifecycle(private val listener: Listener) {

    interface Listener {
        fun onState(state: P2ACaptureState)
        /** 暂停采集/释放注入；实现方必须在 1 秒内完成。 */
        fun onStopCapture()
        /** 发送 control_stop reason=<reason>。 */
        fun onStopBroadcast(reason: String)
    }

    @Volatile
    var state: P2ACaptureState = P2ACaptureState.IDLE
        private set

    @Volatile
    var lastError: String = ""
        private set

    /** 用户在前台点击“开始共享”才允许请求系统授权。 */
    @Synchronized
    fun requestConsent(activityForeground: Boolean): Boolean {
        if (activityForeground && state == P2ACaptureState.IDLE) {
            move(P2ACaptureState.CONSENT_REQUIRED)
            return true
        }
        lastError = P2AFgsPolicy.FOREGROUND_SERVICE_DENIED
        return false
    }

    /** MediaProjection 授权通过且 startForeground 成功。 */
    @Synchronized
    fun onForegroundReady(): Boolean {
        if (state != P2ACaptureState.CONSENT_REQUIRED && state != P2ACaptureState.FOREGROUND) return false
        if (state == P2ACaptureState.CONSENT_REQUIRED) move(P2ACaptureState.FOREGROUND)
        return true
    }

    /** 首帧编码前。 */
    @Synchronized
    fun markCapturing(): Boolean {
        if (state != P2ACaptureState.FOREGROUND) return false
        move(P2ACaptureState.CAPTURING)
        return true
    }

    /**
     * 锁屏/息屏：1 秒内停止注入并暂停采集，广播 control_stop reason=lock。
     * MVP 不提供“锁屏继续共享”，授权句柄不再复用；解锁后必须重新请求授权。
     */
    @Synchronized
    fun onBackgroundOrLock(): Boolean {
        if (state != P2ACaptureState.FOREGROUND && state != P2ACaptureState.CAPTURING) return false
        return stop("lock")
    }

    /** MediaProjection.Callback.onStop / 用户撤销 / 系统回收。 */
    fun onProjectionRevoked(): Boolean = stop("projection_revoked")

    /** 主动停止或错误收口；同步释放，必须在 1 秒内返回。 */
    @Synchronized
    fun stop(reason: String): Boolean {
        if (reason.isBlank()) return false
        if (state == P2ACaptureState.IDLE || state == P2ACaptureState.RELEASED) return false
        if (state != P2ACaptureState.STOPPING) move(P2ACaptureState.STOPPING)
        listener.onStopCapture()
        listener.onStopBroadcast(reason)
        move(P2ACaptureState.RELEASED)
        return true
    }

    private fun move(next: P2ACaptureState) {
        state = next
        listener.onState(next)
    }
}
