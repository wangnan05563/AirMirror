package io.github.wangnan05563.airmirror.perf

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/**
 * 本地性能埋点的纯逻辑口径（REQ-009 / REQ-026）。
 *
 * 只写应用私有目录的 JSONL：不含 IP、设备名、投屏码、文件名；不上传、不建网络通道。
 * 事件名固定，字段值做长度与字符清洗，避免把用户内容带进日志。
 */
object PerfTrace {
    const val DIR = "perf"
    const val RETENTION_DAYS = 7
    const val RETENTION_MS: Long = RETENTION_DAYS.toLong() * 24 * 60 * 60 * 1000
    const val MAX_BYTES: Long = 512L * 1024
    const val MAX_FILES = 8
    /** 诊断看板的 METRICS 采样间隔；必须按墙钟走，不能搭「每 30 帧」的班车。 */
    const val METRICS_INTERVAL_MS = 1_000L

    /** 首帧是否该打点：只在第一次真正上屏时记一次，换配置后 zero 会被解码器重置。 */
    fun shouldLogFirstFrame(firstRenderAtNano: Long, loggedFirstRenderNano: Long): Boolean =
        firstRenderAtNano > 0L && firstRenderAtNano != loggedFirstRenderNano

    /** 首帧打点不能等收满 30 帧：慢编码时 30 帧可能超过整个采样窗口，会把成功误判成超时。 */
    fun dueMetrics(nowMs: Long, lastSampleMs: Long, intervalMs: Long = METRICS_INTERVAL_MS): Boolean =
        lastSampleMs <= 0L || nowMs - lastSampleMs >= intervalMs

    object Event {
        const val SESSION_START = "session_start"
        const val CLICK = "click"
        const val AUTH = "auth"
        const val CONFIG = "config"
        const val FIRST_FRAME = "first_frame"
        /** 每秒一行的 SLO 采样（P90/P95、偏差、丢帧、音频帧），供诊断看板汇总最近一次会话。 */
        const val METRICS = "metrics"
        const val DROP = "drop"
        const val AUDIO_OPEN = "audio_open"
        const val AUDIO_GAP = "audio_gap"
        const val AUDIO_SWITCH = "audio_switch"
        const val SESSION_END = "session_end"
    }

    private val counter = AtomicLong()

    /** 会话 id 只用于把同一场投屏的事件串起来，不含设备标识。 */
    fun sessionId(nowMs: Long = System.currentTimeMillis()): String =
        "s" + nowMs.toString(36) + "-" + counter.incrementAndGet().toString(36)

    fun line(
        nowMs: Long,
        sessionId: String,
        event: String,
        fields: Map<String, Any?> = emptyMap(),
    ): String = buildString {
        append("{\"t\":").append(nowMs)
        append(",\"s\":\"").append(escape(sessionId)).append('"')
        append(",\"e\":\"").append(escape(event)).append('"')
        append(",\"v\":{")
        appendFields(fields)
        append("}}")
    }

    private fun StringBuilder.appendFields(fields: Map<String, Any?>) {
        var first = true
        var redactedDone = false
        for ((key, value) in fields.entries.sortedBy { it.key }) {
            val safeKey = safeKey(key)
            if (safeKey.isEmpty()) continue
            if (safeKey == "redacted" && redactedDone) continue
            if (!first) append(',')
            first = false
            append('"').append(safeKey).append("\":\"")
            if (safeKey == "redacted") {
                // 敏感字段只保留一个占位，值本身绝不进 trace
                redactedDone = true
                append("redacted")
            } else {
                append(escape(value?.toString().orEmpty()))
            }
            append('"')
        }
    }

    fun isExpired(nowMs: Long, lastModifiedMs: Long): Boolean =
        lastModifiedMs <= 0L || nowMs - lastModifiedMs > RETENTION_MS

    fun keepCount(files: Int): Int = files.coerceAtMost(MAX_FILES)

    /** 键只留字母数字与下划线，避免控制字符把 JSONL 结构打破。 */
    fun safeKey(raw: String): String {
        val cleaned = raw.lowercase(Locale.US).map { c ->
            if (c in 'a'..'z' || c in '0'..'9' || c == '_') c else '_'
        }.joinToString("").trim('_').take(24)
        if (cleaned.isEmpty()) return ""
        if (cleaned in FORBIDDEN_KEYS) return "redacted"
        return cleaned
    }

    /** 字段值只保留可读字符并限长，杜绝换行/引号/反斜杠破坏行边界。 */
    fun escape(raw: String): String {
        val value = raw.take(120)
        val out = StringBuilder(value.length + 8)
        for (c in value) {
            when (c) {
                '\\' -> out.append("\\\\")
                '"' -> out.append("\\\"")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c.code < 0x20) out.append("\\u%04x".format(c.code)) else out.append(c)
            }
        }
        return out.toString()
    }

    fun dateName(nowMs: Long): String =
        SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(nowMs))

    private val FORBIDDEN_KEYS = setOf(
        "ip", "peer", "code", "credential", "device", "device_name", "deviceid", "filename", "path", "url",
    )
}
