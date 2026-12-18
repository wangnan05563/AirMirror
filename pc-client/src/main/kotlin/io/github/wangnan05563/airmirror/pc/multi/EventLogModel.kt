package io.github.wangnan05563.airmirror.pc.multi

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * 事件日志（FR-29 / AC-12 / §6.5）：只记录时间、事件类型、涉及台数、结果码与耗时；
 * 不记录坐标轨迹、输入文本、账号或完整 IP，满足审计最小化要求。
 */
data class TerminalEventRecord(
    val atMs: Long,
    val eventType: String,
    val resultCode: String,
    val terminalCount: Int = 0,
    val durationMs: Long = 0L,
) {
    fun toLogLine(): String = "$atMs\t$eventType\t$resultCode\t$terminalCount\t$durationMs"

    fun storageBytes(): Int = toLogLine().toByteArray(StandardCharsets.UTF_8).size + 1
}

/**
 * 本地审计日志（FR-29）：
 * - 仅保留最近 [DEFAULT_RETENTION_MS]（默认 7 天）且总大小不超过 [DEFAULT_MAX_BYTES]（默认 10MB）的记录；
 * - 事件类型/结果码写入前做白名单清洗（IP、账号、坐标与自由文本统一脱敏为固定占位符）；
 * - 可通过 [file] 落盘为本地 TSV 文件，不参与任何上传或网络同步。
 */
