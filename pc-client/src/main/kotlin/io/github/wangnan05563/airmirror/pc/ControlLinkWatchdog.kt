package io.github.wangnan05563.airmirror.pc

/**
 * A2P 控制链路的存活判据：控制期间定时发 PING，收到 PONG 才刷新存活时间。
 *
 * 断网时 TCP 写缓冲会继续接受视频帧，单看写异常或写成功都会把释放拖到 3 秒重连窗之后；
 * 应用层往返应答消失超过 800ms 即视为断线，主动释放注入器；留 200ms 给线程调度，
 * 保证从断网到释放控制在 1 秒验收线内。
 */
internal object ControlLinkWatchdog {
    const val RELEASE_AFTER_MS = 800L
    private const val NANOS_PER_MS = 1_000_000L

    fun shouldRelease(nowNanos: Long, lastLivenessNanos: Long): Boolean {
        if (lastLivenessNanos <= 0L) return false
        val elapsed = nowNanos - lastLivenessNanos
        return elapsed >= RELEASE_AFTER_MS * NANOS_PER_MS
    }
}
