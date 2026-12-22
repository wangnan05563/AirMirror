package io.github.wangnan05563.airmirror.ui

/** 控制器 UI 状态：与协议状态机同名，但只负责展示，不持有授权/输入逻辑。 */
enum class ControlUiPhase {
    IDLE,
    REQUESTED,
    GRANTED,
    ACTIVE,
    STOPPED,
    DENIED,
    ERROR,
}

enum class ControlDirection {
    PHONE_TO_PC,
    PC_TO_PHONE,
}

data class ControlUiState(
    val phase: ControlUiPhase = ControlUiPhase.IDLE,
    val deviceName: String = "这台电脑",
    val direction: ControlDirection = ControlDirection.PHONE_TO_PC,
    val reason: String? = null,
    /**
     * T08577 / FR-17：文本输入入口是否可用。
     * 只有「本机已授权发送文本」且「对端声明支持接收文本」才为 true；否则浮层不给可点击入口。
     */
    val textEntryAvailable: Boolean = false,
    /** T08577 / FR-17：发送剪贴板入口是否可用；口径同 [textEntryAvailable]。 */
    val clipboardSendAvailable: Boolean = false,
)

/**
 * 控制器 UI 文案与可见性唯一出口：纯 Kotlin，JVM 单测直接锁状态差异与无障碍长度。
 * 状态用文字 + 图标槽位表达，不依赖颜色；未知原因不显示裸异常。
 */
object ControlUiCopy {

    fun visible(state: ControlUiState): Boolean = state.phase != ControlUiPhase.IDLE

    fun status(state: ControlUiState): String {
        val p2a = state.direction == ControlDirection.PC_TO_PHONE
        return when (state.phase) {
            ControlUiPhase.IDLE -> ""
            ControlUiPhase.REQUESTED -> if (p2a) "电脑请求控制本机" else "等待电脑授权"
            ControlUiPhase.GRANTED -> "已授权，正在建立控制"
            ControlUiPhase.ACTIVE -> if (p2a) "电脑正在控制本机" else "正在控制电脑"
            ControlUiPhase.STOPPED -> "已停止${reasonSuffix(state.reason)}"
            ControlUiPhase.DENIED -> if (p2a) "本机已拒绝电脑控制" else "电脑已拒绝控制"
            ControlUiPhase.ERROR -> "控制失败${reasonSuffix(state.reason)}"
        }
    }

    fun direction(state: ControlUiState): String = when {
        state.phase == ControlUiPhase.IDLE -> ""
        state.direction == ControlDirection.PHONE_TO_PC -> "手机控制电脑"
        else -> "电脑控制手机"
    }

    fun canStop(state: ControlUiState): Boolean = when (state.phase) {
        ControlUiPhase.REQUESTED, ControlUiPhase.GRANTED, ControlUiPhase.ACTIVE -> true
        else -> false
    }

    fun stopLabel(state: ControlUiState): String = when {
        state.phase != ControlUiPhase.REQUESTED -> "停止控制"
        state.direction == ControlDirection.PC_TO_PHONE -> "拒绝控制"
        else -> "取消请求"
    }

    fun statusDescription(state: ControlUiState): String {
        val name = clip(state.deviceName.ifBlank { "这台电脑" }, 10)
        val p2a = state.direction == ControlDirection.PC_TO_PHONE
        return when (state.phase) {
            ControlUiPhase.IDLE -> ""
            ControlUiPhase.REQUESTED -> if (p2a) {
                "电脑「$name」请求控制本机，30 秒内不确认将自动拒绝"
            } else {
                "正在等待电脑「$name」授权控制"
            }
            ControlUiPhase.GRANTED -> "电脑「$name」已授权，正在建立控制"
            ControlUiPhase.ACTIVE -> if (p2a) {
                "电脑「$name」正在控制本机，点按停止控制可立即退出"
            } else {
                "正在控制电脑「$name」，点按停止控制可立即退出"
            }
            ControlUiPhase.STOPPED -> "已停止控制${reasonSuffix(state.reason)}"
            ControlUiPhase.DENIED -> if (p2a) {
                "本机已拒绝电脑「$name」的控制"
            } else {
                "电脑「$name」已拒绝控制"
            }
            ControlUiPhase.ERROR -> "控制失败${reasonSuffix(state.reason)}"
        }
    }

    fun gestureHint(): String = "单指点击、拖拽、长按、双指缩放；也可用右下鼠标条左键、滚轮、右键与快捷操作面板"

