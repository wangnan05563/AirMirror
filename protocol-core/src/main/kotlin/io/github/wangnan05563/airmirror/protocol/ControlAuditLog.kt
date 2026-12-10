package io.github.wangnan05563.airmirror.protocol

import java.io.File

/**
 * 控制审计的本地持久化（T08578 / PRD v1.3 §6.3）。
 *
 * 只接收元数据：会话标识、方向、事件类型、计数、原因与错误码。
 * API 不提供坐标、文本、文件内容、窗口节点、投屏码或 IP 字段，
 * 从结构上避免这些内容进入日志；导出前仍会对字段做白名单清洗。
 *
 * 保留策略为 7 天 / 10MB 双上限：追加时检查大小，超限按最旧记录滚动删除。
 */
class ControlAuditLog(
    private val dir: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val retentionMs: Long = DEFAULT_RETENTION_MS,
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
) {

    enum class Kind(val wire: String) {
        REQUEST("request"),
        GRANT("grant"),
        DENY("deny"),
        STOP("stop"),
        INPUT_REJECTED("input_rejected"),
        STALE_NONCE("stale_nonce"),
        DUPLICATE_SEQ("duplicate_seq"),
        PERMISSION_REVOKED("permission_revoked"),
        DESKTOP_LOCKED("desktop_locked"),
        DIRECTION_CONFLICT("direction_conflict"),
        TEXT_ACCEPTED("text_accepted"),
        TEXT_REJECTED("text_rejected"),
        CLIPBOARD_ACCEPTED("clipboard_accepted"),
        CLIPBOARD_REJECTED("clipboard_rejected"),
        CLIPBOARD_CLEARED("clipboard_cleared"),
    }

    data class Entry(
        val timestampMs: Long,
        val sessionId: String,
        val direction: String,
        val kind: Kind,
        val count: Long = 1,
        val reason: String = "",
        val errorCode: String = "",
    )

    private val file = File(dir, FILE_NAME)
    private val lock = Any()
    private var appendsSincePrune = 0

    init {
        // 审计目录可能被外部清理或磁盘只读（T08698 真机联调实录）：初始化失败不能让
        // 构造方崩在启动路径上，真正写盘时还会再补一次目录。
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            prune()
        }
    }

    fun append(entry: Entry) {
        synchronized(lock) {
            val line = format(entry) ?: return
            // 写盘失败只丢这一条审计，绝不能把异常抛给调用线程：PC 端 reader 线程
            // 一次 append 抛错会带着整条投屏/控制会话一起断开（T08698 真机联调实录）。
            runCatching {
                if (!dir.exists()) dir.mkdirs()
                file.appendText(line + "\n", Charsets.UTF_8)
                appendsSincePrune++
                // 每 32 次或明显超限才整文件清理，避免每个输入事件都重写审计文件。
                if (file.length() > maxBytes || appendsSincePrune >= PRUNE_EVERY) {
                    appendsSincePrune = 0
                    compact()
                }
            }
        }
    }

    fun snapshot(): List<Entry> = synchronized(lock) {
        readAll().mapNotNull { parse(it) }
    }

    /** 安全事件分类计数；导出与界面都用这一份口径。 */
    fun counters(): Map<Kind, Long> = synchronized(lock) {
        readAll()
            .mapNotNull { parse(it) }
            .groupingBy { it.kind }
            .fold(0L) { acc, entry -> acc + entry.count }
    }

    /** 导出只含固定列，调用方不需要再拼接设备名或原因文本。 */
    fun exportLines(): List<String> = snapshot().map { entry ->
        listOf(
            entry.timestampMs.toString(),
            entry.sessionId,
            entry.direction,
            entry.kind.wire,
            entry.count.toString(),
            entry.reason,
            entry.errorCode,
        ).joinToString("\t")
    }

    fun fileSize(): Long = if (file.exists()) file.length() else 0L

    /** 过期与超限清理；任何一次 append 都会间接触发。 */
    fun prune() {
        synchronized(lock) { runCatching { compact() } }
    }

    private fun compact() {
        if (!file.exists()) return
        val cutoff = now() - retentionMs
        val kept = readAll().filter { line ->
            val entry = parse(line) ?: return@filter false
            entry.timestampMs >= cutoff
        }.toMutableList()

        var total = kept.sumOf { it.toByteArray(Charsets.UTF_8).size.toLong() + 1 }
        while (total > maxBytes && kept.isNotEmpty()) {
            val removed = kept.removeAt(0)
            total -= removed.toByteArray(Charsets.UTF_8).size + 1L
        }

        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeText(kept.joinToString("\n").let { if (it.isEmpty()) "" else "$it\n" }, Charsets.UTF_8)
        if (!tmp.renameTo(file)) {
            file.delete()
            if (!tmp.renameTo(file)) {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun readAll(): List<String> =
        if (!file.exists()) emptyList() else file.readLines(Charsets.UTF_8).filter { it.isNotBlank() }

    /** 字段白名单清洗：清理后为空或类型不在枚举内的记录直接丢弃，不写半条。 */
    private fun format(entry: Entry): String? {
        val session = sanitize(entry.sessionId, SESSION_MAX)
        if (session.isEmpty()) return null
        val direction = entry.direction.lowercase().takeIf { it == "a2p" || it == "p2a" } ?: return null
        val reason = sanitize(entry.reason, REASON_MAX)
        val code = entry.errorCode.lowercase().takeIf { wire ->
            wire.isEmpty() || ControlErrorCode.fromWire(wire) != ControlErrorCode.UNKNOWN || wire == "unknown"
        } ?: return null
        if (entry.timestampMs <= 0 || entry.count <= 0) return null
        return listOf(
            entry.timestampMs.toString(),
            session,
            direction,
            entry.kind.wire,
            entry.count.toString(),
            reason,
            code,
        ).joinToString("\t")
    }

    private fun parse(line: String): Entry? {
        val parts = line.split('\t')
        if (parts.size != 7) return null
        val timestamp = parts[0].toLongOrNull() ?: return null
        val kind = Kind.entries.firstOrNull { it.wire == parts[3] } ?: return null
        val count = parts[4].toLongOrNull() ?: return null
        return Entry(
            timestampMs = timestamp,
            sessionId = parts[1],
            direction = parts[2],
            kind = kind,
            count = count,
            reason = parts[5],
            errorCode = parts[6],
        )
    }

    /** 只保留字母、数字、下划线与短横；其余字符（空格、斜杠、冒号、中文）一律剔除。 */
    private fun sanitize(value: String, max: Int): String =
        value.filter { it.isLetterOrDigit() && it.code < 128 || it == '_' || it == '-' }.take(max)

    companion object {
        const val FILE_NAME = "control-audit.tsv"
        const val DEFAULT_RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        const val DEFAULT_MAX_BYTES = 10L * 1024 * 1024
        private const val PRUNE_EVERY = 32
        private const val SESSION_MAX = 32
        private const val REASON_MAX = 32
    }
}
