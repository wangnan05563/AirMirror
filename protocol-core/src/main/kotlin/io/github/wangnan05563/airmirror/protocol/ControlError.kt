package io.github.wangnan05563.airmirror.protocol

/**
 * 控制错误码与诊断（PRD v1.2 FR-09 / AC-10）。
 *
 * - 错误码是跨端唯一词表，未知码统一收敛为 `unknown`；
 * - 每个错误码都有“原因一句话 + 主操作 + 兜底”，禁止把裸异常抛给用户；
 * - 诊断只记控制事件元数据，不记坐标、键盘内容或设备隐私。
 */
private const val CONTROL_FALLBACK = "继续投屏，只读查看"

enum class ControlErrorCode(val wire: String, val reason: String, val action: String, val fallback: String) {
    CONTROL_DISABLED("control_disabled", "被控端未允许控制", "让被控端打开“允许被控制”后重试", CONTROL_FALLBACK),
    CONTROL_BUSY("control_busy", "已有控制请求正在处理", "等待当前请求结束后重试", CONTROL_FALLBACK),
    CONTROL_DIRECTION_CONFLICT("control_direction_conflict", "两端控制方向冲突", "先停止当前控制，再重新发起反向控制", CONTROL_FALLBACK),
    STALE_REQUEST("stale_request", "控制请求已过期或已使用", "重新发起一次控制请求", CONTROL_FALLBACK),
    GRANT_TIMEOUT("grant_timeout", "授权等待超时", "请被控端确认弹窗后重试", CONTROL_FALLBACK),
    DENIED("denied", "被控端拒绝了控制", "征得对方同意后重新发起", CONTROL_FALLBACK),
    INSECURE_SESSION("insecure_session", "当前连接不是安全会话", "升级到加密连接后重试", CONTROL_FALLBACK),
    GUEST_FORBIDDEN("guest_forbidden", "访客会话不允许控制", "使用已配对账号重新连接", CONTROL_FALLBACK),
    UNSUPPORTED("unsupported", "对端不支持控制能力", "升级对端版本或使用支持控制的设备", CONTROL_FALLBACK),
    BAD_PAYLOAD("bad_payload", "控制载荷格式错误", "重新发起控制，不要手工构造指令", CONTROL_FALLBACK),
    BAD_EVENT("bad_event", "输入事件参数无效", "重新操作一次；仍失败则停止控制", CONTROL_FALLBACK),
    INJECTION_FAILED("injection_failed", "输入注入失败", "停止控制并重新发起", CONTROL_FALLBACK),
    COORDINATE_OUT_OF_BOUNDS("coordinate_out_of_bounds", "触点在视频内容区外", "在画面内容区内操作", CONTROL_FALLBACK),
    RATE_LIMITED("rate_limited", "控制请求过于频繁", "按提示冷却后再试", CONTROL_FALLBACK),
    SESSION_ENDED("session_ended", "控制会话已结束", "重新发起控制请求", CONTROL_FALLBACK),
    DESKTOP_LOCKED("desktop_locked", "电脑已锁屏或正在显示 UAC", "解锁电脑后重新授权控制", CONTROL_FALLBACK),
    PROJECTION_DENIED("projection_denied", "系统拒绝了屏幕共享授权", "在系统弹窗中允许屏幕共享后重试", CONTROL_FALLBACK),
    FOREGROUND_SERVICE_DENIED("foreground_service_denied", "系统拒绝前台服务启动", "允许通知权限后重试", CONTROL_FALLBACK),
    PROJECTION_REVOKED("projection_revoked", "屏幕共享授权已撤销", "重新发起屏幕共享", CONTROL_FALLBACK),
    ACCESSIBILITY_REVOKED("accessibility_revoked", "无障碍服务已关闭", "在系统设置中重新开启无障碍服务", CONTROL_FALLBACK),
    TEXT_NOT_AUTHORIZED("text_not_authorized", "被控端未允许文本输入", "让被控端打开“允许文本输入”后重试", CONTROL_FALLBACK),
    CLIPBOARD_NOT_AUTHORIZED("clipboard_not_authorized", "被控端未允许剪贴板同步", "让被控端打开“允许剪贴板同步”后重试", CONTROL_FALLBACK),
    TEXT_TOO_LONG("text_too_long", "文本超过单次长度上限", "缩短文本后重试", CONTROL_FALLBACK),
    CLIPBOARD_TOO_LONG("clipboard_too_long", "剪贴板内容超过单次长度上限", "缩短内容后重试", CONTROL_FALLBACK),
    DUPLICATE_CONTENT("duplicate_content", "重复内容已忽略", "无需重复发送相同内容", CONTROL_FALLBACK),
    SEND_FAILED("send_failed", "内容没能发到电脑", "确认电脑仍在线后重试", CONTROL_FALLBACK),
    UNKNOWN("unknown", "控制失败", "停止控制后重新发起", CONTROL_FALLBACK);

