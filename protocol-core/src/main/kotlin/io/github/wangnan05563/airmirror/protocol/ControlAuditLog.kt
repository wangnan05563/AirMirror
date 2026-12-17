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
    /** 写盘/压缩失败时的上报口：调用方接自己的日志，缺省静默（不能抛给调用线程）。 */
    private val onFailure: ((stage: String, error: Throwable) -> Unit)? = null,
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
        TEXT_SENT("text_sent"),
        TEXT_ACCEPTED("text_accepted"),
        TEXT_REJECTED("text_rejected"),
        CLIPBOARD_SENT("clipboard_sent"),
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

    /** 累计失败次数：审计不可用时诊断导出能据此说实话，而不是“看起来没事件”。 */
    private val failures = java.util.concurrent.atomic.AtomicLong()
    private var failuresSinceReport = 0
    private var lastReportMs = 0L

    init {
        // 审计目录可能被外部清理或磁盘只读（T08698 真机联调实录）：初始化失败不能让
        // 构造方崩在启动路径上，真正写盘时还会再补一次目录。
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            recoverBackup()
            prune()
        }
    }

    fun append(entry: Entry) {
        synchronized(lock) {
            val line = format(entry) ?: return
            // 写盘失败只丢这一条审计，绝不能把异常抛给调用线程：PC 端 reader 线程
            // 一次 append 抛错会带着整条投屏/控制会话一起断开（T08698 真机联调实录）。
            try {
                if (!dir.exists()) dir.mkdirs()
                recoverBackup()
                file.appendText(line + "\n", Charsets.UTF_8)
            } catch (e: Exception) {
                reportFailure("append", e)
                return
            }
            appendsSincePrune++
            // 每 32 次或明显超限才整文件清理，避免每个输入事件都重写审计文件。
            if (file.length() > maxBytes || appendsSincePrune >= PRUNE_EVERY) {
                appendsSincePrune = 0
                // 压缩失败不影响当条已写入的审计，单独上报：否则磁盘满时只会看到
                // “文件不再变长”，没有任何线索。
                runCatching { compact() }.onFailure { reportFailure("compact", it) }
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

    /** 累计写盘/压缩失败次数（含被限流合并掉的次数）。 */
    fun failureCount(): Long = failures.get()

    /** 过期与超限清理；任何一次 append 都会间接触发。 */
    fun prune() {
        synchronized(lock) { runCatching { compact() }.onFailure { reportFailure("prune", it) } }
    }

    private fun reportFailure(stage: String, error: Throwable) {
        failures.incrementAndGet()
        failuresSinceReport++
        val nowMs = now()
        // 第一条立刻报，之后每 REPORT_INTERVAL_MS 最多一条：磁盘满时不会刷爆日志，
        // 但也不会像过去那样彻底静默。
        if (failuresSinceReport == 1 || nowMs - lastReportMs >= REPORT_INTERVAL_MS) {
            lastReportMs = nowMs
            failuresSinceReport = 0
            onFailure?.invoke(stage, error)
        }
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

        val text = kept.joinToString("\n").let { if (it.isEmpty()) "" else "$it\n" }
        val tmp = File(dir, "$FILE_NAME.tmp")
        tmp.writeText(text, Charsets.UTF_8)
        replaceWith(tmp)
    }

    /**
     * 用 [tmp] 替换审计文件。
     *
     * Android/Linux 上 `renameTo` 本身就是原子替换；Windows 上它不能覆盖已存在目标，
     * 于是先把旧文件转存成 `.bak` 再改名——中途崩掉也会留下 `.bak`，下次启动能还原。
     * 绝不走「先删旧文件、再改名」的空窗写法：进程在两步之间被杀，整份审计就消失了。
     */
    private fun replaceWith(tmp: File) {
        if (tmp.renameTo(file)) {
            deleteQuietly(File(dir, BACKUP_NAME))
            return
        }
        val backup = File(dir, BACKUP_NAME)
        deleteQuietly(backup)
        val moved = file.renameTo(backup)
        if (moved && tmp.renameTo(file)) {
            deleteQuietly(backup)
            return
        }
        // 改名不可用时的兜底：直接覆盖写，保证目标文件始终存在（最坏是半份，不会整份丢失）
        tmp.copyTo(file, overwrite = true)
        deleteQuietly(tmp)
        if (moved && file.length() > 0) deleteQuietly(backup)
    }

    /** 吞掉删除结果：删除失败（不存在/被占用）时由调用方的覆盖写或 .bak 兜底。 */
    private fun deleteQuietly(target: File) {
        if (target.delete()) return
        // 删除失败时静默忽略，不中断收尾流程。
    }

    /** 上次压缩（或崩溃）留下的 .bak：只在目标缺失/为空时还原，否则清掉。 */
    private fun recoverBackup() {
        val backup = File(dir, BACKUP_NAME)
        if (!backup.exists()) return
        if (!file.exists() || file.length() == 0L) {
            // 返回值只表示本次恢复是否成功；失败时保留 .bak 供下次启动重试。
            if (backup.renameTo(file)) return
            // 恢复失败：保留 .bak，不中断启动流程。
            return
        }
        deleteQuietly(backup)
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
        const val BACKUP_NAME = "control-audit.tsv.bak"
        const val DEFAULT_RETENTION_MS = 7L * 24 * 60 * 60 * 1000
        const val DEFAULT_MAX_BYTES = 10L * 1024 * 1024
        private const val PRUNE_EVERY = 32
        private const val SESSION_MAX = 32
        private const val REASON_MAX = 32
        private const val REPORT_INTERVAL_MS = 60_000L
    }
}
