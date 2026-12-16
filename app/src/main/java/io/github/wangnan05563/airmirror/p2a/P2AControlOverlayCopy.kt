package io.github.wangnan05563.airmirror.p2a

/**
 * P2A 被控端授权/常驻标识的全部文案，纯 Kotlin 单测直接锁 30 秒超时、设备来源、
 * 操作范围与停止语义；UI 只负责排版，不在 View 里拼字符串。
 */
object P2AControlOverlayCopy {

    const val COUNTDOWN_SECONDS = 30

    fun requestTitle(): String = "电脑请求控制本机"

    fun requestDevice(from: String): String = "控制设备：${clip(from)}"

    fun requestSource(): String = "来源：同一局域网 · 已通过投屏授权"

    fun requestScope(): String = "操作范围：点击、拖拽、长按、滚动、返回、Home、最近任务"

    fun countdown(seconds: Int): String = "${seconds.coerceAtLeast(0)} 秒后自动拒绝"

    fun allowLabel(): String = "允许"

    fun denyLabel(): String = "拒绝"

    fun allowDescription(): String = "允许电脑控制本机；仅本次会话有效"

    fun denyDescription(): String = "拒绝电脑控制本机；不会再次弹窗"

    fun activeTitle(): String = "电脑正在控制本机"

    /** 仅用于读屏描述；顶部横幅只显示 activeTitle，不再把设备名和冗余提示挤进可见文案。 */
    fun activeDetail(from: String): String = "控制设备：${clip(from)}"

    fun stopLabel(): String = "停止控制"

    fun stopDescription(): String = "停止远程控制，立即释放鼠标与手势"

    fun terminal(reason: String): String {
        val label = when (reason) {
            "timeout" -> "授权超时"
            "lock" -> "本机已锁屏"
            "projection_revoked" -> "录屏授权已撤销"
            "accessibility_revoked" -> "无障碍已关闭"
            "conflict" -> "控制方向冲突"
            "control_disabled" -> "允许被控制已关闭"
            "session_ended" -> "会话已结束"
            "error" -> "连接异常"
            "denied" -> "本机已拒绝"
            "user" -> "用户已停止"
            else -> ""
        }
        return if (label.isEmpty()) "远程控制已停止" else "远程控制已停止：$label"
    }

    private fun clip(value: String): String {
        val safe = value.ifBlank { "远程电脑" }
        return if (safe.length <= 16) safe else safe.take(16)
    }
}