    fun virtualMouseLabel(): String = "虚拟鼠标"

    fun fineLabel(): String = "精细"

    fun virtualMouseDescription(enabled: Boolean): String =
        if (enabled) "虚拟鼠标已开启，任意位置拖动移动指针，点按关闭并恢复触摸控制"
        else "开启虚拟鼠标，全屏任意位置拖动，用相对移动精细定位"

    fun fineDescription(enabled: Boolean): String =
        if (enabled) "精细模式已开启，点按恢复标准灵敏度" else "开启精细模式，指针移动更慢，便于点小目标"

    fun virtualMouseHint(): String = "虚拟鼠标：在屏幕任意位置拖动移动指针（不遮挡画面），单击左键、长按右键；双指上下滚动、双指缩放，也可用右下鼠标条"

    fun virtualMouseAnnouncement(enabled: Boolean): String =
        if (enabled) "虚拟鼠标已开启" else "已恢复触摸控制"

    /** 浮层动作按钮的可访问名：文案层唯一出口，界面层只经 A11y.describe 接线。 */
    fun stopControlDescription(): String = "停止控制，立即释放鼠标并退出"

    /** 图标化的顶部按钮没有可见文字，读屏名字必须随状态说清「停止 / 取消 / 拒绝」。 */
    fun stopActionDescription(state: ControlUiState): String = when {
        state.phase == ControlUiPhase.REQUESTED && state.direction == ControlDirection.PC_TO_PHONE ->
            "拒绝控制，立即拒绝电脑的控制请求"

        state.phase == ControlUiPhase.REQUESTED -> "取消请求，撤回本次控制请求"
        else -> stopControlDescription()
    }

    /**
     * T08745 裁决：X 只隐藏工具栏，不结束控制会话。
     * 读屏名必须说清「控制仍在」，避免用户以为已经断开。
     */
    fun hideToolbarLabel(): String = "隐藏工具栏"

    fun hideToolbarDescription(): String = "隐藏工具栏，控制保持连接；可在设置页重新显示"

    fun hideToolbarAnnouncement(): String = "工具栏已隐藏，控制仍在连接"

    fun showToolbarLabel(): String = "显示工具栏"

    fun showToolbarDescription(): String = "显示控制工具栏，控制连接保持不变"

    fun toolbarShownAnnouncement(): String = "工具栏已显示"

    fun gestureHintDescription(): String = "查看手势提示：触控画面或右下鼠标条，支持左键、滚轮、右键与快捷操作面板"

    // ───────────────────────── T08577 / FR-17 文本与剪贴板 ─────────────────────────

    fun textInputLabel(): String = "文本"

    fun sendClipboardLabel(): String = "剪贴板"

    fun textInputDescription(): String = "输入文本发送到电脑，单次上限 4096 字节"

    fun sendClipboardDescription(): String = "把本机剪贴板内容发送到电脑"

    /** 入口只在「本机已授权 + 对端支持」时出现；这里给出缺席原因，供设置页与提示统一口径。 */
    fun textEntryHiddenReason(authorized: Boolean, peerSupported: Boolean): String = when {
        !authorized -> "先在设置里打开「发送文本输入」"
        !peerSupported -> "对端不支持文本输入"
        else -> ""
    }

    fun clipboardEntryHiddenReason(authorized: Boolean, peerSupported: Boolean): String = when {
        !authorized -> "先在设置里打开「发送剪贴板内容」"
        !peerSupported -> "对端不支持剪贴板同步"
        else -> ""
    }

    fun textSentAnnouncement(): String = "文本已发送"

    fun clipboardSentAnnouncement(): String = "剪贴板内容已发送"

    /** 主动停止后的播报文案。 */
    fun stoppedAnnouncement(): String = "已停止控制"

    fun reasonLabel(reason: String?): String = when (reason) {
        "timeout" -> "授权超时"
        "lock" -> "电脑已锁屏"
        "error" -> "连接异常"
        "projection_revoked" -> "录屏授权已撤销"
        "accessibility_revoked" -> "无障碍已关闭"
        "conflict" -> "控制方向冲突"
        else -> ""
    }

    private fun reasonSuffix(reason: String?): String {
        val label = reasonLabel(reason)
        return if (label.isEmpty()) "" else "：$label"
    }

    private fun clip(value: String, max: Int): String = if (value.length <= max) value else value.take(max)
}
