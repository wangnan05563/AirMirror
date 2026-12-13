package io.github.wangnan05563.airmirror.pc

/**
 * A2P 控制链路的存活判据：视频帧持续成功写出即视为链路存活。
 *
 * 断网时 TCP 写可能先失败，也可能把数据压进发送缓冲后长时间不报错；只看异常会让
 * 按键释放拖到 3 秒重连窗之后。这里用「最后一帧成功写出的时间」做硬上限，保证
 * 控制期间 1 秒没有成功写出就主动释放注入器。
 */
internal object ControlLinkWatchdog {
    const val RELEASE_AFTER_MS = 1_000L
    private const val NANOS_PER_MS = 1_000_000L

    fun shouldRelease(nowNanos: Long, lastFrameNanos: Long): Boolean {
        if (lastFrameNanos <= 0L) return false
        val elapsed = nowNanos - lastFrameNanos
        return elapsed >= RELEASE_AFTER_MS * NANOS_PER_MS
    }
}
