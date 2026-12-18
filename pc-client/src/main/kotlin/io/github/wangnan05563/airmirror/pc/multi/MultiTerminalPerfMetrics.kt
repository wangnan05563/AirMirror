package io.github.wangnan05563.airmirror.pc.multi

/**
 * 四期性能/稳定性验收口径（PRD §5 NFR-01~NFR-08）与纯计算工具。
 *
 * 这些函数只做可复核的统计与门禁判断，不读取或伪造真实设备数据；
 * 真实 6~9 台 Android 局域网实测需由验证环境提供样本后调用同一口径判定。
 */
object MultiTerminalPerfMetrics {
    const val NFR01_SYNC_LATENCY_P95_MS = 150.0
    const val NFR02_DEVIATION_P95_MS = 120.0
    const val NFR03_SUCCESS_RATE = 0.99
    const val NFR04_SLAVE_MIN_FPS = 10
    const val NFR04_FOCUSED_MIN_FPS = 20
    const val NFR05_MAX_CPU_PERCENT = 35.0
    const val NFR05_MAX_MEMORY_DELTA_MB = 150.0
    const val NFR06_FIRST_FRAME_MAX_MS = 1_500L
    const val NFR07_STOP_RELEASE_MAX_MS = 1_000L
    const val NFR08_MIN_MINUTES = 30
    const val NFR08_MIN_DEVICES = 9
    const val NFR08_MIN_SYNC_TOGGLES = 10

    data class GateResult(
        val id: String,
        val measured: Double,
        val threshold: Double,
        val passed: Boolean,
        val detail: String,
    )

    /** NFR-03：注入成功数 / 合法发送数；无样本时按 0 处理。 */
    fun successRate(success: Long, attempted: Long): Double {
        if (attempted <= 0L) return 0.0
        return success.coerceIn(0L, attempted).toDouble() / attempted.toDouble()
    }

    fun meetsSuccessRate(success: Long, attempted: Long, target: Double = NFR03_SUCCESS_RATE): Boolean =
        attempted > 0L && successRate(success, attempted) >= target

    fun inputSuccessGate(success: Long, attempted: Long): GateResult {
        val measured = successRate(success, attempted)
        return GateResult(
            id = "NFR-03",
            measured = measured,
            threshold = NFR03_SUCCESS_RATE,
            passed = attempted > 0L && measured >= NFR03_SUCCESS_RATE,
            detail = "$success/$attempted",
        )
    }

    /** 批量签到成功率：成功台数 / 全部目标台数（成功、失败、未授权、已取消）。 */
    fun batchSuccessRate(summary: BatchCheckinResultSummary): Double =
        successRate(summary.success.toLong(), summary.total.toLong())

    fun batchSuccessGate(summary: BatchCheckinResultSummary): GateResult {
        val measured = batchSuccessRate(summary)
        return GateResult(
            id = "AC-11/NFR-03",
            measured = measured,
            threshold = NFR03_SUCCESS_RATE,
            passed = summary.total > 0 && measured >= NFR03_SUCCESS_RATE,
            detail = "${summary.success}/${summary.total}",
        )
    }
}