    companion object {
        private val byWire = entries.associateBy { it.wire }

        fun fromWire(value: String?): ControlErrorCode = byWire[value] ?: UNKNOWN
    }
}

data class ControlErrorCopy(
    val reason: String,
    val action: String,
    val fallback: String,
)

object ControlErrorCatalog {
    fun copyOf(code: ControlErrorCode): ControlErrorCopy =
        ControlErrorCopy(code.reason, code.action, code.fallback)

    fun copyOf(wire: String?): ControlErrorCopy = copyOf(ControlErrorCode.fromWire(wire))
}

/** 本地计数与 P95 注入延迟；注入延迟样本只保留最近 200 个。 */
class ControlDiagnostics(private val maxSamples: Int = 200, private val maxEvents: Int = 20) {
    data class Counters(
        val requests: Long = 0,
        val grants: Long = 0,
        val denials: Long = 0,
        val injections: Long = 0,
        val failures: Long = 0,
        val p95InjectionLatencyMs: Long = 0,
        val stuckKeyReleases: Long = 0,
    )

    data class Event(
        val timestampMs: Long,
        val code: ControlErrorCode,
        val phase: String,
        val latencyMs: Long? = null,
    )

    private var requests = 0L
    private var grants = 0L
    private var denials = 0L
    private var injections = 0L
    private var failures = 0L
    private var stuckKeyReleases = 0L
    private val latencies = ArrayDeque<Long>()
    private val events = ArrayDeque<Event>()

    fun request() {
        requests++
    }

    fun grant() {
        grants++
    }

    fun denial() {
        denials++
    }

    fun injection(latencyMs: Long) {
        injections++
        latencies.addLast(latencyMs.coerceAtLeast(0))
        while (latencies.size > maxSamples) latencies.removeFirst()
    }

    fun failure(code: ControlErrorCode, phase: String, timestampMs: Long = System.currentTimeMillis(), latencyMs: Long? = null) {
        failures++
        events.addLast(Event(timestampMs, code, phase, latencyMs))
        while (events.size > maxEvents) events.removeFirst()
    }

    fun stuckKeyRelease() {
        stuckKeyReleases++
    }

    fun counters(): Counters = Counters(
        requests = requests,
        grants = grants,
        denials = denials,
        injections = injections,
        failures = failures,
        p95InjectionLatencyMs = p95(),
        stuckKeyReleases = stuckKeyReleases,
    )

    fun recentEvents(): List<Event> = events.toList()

    /** 导出只含错误码/阶段/时间/延迟，不含 requestId、坐标或设备名。 */
    fun exportLines(): List<String> = events.map {
        "${it.timestampMs}\t${it.code.wire}\t${it.phase}\t${it.latencyMs ?: "-"}"
    }

    private fun p95(): Long {
        if (latencies.isEmpty()) return 0
        val sorted = latencies.sorted()
        val index = ((sorted.size - 1) * 0.95).toInt()
        return sorted[index]
    }
}
