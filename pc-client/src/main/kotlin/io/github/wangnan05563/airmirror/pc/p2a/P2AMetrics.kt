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
 * - `inputP95Ms` 是「用户事件 → 控制包写入 socket」的 P95，不含 Android 注入耗时；端到端 P95 需 Android 回传
 *   `input_stats`，当前协议侧尚未上报，脚本以本值作为 PC 段延迟。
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
        )
    }

    /** soak 脚本按 JSON 字段读取；先写临时文件再原子替换，避免读到半截。 */
    fun writeJson(file: File, snapshot: Snapshot) {
        val json = buildString {
            append('{')
            append("\"cpuPercent\":").append(snapshot.cpuPercent).append(',')
            append("\"inputP95Ms\":").append(snapshot.inputP95Ms).append(',')
            append("\"inputCount\":").append(snapshot.inputCount).append(',')
            append("\"inputMaxMs\":").append(snapshot.inputMaxMs).append(',')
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
