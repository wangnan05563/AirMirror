package io.github.wangnan05563.airmirror.pc.multi

/** UI 色调令牌（由 Swing 组件映射到具体颜色，不依赖具体主题）。 */
enum class TerminalVisualTone {
    NEUTRAL,
    INFO,
    SUCCESS,
    WARNING,
    DANGER,
}

/** 状态覆盖层的主操作（FR-04 / §4.7.4）。 */
enum class TerminalPrimaryAction {
    NONE,
    CONNECT,
    RETRY,
    REQUEST_CONTROL,
    REAUTHORIZE,
    PAUSE_SYNC,
    RESUME_SYNC,
}

/**
 * 单台终端的可视化状态：同时给出文字、色调、图标、徽标、覆盖层文案与主操作，
 * 避免只靠颜色表达状态（FR-09 / NFR-11）。
 */
data class TerminalVisualState(
    val statusLabel: String,
    val detail: String? = null,
    val tone: TerminalVisualTone = TerminalVisualTone.NEUTRAL,
    val icon: String = "●",
    val badge: String? = null,
    val overlayText: String? = null,
    val primaryAction: TerminalPrimaryAction = TerminalPrimaryAction.NONE,
    val primaryActionLabel: String? = null,
    val syncLabel: String? = null,
    /** 批量任务态（FR-04 维度③）：与授权态、同步角色正交组合展示。 */
    val batchLabel: String? = null,
)

object TerminalVisualMapper {

    fun resolve(
        entry: TerminalEntry,
        syncEnabled: Boolean = false,
        /** 由调用方结合终端池提供的暂停可用性（主控/最后一台不可暂停）；缺省按单条目规则判断。 */
        canPauseOverride: Boolean? = null,
    ): TerminalVisualState {
        val securityDenial = entry.security.denialReason()
        if (securityDenial != null) {
            val overlay = if (entry.security.guestSession) "访客会话仅观看，不允许控制" else "明文会话不允许控制"
            return TerminalVisualState(
                statusLabel = "禁止控制",
                detail = securityDenial.substringAfter("：", securityDenial),
                tone = TerminalVisualTone.DANGER,
                icon = "🔒",
                badge = if (entry.security.guestSession) "访客" else "明文",
                overlayText = overlay,
            )
        }
        val base = when (entry.sessionState) {
            TerminalSessionState.DISCONNECTED -> TerminalVisualState(
                statusLabel = "未连接",
                tone = TerminalVisualTone.NEUTRAL,
                icon = "○",
                badge = "未连接",
                overlayText = "未连接，请添加或连接终端",
                primaryAction = TerminalPrimaryAction.CONNECT,
                primaryActionLabel = "连接",
            )
            TerminalSessionState.CONNECTING -> TerminalVisualState(
                statusLabel = "连接中",
                detail = "正在建立媒体会话…",
                tone = TerminalVisualTone.INFO,
                icon = "⟳",
                badge = "连接中",
                overlayText = "连接中，请稍候…",
            )
            TerminalSessionState.READ_ONLY -> TerminalVisualState(
                statusLabel = "只读（未授权）",
                detail = "未授权控制，注入次数为 0",
                tone = TerminalVisualTone.WARNING,
                icon = "👁",
                badge = "只读",
                overlayText = "只读 · 未授权控制",
                primaryAction = TerminalPrimaryAction.REQUEST_CONTROL,
                primaryActionLabel = "请求控制",
            )
            TerminalSessionState.REQUESTING -> TerminalVisualState(
                statusLabel = "请求授权中",
                detail = "请在手机上点击允许（30 秒内有效）",
                tone = TerminalVisualTone.INFO,
                icon = "⏳",
                badge = "等待授权",
                overlayText = "等待授权（30 秒超时）",
            )
            TerminalSessionState.ACTIVE -> activeState(entry, syncEnabled, canPauseOverride)
            TerminalSessionState.AUTH_INVALID -> TerminalVisualState(
                statusLabel = "权限失效",
                detail = entry.lastMessage ?: "锁屏或权限撤销，已移出同步组",
                tone = TerminalVisualTone.DANGER,
                icon = "⛔",
                badge = "权限失效",
                overlayText = "控制权限已撤销，已移出同步",
                primaryAction = TerminalPrimaryAction.REAUTHORIZE,
                primaryActionLabel = "重新授权",
            )
            TerminalSessionState.OFFLINE -> TerminalVisualState(
                statusLabel = "离线",
                detail = entry.lastMessage ?: "连接已断开，已移出同步组",
                tone = TerminalVisualTone.DANGER,
                icon = "⚠",
                badge = "离线",
                overlayText = "已离线，已移出同步",
                primaryAction = TerminalPrimaryAction.RETRY,
                primaryActionLabel = "重新连接",
            )
        }
        return base.copy(
            syncLabel = if (syncEnabled || entry.inSyncGroup) entry.syncRole.label else null,
            batchLabel = entry.batchState.label,
        )
    }

    private fun activeState(
        entry: TerminalEntry,
        syncEnabled: Boolean,
        canPauseOverride: Boolean?,
    ): TerminalVisualState {
        val inGroup = entry.syncRole != SyncRole.NOT_IN_GROUP
        if (entry.syncRole == SyncRole.PAUSED) {
            val badge = if (entry.lagging) "已暂停 · 滞后" else "已暂停同步"
            return TerminalVisualState(
                statusLabel = "已暂停同步",
                detail = if (entry.lagging) "超过 1.5s 无 input_stats，已自动暂停该台" else "仅暂停该台，可随时恢复",
                tone = TerminalVisualTone.WARNING,
                icon = "⏸",
                badge = badge,
                overlayText = badge,
                primaryAction = TerminalPrimaryAction.RESUME_SYNC,
                primaryActionLabel = "恢复同步",
                syncLabel = entry.syncRole.label,
            )
        }
        // FR-25：主控不可暂停；最后一台可广播成员不可暂停（由调用方结合终端池传入）
        val canPause = canPauseOverride
            ?: (syncEnabled && inGroup && entry.syncRole != SyncRole.MASTER)
        if (entry.lagging) {
            return TerminalVisualState(
                statusLabel = "可控制 · 滞后",
                detail = "超过 1.5s 未收到 input_stats，暂不摘除",
                tone = TerminalVisualTone.WARNING,
                icon = "🐢",
                badge = "滞后",
                overlayText = "滞后（可暂停该台）",
                primaryAction = if (canPause) TerminalPrimaryAction.PAUSE_SYNC else TerminalPrimaryAction.NONE,
                primaryActionLabel = if (canPause) "暂停该台" else null,
                syncLabel = entry.syncRole.label,
            )
        }
        return TerminalVisualState(
            statusLabel = "可控制",
            tone = TerminalVisualTone.SUCCESS,
            icon = "✓",
            badge = "可控制",
            overlayText = null,
            primaryAction = if (canPause) TerminalPrimaryAction.PAUSE_SYNC else TerminalPrimaryAction.NONE,
            primaryActionLabel = if (canPause) "暂停该台" else null,
            syncLabel = entry.syncRole.label,
        )
    }
}