class EventLogModel(
    capacity: Int = DEFAULT_MAX_RECORDS,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val file: Path? = null,
) {
    private val maxRecords = capacity.coerceAtLeast(1)
    private val maxSizeBytes = maxBytes.coerceAtLeast(1L)
    private val retentionWindowMs = retentionMs.coerceAtLeast(0L)
    private val lock = Any()
    private val records = ArrayDeque<TerminalEventRecord>()
    private var totalBytes = 0

    init {
        if (file != null) loadFromFileLocked()
    }

    fun record(
        eventType: String,
        resultCode: String,
        terminalCount: Int = 0,
        durationMs: Long = 0L,
    ): TerminalEventRecord {
        val timestamp = nowMs()
        val record = TerminalEventRecord(
            atMs = timestamp,
            eventType = sanitizeToken(eventType, "event"),
            resultCode = sanitizeToken(resultCode, "unknown"),
            terminalCount = terminalCount.coerceAtLeast(0),
            durationMs = durationMs.coerceAtLeast(0L),
        )
        synchronized(lock) {
            var dirty = pruneExpiredLocked(timestamp)
            records.addLast(record)
            totalBytes += record.storageBytes()
            while (records.isNotEmpty() && (records.size > maxRecords || totalBytes > maxSizeBytes)) {
                totalBytes -= records.removeFirst().storageBytes()
                dirty = true
            }
            if (file != null) {
                if (dirty) {
                    persistLocked()
                } else {
                    appendLocked(record)
                    if (Files.exists(file) && Files.size(file) > maxSizeBytes) persistLocked()
                }
            }
        }
        return record
    }

    fun snapshot(): List<TerminalEventRecord> {
        synchronized(lock) {
            val dirty = pruneExpiredLocked(nowMs())
            if (dirty && file != null) persistLocked()
            return records.toList()
        }
    }

    /** 当前保留记录的本地序列化文本（每行：时间\t事件\t结果码\t台数\t耗时）。 */
    fun serializedText(): String = synchronized(lock) {
        pruneExpiredLocked(nowMs())
        buildString {
            for (record in records) append(record.toLogLine()).append('\n')
        }
    }

    /** 当前保留记录的 UTF-8 字节总量（不含文件系统块对齐）。 */
    fun totalBytes(): Int = synchronized(lock) {
        val dirty = pruneExpiredLocked(nowMs())
        if (dirty && file != null) persistLocked()
        totalBytes
    }

    fun clear() {
        synchronized(lock) {
            records.clear()
            totalBytes = 0
            if (file != null) persistLocked()
        }
    }

    private fun pruneExpiredLocked(now: Long): Boolean {
        var changed = false
        while (records.isNotEmpty()) {
            val oldest = records.first()
            if (now >= oldest.atMs && now - oldest.atMs > retentionWindowMs) {
                records.removeFirst()
                totalBytes -= oldest.storageBytes()
                changed = true
            } else {
                break
            }
        }
        while (records.isNotEmpty() && (records.size > maxRecords || totalBytes > maxSizeBytes)) {
            totalBytes -= records.removeFirst().storageBytes()
            changed = true
        }
        return changed
    }

    private fun loadFromFileLocked() {
        val target = file ?: return
        records.clear()
        totalBytes = 0
        if (!Files.exists(target)) return
        runCatching {
            Files.readAllLines(target, StandardCharsets.UTF_8).forEach { line ->
                if (line.isNotBlank()) {
                    EventLogModel.parseRecordLine(line)?.let { record ->
                        records.addLast(record)
                        totalBytes += record.storageBytes()
                    }
                }
            }
        }
        val dirty = pruneExpiredLocked(nowMs())
        if (dirty) persistLocked()
    }

    private fun appendLocked(record: TerminalEventRecord) {
        val target = file ?: return
        runCatching {
            target.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            Files.writeString(
                target,
                record.toLogLine() + "\n",
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.APPEND,
            )
        }
    }

    private fun persistLocked() {
        val target = file ?: return
        runCatching {
            val absolute = target.toAbsolutePath()
            absolute.parent?.let { Files.createDirectories(it) }
            val tmp = absolute.resolveSibling("${absolute.fileName}.tmp")
            val text = buildString {
                for (record in records) append(record.toLogLine()).append('\n')
            }
            Files.writeString(
                tmp,
                text,
                StandardCharsets.UTF_8,
                StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE,
            )
            runCatching {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.getOrElse {
                Files.move(tmp, absolute, StandardCopyOption.REPLACE_EXISTING)
            }
        }
    }

    companion object {
        /** 生产口径：默认保留 7 天（FR-29 / §6.5）。 */
        const val DEFAULT_RETENTION_MS: Long = 7L * 24 * 60 * 60 * 1000
        /** 生产口径：本地日志总大小不超过 10MB（FR-29 / §6.5）。 */
        const val DEFAULT_MAX_BYTES: Long = 10L * 1024 * 1024
        /** 记录条数上限仅作为内存保护兜底，正常情况下由 10MB / 7 天双限约束。 */
        const val DEFAULT_MAX_RECORDS: Int = 100_000
        const val MAX_TOKEN_LENGTH: Int = 64

        private val IPV4 = Regex("""(?<!\d)(?:\d{1,3}\.){3}\d{1,3}(?!\d)""")
        private val IPV6 = Regex("""(?i)(?<![\w:])(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{0,4}(?![\w:])""")
        private val EMAIL = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
        private val HANDLE = Regex("""(?<![\w@])@[A-Za-z0-9_.:\-\p{L}]+""")
        private val COORD_PAIR = Regex("""[-+]?\d+(?:\.\d+)?\s*[,，]\s*[-+]?\d+(?:\.\d+)?""")
        private val LABELED_COORD = Regex("""(?i)\b[xy]\s*[=:]\s*[-+]?\d+(?:\.\d+)?""")
        private val DECIMAL_NUMBER = Regex("""(?<![A-Za-z0-9])[-+]?\d+\.\d+(?![A-Za-z0-9])""")
        private val SECRET_FIELD = Regex("""(?i)\b(?:code|pin|pwd|pass|password|token|secret)\s*[=:]\s*[A-Za-z0-9_.\-]+""")
        private val LONG_DIGITS = Regex("""(?<!\d)\d{4,}(?!\d)""")
        private val CONTROL_CHARS = Regex("""[\r\n\t]+""")
        private val DISALLOWED = Regex("""[^A-Za-z0-9_.:-]+""")
        private val EDGE_PUNCTUATION = charArrayOf('_', ':', '.', '-')

        /**
         * 审计字段白名单清洗：先移除 IP / 账号 / 坐标等敏感形态，再只保留机器码字符。
         * 空值或全被清洗掉的自由文本统一落为 [fallback]，不会原样写入日志。
         */
        fun sanitizeToken(raw: String, fallback: String = "redacted"): String {
            var value = CONTROL_CHARS.replace(raw.trim(), "_")
            value = IPV4.replace(value, "ip_redacted")
            value = IPV6.replace(value, "ip_redacted")
            value = EMAIL.replace(value, "account_redacted")
            value = HANDLE.replace(value, "account_redacted")
            value = COORD_PAIR.replace(value, "coord_redacted")
            value = LABELED_COORD.replace(value, "coord_redacted")
            value = DECIMAL_NUMBER.replace(value, "num_redacted")
            value = SECRET_FIELD.replace(value, "secret_redacted")
            value = LONG_DIGITS.replace(value, "num_redacted")
            value = DISALLOWED.replace(value, "_")
            value = value.trim(*EDGE_PUNCTUATION)
            if (value.isEmpty()) return fallback
            return value.take(MAX_TOKEN_LENGTH)
        }

        internal fun parseRecordLine(line: String): TerminalEventRecord? {
            val parts = line.trimEnd('\r').split('\t')
            if (parts.size != 5) return null
            return TerminalEventRecord(
                atMs = parts[0].toLongOrNull() ?: return null,
                eventType = sanitizeToken(parts[1], "event"),
                resultCode = sanitizeToken(parts[2], "unknown"),
                terminalCount = parts[3].toIntOrNull()?.coerceAtLeast(0) ?: return null,
                durationMs = parts[4].toLongOrNull()?.coerceAtLeast(0L) ?: return null,
            )
        }

        /** 默认本地审计日志路径：%APPDATA%/AirMirror/event-audit.log（非 Windows 回落到用户目录）。 */
        fun defaultFile(): Path {
            val base = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            val root = if (base != null) {
                Path.of(base, "AirMirror")
            } else {
                Path.of(System.getProperty("user.home"), ".airmirror")
            }
            return root.resolve("event-audit.log")
        }
    }
}