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

    /**
     * NFR-01 单向送达时延估算：`(t1 - t0 - latencyMs) / 2`，
     * 其中 `ackMs = t1 - t0` 来自 `input_stats` 回传时刻与 PC 发出时刻之差，`latencyMs` 为被控端回报的本机注入耗时。
     * 协议 v1 无发送时间戳，该值只是近似值。
     */
    fun estimatedOneWayLatencyMs(ackMs: Long, injectedLatencyMs: Long): Double =
        (ackMs - injectedLatencyMs).coerceAtLeast(0L) / 2.0

    /** P95（最近秩，空样本返回 0），样本越少越保守。 */
    fun p95(values: List<Double>): Double {
        if (values.isEmpty()) return 0.0
        val sorted = values.sorted()
        val index = (kotlin.math.ceil(sorted.size * 0.95).toInt() - 1).coerceIn(0, sorted.size - 1)
        return sorted[index]
    }

    fun p95Long(values: List<Long>): Double = p95(values.map { it.toDouble() })

    /** NFR-01 同步指令延迟门禁：样本数不少于 300 才判定，P95 ≤ 150ms。 */
    fun syncLatencyGate(estimatedOneWayMs: List<Double>): GateResult {
        val measured = p95(estimatedOneWayMs)
        return GateResult(
            id = "NFR-01",
            measured = measured,
            threshold = NFR01_SYNC_LATENCY_P95_MS,
            passed = estimatedOneWayMs.size >= NFR01_MIN_SAMPLES && measured <= NFR01_SYNC_LATENCY_P95_MS,
            detail = "samples=${estimatedOneWayMs.size}",
        )
    }

    const val NFR01_MIN_SAMPLES = 300

    /** 采集同步指令送达估算样本，按 NFR-01 口径输出 P95 与门禁结果。 */
    class SyncLatencySampler(private val capacity: Int = 8192) {
        private val samples = ArrayDeque<Double>()

        fun recordFromAck(ackMs: Long, injectedLatencyMs: Long): Double {
            val estimate = estimatedOneWayLatencyMs(ackMs, injectedLatencyMs)
            synchronized(samples) {
                if (samples.size >= capacity.coerceAtLeast(1)) samples.removeFirst()
                samples.addLast(estimate)
            }
            return estimate
        }

        fun count(): Int = synchronized(samples) { samples.size }

        fun snapshot(): List<Double> = synchronized(samples) { samples.toList() }

        fun estimatedP95Ms(): Double = p95(snapshot())

        fun gate(): GateResult = syncLatencyGate(snapshot())

        fun meetsNfr01(): Boolean = gate().passed
    }

    /**
     * NFR-02 单事件组跨设备触达偏差上界：`ack_i = t1_i - t0`，
     * 取组内 `max(ack_i) - min(ack_i)`；传入注入耗时列表时可改算 `(ack_i - latencyMs_i)` 极差。
     */
    fun crossDeviceRangeMs(acksMs: List<Long>, injectedLatenciesMs: List<Long>? = null): Long {
        if (acksMs.size < 2) return 0L
        val values = if (injectedLatenciesMs != null && injectedLatenciesMs.size == acksMs.size) {
            acksMs.indices.map { (acksMs[it] - injectedLatenciesMs[it]).coerceAtLeast(0L) }
        } else {
            acksMs
        }
        return values.max() - values.min()
    }

    fun crossDeviceDeviationP95(groupAcksMs: List<List<Long>>): Double =
        p95Long(groupAcksMs.filter { it.size >= 2 }.map { crossDeviceRangeMs(it) })

    fun crossDeviceDeviationGate(groupAcksMs: List<List<Long>>): GateResult {
        val validGroups = groupAcksMs.count { it.size >= 2 }
        val measured = crossDeviceDeviationP95(groupAcksMs)
        return GateResult(
            id = "NFR-02",
            measured = measured,
            threshold = NFR02_DEVIATION_P95_MS,
            passed = validGroups > 0 && measured <= NFR02_DEVIATION_P95_MS,
            detail = "groups=$validGroups",
        )
    }

    /** 按事件组采集各从控 ack（或扣注入耗时后的值）极差并输出 P95 门禁。 */
    class CrossDeviceDeviationSampler(private val capacity: Int = 8192) {
        private val ranges = ArrayDeque<Long>()

        fun recordGroup(acksMs: List<Long>, injectedLatenciesMs: List<Long>? = null): Long {
            if (acksMs.size < 2) return 0L
            val range = crossDeviceRangeMs(acksMs, injectedLatenciesMs)
            synchronized(ranges) {
                if (ranges.size >= capacity.coerceAtLeast(1)) ranges.removeFirst()
                ranges.addLast(range)
            }
            return range
        }

        fun count(): Int = synchronized(ranges) { ranges.size }

        fun snapshot(): List<Long> = synchronized(ranges) { ranges.toList() }

        fun deviationP95Ms(): Double = p95Long(snapshot())

        fun gate(): GateResult = GateResult(
            id = "NFR-02",
            measured = deviationP95Ms(),
            threshold = NFR02_DEVIATION_P95_MS,
            passed = count() > 0 && deviationP95Ms() <= NFR02_DEVIATION_P95_MS,
            detail = "groups=${count()}",
        )

        fun meetsNfr02(): Boolean = gate().passed
    }

    /** NFR-04 / AC-14 帧率目标：从控 ≥10fps，主控/聚焦瓦片 ≥20fps；不可见瓦片不参与解码帧率判定。 */
    fun previewFpsThreshold(role: TileQualityRole): Int = when (role) {
        TileQualityRole.SLAVE -> NFR04_SLAVE_MIN_FPS
        TileQualityRole.FOCUSED, TileQualityRole.MASTER -> NFR04_FOCUSED_MIN_FPS
        TileQualityRole.HIDDEN -> 0
    }

    fun previewFpsGate(role: TileQualityRole, fpsSamples: List<Double>): GateResult {
        val threshold = previewFpsThreshold(role)
        val measured = if (fpsSamples.isEmpty()) 0.0 else fpsSamples.sum() / fpsSamples.size
        return GateResult(
            id = "NFR-04",
            measured = measured,
            threshold = threshold.toDouble(),
            passed = when (role) {
                TileQualityRole.HIDDEN -> true
                else -> fpsSamples.isNotEmpty() && measured >= threshold
            },
            detail = "role=$role samples=${fpsSamples.size}",
        )
    }

    /** 由帧回调时间戳（毫秒）统计平均帧率；时间跨度不足时返回 0。 */
    class PreviewFpsSampler(private val capacity: Int = 4096) {
        private val frameTimesMs = ArrayDeque<Long>()

        fun recordFrame(atMs: Long) {
            synchronized(frameTimesMs) {
                if (frameTimesMs.isNotEmpty() && atMs <= frameTimesMs.last()) return
                if (frameTimesMs.size >= capacity.coerceAtLeast(2)) frameTimesMs.removeFirst()
                frameTimesMs.addLast(atMs)
            }
        }

        fun frameCount(): Int = synchronized(frameTimesMs) { frameTimesMs.size }

        fun fps(): Double = synchronized(frameTimesMs) {
            if (frameTimesMs.size < 2) return 0.0
            val spanMs = frameTimesMs.last() - frameTimesMs.first()
            if (spanMs <= 0L) return 0.0
            (frameTimesMs.size - 1).toDouble() * 1_000.0 / spanMs.toDouble()
        }

        fun gate(role: TileQualityRole): GateResult = previewFpsGate(role, listOf(fps()))

        fun meetsNfr04(role: TileQualityRole): Boolean = gate(role).passed
    }

    /** NFR-05：9 路预览下 PC CPU ≤35%、内存增量 ≤150MB（5 分钟 LAN 参考机）。 */
    fun resourceUsageGate(cpuPercent: Double, memoryDeltaMb: Double): GateResult {
        val cpuOk = cpuPercent >= 0.0 && cpuPercent <= NFR05_MAX_CPU_PERCENT
        val memOk = memoryDeltaMb >= 0.0 && memoryDeltaMb <= NFR05_MAX_MEMORY_DELTA_MB
        return GateResult(
            id = "NFR-05",
            measured = cpuPercent,
            threshold = NFR05_MAX_CPU_PERCENT,
            passed = cpuOk && memOk,
            detail = "memoryDeltaMb=%.1f/%.1f".format(memoryDeltaMb, NFR05_MAX_MEMORY_DELTA_MB),
        )
    }

    fun memoryDeltaMb(baselineUsedBytes: Long, currentUsedBytes: Long): Double =
        (currentUsedBytes - baselineUsedBytes).coerceAtLeast(0L).toDouble() / (1024.0 * 1024.0)

    /** 记录每轮资源采样，最终以峰值 CPU/内存增量对 NFR-05 门禁判定。 */
    class ResourceUsageSampler(private val capacity: Int = 4096) {
        data class Snapshot(val cpuPercent: Double, val memoryDeltaMb: Double)

        private val samples = ArrayDeque<Snapshot>()

        fun record(cpuPercent: Double, memoryDeltaMb: Double) {
            synchronized(samples) {
                if (samples.size >= capacity.coerceAtLeast(1)) samples.removeFirst()
                samples.addLast(Snapshot(cpuPercent, memoryDeltaMb))
            }
        }

        fun count(): Int = synchronized(samples) { samples.size }

        fun snapshot(): List<Snapshot> = synchronized(samples) { samples.toList() }

        fun peakCpuPercent(): Double = snapshot().maxOfOrNull { it.cpuPercent } ?: 0.0

        fun peakMemoryDeltaMb(): Double = snapshot().maxOfOrNull { it.memoryDeltaMb } ?: 0.0

        fun gate(): GateResult {
            val list = snapshot()
            if (list.isEmpty()) {
                return GateResult("NFR-05", 0.0, NFR05_MAX_CPU_PERCENT, false, "no samples")
            }
            return resourceUsageGate(peakCpuPercent(), peakMemoryDeltaMb()).copy(
                detail = "samples=${list.size} peakMemoryDeltaMb=%.1f/%.1f".format(
                    peakMemoryDeltaMb(),
                    NFR05_MAX_MEMORY_DELTA_MB,
                ),
            )
        }

        fun meetsNfr05(): Boolean = gate().passed
    }

    /**
     * NFR-06 / AC-02 布局切换或单屏首帧门禁：≤1500ms，且不得重启/重建任何会话。
     * [restartedSessions] > 0 表示切换过程断开或重建了会话，直接判失败。
     */
    fun firstFrameGate(firstFrameMs: Long, restartedSessions: Int = 0): GateResult = GateResult(
        id = "NFR-06/AC-02",
        measured = firstFrameMs.toDouble(),
        threshold = NFR06_FIRST_FRAME_MAX_MS.toDouble(),
        passed = restartedSessions == 0 && firstFrameMs in 0L..NFR06_FIRST_FRAME_MAX_MS,
        detail = "restartedSessions=$restartedSessions",
    )

    /** NFR-08 长时稳定性运行报告：9 台同步 30 分钟、60Hz 拖动 + 周期点击、同步开关各 10 次。 */
    data class StabilitySoakReport(
        val durationMs: Long,
        val deviceCount: Int,
        val syncOffCount: Int,
        val syncOnCount: Int,
        val dragMoves: Long,
        val clickCount: Long,
        val stuckGestures: Int,
        val driftEvents: Int,
        val droppedMoves: Long,
        val crashes: Int,
    )

    fun stabilitySoakGate(report: StabilitySoakReport): GateResult {
        val minutes = report.durationMs.toDouble() / 60_000.0
        val passed = report.durationMs >= NFR08_MIN_MINUTES * 60_000L &&
            report.deviceCount >= NFR08_MIN_DEVICES &&
            report.syncOffCount >= NFR08_MIN_SYNC_TOGGLES &&
            report.syncOnCount >= NFR08_MIN_SYNC_TOGGLES &&
            report.dragMoves > 0L &&
            report.clickCount > 0L &&
            report.stuckGestures == 0 &&
            report.driftEvents == 0 &&
            report.droppedMoves == 0L &&
            report.crashes == 0
        return GateResult(
            id = "NFR-08",
            measured = minutes,
            threshold = NFR08_MIN_MINUTES.toDouble(),
            passed = passed,
            detail = "devices=${report.deviceCount} syncOff=${report.syncOffCount} syncOn=${report.syncOnCount} " +
                "moves=${report.dragMoves} clicks=${report.clickCount} stuck=${report.stuckGestures} " +
                "drift=${report.driftEvents} dropped=${report.droppedMoves} crashes=${report.crashes}",
        )
    }
}