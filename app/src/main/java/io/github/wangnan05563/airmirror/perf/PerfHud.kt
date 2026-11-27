package io.github.wangnan05563.airmirror.perf

/**
 * TV 画质/延迟 HUD 的一帧只读快照（REQ-018）。
 *
 * 数据全部来自接收会话已有的收流计数与 [FrameLatency] 分位桶，不新增采集链路，
 * 也不进投屏协议。字段用整型保存，避免在 UI 层比较浮点时受到 NaN/Inf 影响；
 * [UNKNOWN] 表示本轮还没有有效样本，界面必须显示「--」，不能写成 0。
 */
data class PerfHudSnapshot(
    /** 帧率 ×100（如 6.25fps 记 625）；[UNKNOWN] 表示窗口未建立或没有新帧。 */
    val fpsX100: Int = UNKNOWN,
    /** 授权通过到首帧上屏的毫秒数；[UNKNOWN] 表示尚未出首帧。 */
    val firstFrameAuthMs: Long = UNKNOWN_LONG,
    /** 等关键帧丢帧 + 晚到丢帧的累计数；[UNKNOWN] 表示无会话。 */
    val dropped: Long = UNKNOWN_LONG,
    /** 已收到的视频帧数；[UNKNOWN] 表示无会话。 */
    val received: Long = UNKNOWN_LONG,
    /** 端到端 P90 延迟；[UNKNOWN] 表示没有有效延迟样本。 */
    val p90Ms: Long = UNKNOWN_LONG,
    /** 端到端 P95 延迟；[UNKNOWN] 表示没有有效延迟样本。 */
    val p95Ms: Long = UNKNOWN_LONG,
) {
    companion object {
        const val UNKNOWN = -1
        const val UNKNOWN_LONG = -1L
    }
}

/**
 * HUD 文案的纯函数渲染：4 行固定顺序，方便 TV 1080p 下快速扫读，也方便 JVM 单测。
 *
 * 行序按「先看流畅度，再看首帧，最后看损失与延迟」：帧率、首帧、丢帧、延迟。
 */
object PerfHudText {

    fun render(snapshot: PerfHudSnapshot): String = buildString {
        append("帧率 ").append(fpsText(snapshot.fpsX100)).append('\n')
        append("首帧 ").append(msText(snapshot.firstFrameAuthMs)).append('\n')
        append("丢帧 ").append(dropText(snapshot.dropped, snapshot.received)).append('\n')
        append("延迟 ").append(latencyText(snapshot.p90Ms))
    }

    private fun fpsText(fpsX100: Int): String {
        if (fpsX100 < 0) return "--"
        val whole = fpsX100 / 100
        val fraction = fpsX100 % 100
        return if (fraction == 0) "$whole fps" else "$whole.${fraction.toString().padStart(2, '0')} fps"
    }

    private fun msText(ms: Long): String = if (ms < 0L) "--" else "$ms ms"

    private fun dropText(dropped: Long, received: Long): String =
        if (dropped < 0L || received < 0L) "--" else "$dropped / 收 $received"

    private fun latencyText(p90Ms: Long): String = if (p90Ms < 0L) "--" else "P90 $p90Ms ms"
}
