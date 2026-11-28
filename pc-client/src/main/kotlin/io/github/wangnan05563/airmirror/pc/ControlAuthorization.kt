package io.github.wangnan05563.airmirror.pc

/**
 * PC 被控授权 UI 的纯逻辑（PRD FR-02 / FR-07 / AC-03）：
 * 总开关默认关闭；访客/明文在弹窗之前就拒绝，绝不给“允许”入口；30 秒倒计时归零即拒绝。
 */
enum class PcControlGate {
    PROMPT,
    SWITCH_OFF,
    INSECURE_SESSION,
    GUEST_FORBIDDEN,
    CONTROL_BUSY,
}

data class PcControlRequest(
    val requestId: String,
    val requesterName: String,
    val source: String,
    val actions: String = "点击、拖拽、返回键",
)

object PcControlAuthorizationPolicy {

    /**
     * 顺序固定：明文→访客→总开关→已有控制。任一步失败都不创建弹窗，
     * 与 FR-08 的本地硬门禁同口径。
     */
    fun gate(
        allowControl: Boolean,
        secure: Boolean,
        guest: Boolean,
        hasActiveControl: Boolean,
    ): PcControlGate = when {
        !secure -> PcControlGate.INSECURE_SESSION
        guest -> PcControlGate.GUEST_FORBIDDEN
        !allowControl -> PcControlGate.SWITCH_OFF
        hasActiveControl -> PcControlGate.CONTROL_BUSY
        else -> PcControlGate.PROMPT
    }

    fun canShowPrompt(gate: PcControlGate): Boolean = gate == PcControlGate.PROMPT

    fun blockedMessage(gate: PcControlGate): String = when (gate) {
        PcControlGate.PROMPT -> ""
        PcControlGate.SWITCH_OFF -> "未开启「允许被控制」，已拒绝请求"
        PcControlGate.INSECURE_SESSION -> "当前会话未加密，不能开启远程控制"
        PcControlGate.GUEST_FORBIDDEN -> "访客会话不能开启远程控制"
        PcControlGate.CONTROL_BUSY -> "已有控制会话进行中，请先停止"
    }
}

/** 30 秒授权倒计时：纯逻辑，UI 计时器只负责每秒调用 [tick]。 */
class PcControlCountdown(seconds: Int = 30) {
    var remaining: Int = seconds
        private set

    init {
        require(seconds > 0) { "countdown must be positive" }
    }

    fun tick(): Int {
        if (remaining > 0) remaining--
        return remaining
    }

    fun expired(): Boolean = remaining <= 0
}

enum class PcControlDecision {
    ALLOW,
    DENY,
    TIMEOUT,
}

object PcControlCopy {
    fun title(): String = "远程控制请求"

    fun headline(request: PcControlRequest): String =
        "「${clip(request.requesterName, 20)}」请求控制这台电脑"

    fun source(request: PcControlRequest): String =
        "来源：${clip(request.source.ifBlank { "未知来源" }, 24)}"

    fun scope(request: PcControlRequest): String =
        "可执行：${clip(request.actions.ifBlank { "点击、拖拽、返回键" }, 24)}"

    fun countdown(seconds: Int): String = "$seconds 秒后自动拒绝"

    fun allow(): String = "允许控制"

    fun deny(): String = "拒绝"

    fun stopped(): String = "已停止远程控制"

    private fun clip(value: String, max: Int): String = if (value.length <= max) value else value.take(max)
}
