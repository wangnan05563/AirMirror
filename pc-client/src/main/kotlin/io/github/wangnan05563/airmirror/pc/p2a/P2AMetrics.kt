package io.github.wangnan05563.airmirror.pc.p2a

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.time.Duration

/**
 * PC 端 P2A 指标采集点：进程 CPU 增量、输入发送延迟 P95、视频丢帧/解码失败。
 *
 * 口径说明（供 soak 脚本比对）：
 * - `cpuPercent` 是进程 CPU 时间增量 / 墙上时间增量，单核 100% 为 1.0 核；相对空闲基线的增量由脚本对比。
 * - `inputP95Ms` 是「用户事件 → 控制包写入 socket」的 P95，不含 Android 注入耗时；端到端时延与
 *   注入成功率由 Android 回传的 `input_stats` 解析后记入 `inputStatsReceived/injectedCount/failedCount/lastInjectedLatencyMs`。
 * - `inputLagging/autoPause` 按 FR-27：>1.5s 无统计标滞后，连续 3 次超时或 >5s 无统计自动暂停。
 * - `videoDrop` = 收到的视频帧 - 解码成功 - 冷启动失败；`decodeFail` 为稳定期解码失败，`gapMaxMs` 为稳定期最大帧间隔。
 */
class P2AMetrics(
    private val nowNs: () -> Long = System::nanoTime,
    private val cpuNs: () -> Long = {
        ProcessHandle.current().info().totalCpuDuration().orElse(Duration.ZERO).toNanos()
    },
    private val capacity: Int = 512,
) {
    private val latencies = ArrayDeque<Long>()
    private var lastCpuNs = 0L
    private var lastCpuAtNs = 0L
    private var cpuStarted = false
    private var cpuPercent = 0.0

    /** 单条 `input_stats` 记录（FR-18 / FR-27）。 */
    data class InputStat(
        val seq: Long,
        val injected: Long,
        val latencyMs: Long,
        val dropped: Long,
        val badPayload: Long,
        val badEvent: Long,
        val receivedAtMs: Long,
        val rttMs: Long?,
    )

    /**
     * 卡顿健康判定结果：
     * - 超过 1.5s 无 `input_stats` 标「滞后」但不摘除；
     * - 连续 3 次超时或超过 5s 无 `input_stats` 自动暂停该台（保留连接，可恢复）。
     */
    data class InputHealth(
        val lagging: Boolean = false,
        val autoPauseSuggested: Boolean = false,
        val consecutiveTimeouts: Int = 0,
        val pendingCount: Int = 0,
        val lastStatsAgeMs: Long? = null,
    )

    private val stateLock = Any()
    private val pendingInputs = LinkedHashMap<Long, Long>()
    private val latestStats = LinkedHashMap<Long, InputStat>()
    private var statsReceived = 0L
    private var injectedCount = 0L
    private var failedCount = 0L
    private var droppedTotal = 0L
    private var badPayloadTotal = 0L
    private var badEventTotal = 0L
    private var lastStatsLatencyMs = 0L
    private var lastStatsAtMs = 0L
    private var unansweredSinceMs = 0L
    private var consecutiveTimeouts = 0
    private var lastHealth = InputHealth()

    data class Snapshot(
        val cpuPercent: Double,
        val inputP95Ms: Long,
        val inputCount: Int,
        val inputMaxMs: Long,
        val videoReceived: Long,
        val videoDecoded: Long,
        val videoDrop: Long,
        val decodeFail: Long,
        val gapMaxMs: Long,
        val p2aState: String,
        val peer: String,
        val inputStatsReceived: Long = 0L,
        val injectedCount: Long = 0L,
        val failedCount: Long = 0L,
        val lastInjectedLatencyMs: Long = 0L,
        val dropped: Long = 0L,
        val badPayload: Long = 0L,
        val badEvent: Long = 0L,
        val inputLagging: Boolean = false,
    )

    fun start() {
        lastCpuNs = cpuNs()
        lastCpuAtNs = nowNs()
        cpuStarted = true
    }

    fun recordInputLatency(ms: Long) {
        synchronized(latencies) {
            if (latencies.size >= capacity) latencies.removeFirst()
            latencies.addLast(ms.coerceAtLeast(0L))
        }
    }

    fun inputP95Ms(): Long = synchronized(latencies) {
        if (latencies.isEmpty()) return 0L
        percentile(latencies.toList(), 0.95)
    }

    fun inputMaxMs(): Long = synchronized(latencies) { latencies.maxOrNull() ?: 0L }

    fun inputCount(): Int = synchronized(latencies) { latencies.size }

    /** PC 发出 `input` 时登记 seq，用于等待对应的 `input_stats` 与超时判定。 */
    fun recordInputSent(seq: Long, atMs: Long) {
        if (seq <= 0L) return
        synchronized(stateLock) {
            pendingInputs[seq] = atMs
            if (unansweredSinceMs == 0L) unansweredSinceMs = atMs
        }
    }

    /** 收到 Android 回传的 `input_stats`：记录逐 seq 结果并重置卡顿计数。 */
    fun recordInputStat(
        seq: Long,
        injected: Long,
        latencyMs: Long,
        dropped: Long,
        badPayload: Long,
        badEvent: Long,
        receivedAtMs: Long,
    ): InputStat {
        val stat: InputStat
        synchronized(stateLock) {
            val sentAt = pendingInputs.remove(seq)
            val rtt = sentAt?.let { (receivedAtMs - it).coerceAtLeast(0L) }
            stat = InputStat(
                seq = seq,
                injected = injected,
                latencyMs = latencyMs.coerceAtLeast(0L),
                dropped = dropped.coerceAtLeast(0L),
                badPayload = badPayload.coerceAtLeast(0L),
                badEvent = badEvent.coerceAtLeast(0L),
                receivedAtMs = receivedAtMs,
                rttMs = rtt,
            )
            if (latestStats.size >= STATS_CAPACITY) latestStats.remove(latestStats.keys.first())
            latestStats[seq] = stat
            statsReceived++
            if (injected > 0L) injectedCount++ else failedCount++
            droppedTotal = maxOf(droppedTotal, stat.dropped)
            badPayloadTotal = maxOf(badPayloadTotal, stat.badPayload)
            badEventTotal = maxOf(badEventTotal, stat.badEvent)
            lastStatsLatencyMs = stat.latencyMs
            lastStatsAtMs = receivedAtMs
            consecutiveTimeouts = 0
            unansweredSinceMs = if (pendingInputs.isEmpty()) 0L else receivedAtMs
            lastHealth = InputHealth(
                lagging = false,
                autoPauseSuggested = false,
                consecutiveTimeouts = 0,
                pendingCount = pendingInputs.size,
                lastStatsAgeMs = 0L,
            )
        }
        return stat
    }

    fun latestStat(seq: Long): InputStat? = synchronized(stateLock) { latestStats[seq] }

    fun inputStatsReceived(): Long = synchronized(stateLock) { statsReceived }

    fun injectedCount(): Long = synchronized(stateLock) { injectedCount }

    fun failedCount(): Long = synchronized(stateLock) { failedCount }

    /** NFR-03：注入成功数 / 已回传统计的注入尝试数；暂无统计时返回 0，不伪造成功率。 */
    fun inputSuccessRate(): Double = synchronized(stateLock) {
        val total = injectedCount + failedCount
        if (total <= 0L) 0.0 else injectedCount.toDouble() / total
    }

    fun meetsInputSuccessRate(target: Double = 0.99): Boolean = synchronized(stateLock) {
        val total = injectedCount + failedCount
        total > 0L && injectedCount.toDouble() / total >= target
    }

    fun lastStatsReceivedAtMs(): Long = synchronized(stateLock) { lastStatsAtMs }

    /** 仅清空卡顿相关挂起状态（重连时调用）；累计统计保留供诊断。 */
    fun resetHealth() {
        synchronized(stateLock) {
            pendingInputs.clear()
            consecutiveTimeouts = 0
            unansweredSinceMs = 0L
            lastStatsAtMs = 0L
            lastHealth = InputHealth()
        }
    }

    /**
     * 评估当前卡顿状态（FR-27）：每次发现超过 1.5s 未回传的 pending seq 计一次超时；
     * 收到任意 `input_stats` 后连续超时计数清零。
     */
    fun evaluateHealth(nowMs: Long): InputHealth {
        synchronized(stateLock) {
            val expired = pendingInputs.entries
                .filter { nowMs - it.value > LAG_THRESHOLD_MS }
                .map { it.key }
            if (expired.isNotEmpty()) {
                expired.forEach { pendingInputs.remove(it) }
                consecutiveTimeouts += expired.size
            }
            val lastStatsAge = if (lastStatsAtMs > 0L) (nowMs - lastStatsAtMs).coerceAtLeast(0L) else null
            val unansweredFor = if (unansweredSinceMs > 0L) (nowMs - unansweredSinceMs).coerceAtLeast(0L) else 0L
            val hasUnansweredInput = unansweredSinceMs > 0L
            val lagging = hasUnansweredInput && unansweredFor > LAG_THRESHOLD_MS
            val autoPause = hasUnansweredInput &&
                (consecutiveTimeouts >= AUTO_PAUSE_TIMEOUT_COUNT || unansweredFor > AUTO_PAUSE_SILENCE_MS)
            val health = InputHealth(
                lagging = lagging,
                autoPauseSuggested = autoPause,
                consecutiveTimeouts = consecutiveTimeouts,
                pendingCount = pendingInputs.size,
                lastStatsAgeMs = lastStatsAge,
            )
            lastHealth = health
            return health
        }
    }

    fun lastHealth(): InputHealth = synchronized(stateLock) { lastHealth }

    /** 采样一次 CPU 增量；间隔小于 250ms 时沿用上次值，避免高频调用把窗口算成尖峰。 */
    fun sampleCpuPercent(): Double {
        if (!cpuStarted) return 0.0
        val at = nowNs()
        val cpu = cpuNs()
        val wallNs = at - lastCpuAtNs
        if (wallNs < 250_000_000L) return cpuPercent
        val delta = (cpu - lastCpuNs).coerceAtLeast(0L)
        cpuPercent = delta.toDouble() / wallNs * 100.0
        lastCpuNs = cpu
        lastCpuAtNs = at
        return cpuPercent
    }

    fun snapshot(
        received: Long,
        decoded: Long,
        decodeFail: Long,
        gapMaxMs: Long,
        warmupFail: Long,
        state: String,
        peer: String,
    ): Snapshot {
        val cpu = sampleCpuPercent()
        val drop = (received - decoded - warmupFail).coerceAtLeast(0L)
        val s = synchronized(stateLock) {
            StatsSnapshot(
                statsReceived = statsReceived,
                injectedCount = injectedCount,
                failedCount = failedCount,
                lastStatsLatencyMs = lastStatsLatencyMs,
                dropped = droppedTotal,
                badPayload = badPayloadTotal,
                badEvent = badEventTotal,
                lagging = lastHealth.lagging,
            )
        }
        return Snapshot(
            cpuPercent = (cpu * 10.0).toInt() / 10.0,
            inputP95Ms = inputP95Ms(),
            inputCount = inputCount(),
            inputMaxMs = inputMaxMs(),
            videoReceived = received,
            videoDecoded = decoded,
            videoDrop = drop,
            decodeFail = decodeFail,
            gapMaxMs = gapMaxMs,
            p2aState = state,
            peer = peer,
            inputStatsReceived = s.statsReceived,
            injectedCount = s.injectedCount,
            failedCount = s.failedCount,
            lastInjectedLatencyMs = s.lastStatsLatencyMs,
            dropped = s.dropped,
            badPayload = s.badPayload,
            badEvent = s.badEvent,
            inputLagging = s.lagging,
        )
    }

    private data class StatsSnapshot(
        val statsReceived: Long,
        val injectedCount: Long,
        val failedCount: Long,
        val lastStatsLatencyMs: Long,
        val dropped: Long,
        val badPayload: Long,
        val badEvent: Long,
        val lagging: Boolean,
    )

    /** soak 脚本按 JSON 字段读取；先写临时文件再原子替换，避免读到半截。 */
    fun writeJson(file: File, snapshot: Snapshot) {
        val json = buildString {
            append('{')
            append("\"cpuPercent\":").append(snapshot.cpuPercent).append(',')
            append("\"inputP95Ms\":").append(snapshot.inputP95Ms).append(',')
            append("\"inputCount\":").append(snapshot.inputCount).append(',')
            append("\"inputMaxMs\":").append(snapshot.inputMaxMs).append(',')
            append("\"inputStatsReceived\":").append(snapshot.inputStatsReceived).append(',')
            append("\"injectedCount\":").append(snapshot.injectedCount).append(',')
            append("\"failedCount\":").append(snapshot.failedCount).append(',')
            append("\"lastInjectedLatencyMs\":").append(snapshot.lastInjectedLatencyMs).append(',')
            append("\"dropped\":").append(snapshot.dropped).append(',')
            append("\"badPayload\":").append(snapshot.badPayload).append(',')
            append("\"badEvent\":").append(snapshot.badEvent).append(',')
            append("\"inputLagging\":").append(snapshot.inputLagging).append(',')
            append("\"videoReceived\":").append(snapshot.videoReceived).append(',')
            append("\"videoDecoded\":").append(snapshot.videoDecoded).append(',')
            append("\"videoDrop\":").append(snapshot.videoDrop).append(',')
            append("\"decodeFail\":").append(snapshot.decodeFail).append(',')
            append("\"gapMaxMs\":").append(snapshot.gapMaxMs).append(',')
            append("\"p2aState\":\"").append(escape(snapshot.p2aState)).append("\",")
            append("\"peer\":\"").append(escape(snapshot.peer)).append("\",")
            append("\"atMs\":").append(System.currentTimeMillis())
            append('}')
        }
        val target = file.absoluteFile
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".tmp")
        tmp.writeText(json, Charsets.UTF_8)
        runCatching { Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING) }
            .onFailure { tmp.copyTo(target, overwrite = true); tmp.delete() }
    }

    companion object {
        /** 超过 1.5s 未收到对应 seq 的 `input_stats` 标记滞后。 */
        const val LAG_THRESHOLD_MS = 1_500L
        /** 超过 5s 无 `input_stats` 自动暂停该台（FR-27）。 */
        const val AUTO_PAUSE_SILENCE_MS = 5_000L
        /** 连续 3 次超时自动暂停该台（FR-27）。 */
        const val AUTO_PAUSE_TIMEOUT_COUNT = 3
        private const val STATS_CAPACITY = 512
        /** 最近样本的 P95（最近秩：ceil(ratio*n)-1，样本越少越保守）；空样本为 0。 */
        fun percentile(values: List<Long>, ratio: Double): Long {
            if (values.isEmpty()) return 0L
            val sorted = values.sorted()
            val index = (kotlin.math.ceil(sorted.size * ratio).toInt() - 1).coerceIn(0, sorted.size - 1)
            return sorted[index]
        }

        private fun escape(value: String): String =
            value.replace("\\", "\\\\").replace("\"", "\\\"")
    }
}
