package io.github.wangnan05563.airmirror.receiver

/**
 * FS-10 保留窗口：连接意外中断后为同一台发送端保留会话 30 秒。
 *
 * 窗口内只接受该设备带恢复标记的重新握手；其他设备一律拒绝，避免断线一瞬被抢占。
 * 过期即失效，调用方按「电视已重启 / 超时」收口，不做无限等待。
 *
 * T06827：窗口带上被切断那次会话的**验签公钥**。续会请求必须重新递上同一把公钥对应的持有证明，
 * 否则同一局域网里任何知道 deviceId 的设备都能在断线 30 秒内接走这块屏。
 */
class RecoveryWindow(
    private val windowMillis: Long = DEFAULT_WINDOW_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** [deviceKey] 为空表示那次会话来自不认识身份锚的老发送端，续会同样只能按老口径认。 */
    data class Holder(val deviceId: String, val deviceName: String, val deadline: Long, val deviceKey: String = "")

    private var holder: Holder? = null

    @Synchronized
    fun open(
        deviceId: String,
        deviceName: String,
        deviceKey: String = "",
    ): Holder {
        val entry = Holder(deviceId, deviceName, now() + windowMillis, deviceKey)
        holder = entry
        return entry
    }

    /** 当前仍有效的保留；过期即清理并返回 null。 */
    @Synchronized
    fun active(): Holder? {
        val entry = peek() ?: return null
        if (now() >= entry.deadline) {
            holder = null
            return null
        }
        return entry
    }

    /** 只看不清：等待线程用它区分「被续会/主动关闭」与「到点过期」。 */
    @Synchronized
    fun peek(): Holder? = holder

    /** 到点才清空并返回 true；已被续会或关闭时返回 false。 */
    @Synchronized
    fun expire(deviceId: String): Boolean {
        val entry = holder ?: return false
        if (entry.deviceId != deviceId || now() < entry.deadline) return false
        holder = null
        return true
    }

    @Synchronized
    fun matches(deviceId: String): Boolean = active()?.deviceId == deviceId

    /**
     * 续会准入：设备标识与身份锚必须同时对上，只有窗口内那次会话验签过的同一把公钥才能接走这块屏。
     * 空锚只与空锚相认——老发送端没有身份锚，续会仍按旧口径放行；但带着新公钥来接手别人的断线会话不算续会。
     */
    @Synchronized
    fun resumable(deviceId: String, deviceKey: String): Boolean {
        val entry = active()?.takeIf { it.deviceId == deviceId } ?: return false
        return entry.deviceKey == deviceKey
    }

    @Synchronized
    fun close() {
        holder = null
    }

    companion object {
        const val DEFAULT_WINDOW_MS = 30_000L
    }
}