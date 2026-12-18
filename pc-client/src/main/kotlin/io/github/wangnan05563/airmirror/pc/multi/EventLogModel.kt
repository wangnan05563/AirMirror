package io.github.wangnan05563.airmirror.pc.multi

/**
 * 事件日志（FR-04 / §6.5）：只记录事件类型、终端数量、结果码与耗时；
 * 不记录坐标、输入文本、账号或完整 IP，满足审计最小化要求。
 */
data class TerminalEventRecord(
    val atMs: Long,
    val eventType: String,
    val resultCode: String,
    val terminalCount: Int = 0,
    val durationMs: Long = 0L,
)

class EventLogModel(
    private val capacity: Int = 500,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val records = ArrayDeque<TerminalEventRecord>()

    fun record(eventType: String, resultCode: String, terminalCount: Int = 0, durationMs: Long = 0L): TerminalEventRecord {
        val record = TerminalEventRecord(
            atMs = nowMs(),
            eventType = eventType,
            resultCode = resultCode,
            terminalCount = terminalCount.coerceAtLeast(0),
            durationMs = durationMs.coerceAtLeast(0L),
        )
        synchronized(lock) {
            if (records.size >= capacity) records.removeFirst()
            records.addLast(record)
        }
        return record
    }

    fun snapshot(): List<TerminalEventRecord> = synchronized(lock) { records.toList() }

    fun clear() {
        synchronized(lock) { records.clear() }
    }
}