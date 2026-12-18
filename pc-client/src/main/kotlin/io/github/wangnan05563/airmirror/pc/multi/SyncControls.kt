package io.github.wangnan05563.airmirror.pc.multi

import java.awt.BorderLayout
import java.awt.Color
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Font
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JCheckBox
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities

/** 工具栏同步开关的展示状态（FR-22）：是否可切换、禁用原因 tooltip、状态文字。 */
data class SyncToggleUiState(
    val canToggle: Boolean,
    val enabled: Boolean,
    val stateLabel: String,
    val tooltip: String?,
)

/** FR-23：同步模式分段选择器展示状态。 */
data class SyncModeSelectorState(
    val enabled: Boolean,
    val mode: SyncBroadcastMode,
    val options: List<SyncBroadcastMode>,
    val tooltip: String?,
)

/** 同步组列表的一行纯模型（FR-22 / §4.7.3 / FR-25）。 */
data class SyncGroupRowModel(
    val entry: TerminalEntry,
    val checked: Boolean,
    val checkEnabled: Boolean,
    val disabledReason: String?,
    val roleBadge: String?,
    val roleBadgeVisible: Boolean,
    val authLabel: String,
    val showAuthLabel: Boolean,
    val canPause: Boolean = false,
    val pauseDisabledReason: String? = null,
    val canResume: Boolean = false,
    val resumeDisabledReason: String? = null,
)

/** FR-22 同步组/同步开关/状态条文案计算（无头可断言）。 */
object SyncUiFormatter {
    const val SYNC_TITLE = "同步组"
    const val SWITCH_LABEL = "同步操作"
    const val SYNC_ON_SUFFIX = "已开启"
    const val SYNC_OFF_SUFFIX = "已关闭"

    fun toggleState(pool: TerminalPoolModel): SyncToggleUiState {
        if (pool.batchTaskActive) {
            return SyncToggleUiState(
                canToggle = false,
                enabled = pool.syncEnabled,
                stateLabel = if (pool.syncEnabled) SYNC_ON_SUFFIX else SYNC_OFF_SUFFIX,
                tooltip = BatchSyncMessages.LOCKED,
            )
        }
        val members = pool.syncMembers()
        if (pool.syncEnabled) {
            return SyncToggleUiState(
                canToggle = true,
                enabled = true,
                stateLabel = SYNC_ON_SUFFIX,
                tooltip = "关闭同步操作（停止广播，保留控制授权）",
            )
        }
        val available = members.count { it.controllable && it.syncRole != SyncRole.PAUSED }
        val canEnable = available >= 2 && members.size >= 2 &&
            members.all { it.sessionState == TerminalSessionState.ACTIVE && !it.security.restricted }
        val tip = if (canEnable) {
            "开启同步操作"
        } else {
            "${TerminalPoolModel.SYNC_NEED_TWO_MESSAGE}（当前 $available 台可同步）"
        }
        return SyncToggleUiState(canToggle = canEnable, enabled = false, stateLabel = SYNC_OFF_SUFFIX, tooltip = tip)
    }

    /** FR-23：模式选择器仅在同步开启且组内 ≥2 台可用成员时启用；禁用时返回原因。 */
    fun modeSelector(pool: TerminalPoolModel): SyncModeSelectorState {
        val members = pool.syncMembers()
        if (pool.batchTaskActive) {
            return SyncModeSelectorState(
                enabled = false,
                mode = pool.syncMode,
                options = SyncBroadcastMode.values().toList(),
                tooltip = BatchSyncMessages.MODE_LOCKED,
            )
        }
        val available = members.count {
            it.sessionState == TerminalSessionState.ACTIVE && !it.security.restricted && it.syncRole != SyncRole.PAUSED
        }
        val enabled = pool.syncEnabled && members.size >= 2 && available >= 2
        val tooltip = when {
            enabled -> null
            !pool.syncEnabled -> SyncModeMessages.MODE_DISABLED_SYNC_OFF
            else -> SyncModeMessages.MODE_DISABLED_NEED_TWO
        }
        return SyncModeSelectorState(
            enabled = enabled,
            mode = pool.syncMode,
            options = SyncBroadcastMode.values().toList(),
            tooltip = tooltip,
        )
    }

    /** FR-23 / FR-26：「设为主控」仅在主从模式且该台为组内可广播成员（非主控）时可用。 */
    fun setMasterBlockReason(pool: TerminalPoolModel, deviceId: String): String? {
        if (pool.batchTaskActive) return BatchSyncMessages.LOCKED
        if (!pool.syncEnabled) return SyncMasterMessages.SYNC_OFF
        if (pool.syncMode != SyncBroadcastMode.MASTER_SLAVE) return SyncMasterMessages.ALL_BROADCAST
        val entry = pool.get(deviceId) ?: return SyncMasterMessages.NOT_IN_GROUP
        if (entry.syncRole == SyncRole.NOT_IN_GROUP) return SyncMasterMessages.NOT_IN_GROUP
        if (entry.syncRole == SyncRole.PAUSED) return SyncMasterMessages.PAUSED
        if (entry.sessionState != TerminalSessionState.ACTIVE || entry.security.restricted) {
            return SyncMasterMessages.NOT_CONTROLLABLE
        }
        if (entry.syncRole == SyncRole.MASTER) return SyncMasterMessages.ALREADY_MASTER
        return null
    }

    fun canSetMaster(pool: TerminalPoolModel, deviceId: String): Boolean =
        setMasterBlockReason(pool, deviceId) == null

    /** FR-25：当前不可暂停的原因；null 表示可暂停（同步开启、非主控、仍保留至少 1 台可广播成员）。 */
    fun pauseBlockReason(pool: TerminalPoolModel, deviceId: String): String? {
        if (pool.batchTaskActive) return BatchSyncMessages.LOCKED
        if (!pool.syncEnabled) return SyncPauseMessages.SYNC_OFF
        val entry = pool.get(deviceId) ?: return SyncPauseMessages.NOT_IN_GROUP
        if (entry.syncRole == SyncRole.NOT_IN_GROUP) return SyncPauseMessages.NOT_IN_GROUP
        if (entry.syncRole == SyncRole.PAUSED) return SyncPauseMessages.ALREADY_PAUSED
        if (entry.sessionState != TerminalSessionState.ACTIVE || entry.security.restricted) {
            return SyncPauseMessages.NOT_CONTROLLABLE
        }
        if (pool.syncMode == SyncBroadcastMode.MASTER_SLAVE && entry.syncRole == SyncRole.MASTER) {
            return SyncPauseMessages.MASTER_CANNOT_PAUSE
        }
        val remaining = pool.syncMembers().count {
            it.deviceId != deviceId && it.syncRole != SyncRole.PAUSED &&
                it.sessionState == TerminalSessionState.ACTIVE && !it.security.restricted
        }
        if (remaining < 1) return SyncPauseMessages.LAST_BROADCASTABLE
        return null
    }

    fun canPauseSync(pool: TerminalPoolModel, deviceId: String): Boolean = pauseBlockReason(pool, deviceId) == null

    /** FR-25：恢复同步前校验该台仍为 ACTIVE；否则返回提示重新授权的原因。 */
    fun resumeBlockReason(pool: TerminalPoolModel, deviceId: String): String? {
        if (pool.batchTaskActive) return BatchSyncMessages.LOCKED
        val entry = pool.get(deviceId) ?: return SyncPauseMessages.NOT_PAUSED
        if (entry.syncRole != SyncRole.PAUSED) {
            return if (entry.sessionState != TerminalSessionState.ACTIVE || entry.security.restricted) {
                SyncPauseMessages.RESUME_REQUIRES_CONTROL
            } else {
                SyncPauseMessages.NOT_PAUSED
            }
        }
        if (entry.sessionState != TerminalSessionState.ACTIVE || entry.security.restricted) {
            return SyncPauseMessages.RESUME_REQUIRES_CONTROL
        }
        if (!pool.syncEnabled) return SyncPauseMessages.SYNC_OFF
        return null
    }

    fun canResumeSync(pool: TerminalPoolModel, deviceId: String): Boolean = resumeBlockReason(pool, deviceId) == null

    /** 同步状态条文案：主从模式含主控，全广播不显示主控；含暂停计数与仅剩 1 台可广播提示。 */
    fun statusText(pool: TerminalPoolModel, mode: SyncBroadcastMode): String {
        if (pool.batchTaskActive) {
            return if (pool.syncEnabled) BatchSyncMessages.PAUSED_STATUS else "同步未开启 · 批量任务中保持关闭"
        }
        val members = pool.syncMembers()
        val paused = members.count { it.syncRole == SyncRole.PAUSED }
        val broadcastable = members.count {
            it.sessionState == TerminalSessionState.ACTIVE && !it.security.restricted && it.syncRole != SyncRole.PAUSED
        }
        val base = if (mode == SyncBroadcastMode.ALL_BROADCAST) {
            "同步中 · 全广播 · 共 ${members.size} 台"
        } else {
            val master = members.firstOrNull { it.syncRole == SyncRole.MASTER }?.displayName ?: "—"
            "同步中 · 共 ${members.size} 台 · 主控：$master · ${mode.label}"
        }
        val extras = ArrayList<String>()
        if (paused > 0) extras += "已暂停 $paused 台"
        if (broadcastable <= 1) extras += "当前仅 $broadcastable 台可广播成员，恢复其他成员后恢复同步广播"
        return (listOf(base) + extras).joinToString(" · ")
    }

    fun rows(pool: TerminalPoolModel): List<SyncGroupRowModel> {
        val entries = pool.entries()
        val members = entries.filter { it.syncRole != SyncRole.NOT_IN_GROUP }
        val memberCount = members.size
        val syncOn = pool.syncEnabled
        val mode = pool.syncMode
        val batchLocked = pool.batchTaskActive
        return entries.map { entry ->
            val checked = entry.syncRole != SyncRole.NOT_IN_GROUP
            val denial = entry.security.denialReason()
            val reason = when {
                batchLocked -> BatchSyncMessages.LOCKED
                checked -> null
                denial != null -> denial
                entry.sessionState != TerminalSessionState.ACTIVE ->
                    "仅已授权（可控制）终端可加入同步组，当前为${entry.sessionState.label}"
                memberCount >= TerminalPoolModel.MAX_SYNC_TERMINALS -> TerminalPoolModel.SYNC_FULL_MESSAGE
                else -> null
            }
            val roleText = if (mode == SyncBroadcastMode.ALL_BROADCAST) {
                when (entry.syncRole) {
                    SyncRole.MASTER, SyncRole.SLAVE -> "成员"
                    SyncRole.PAUSED -> "已暂停同步"
                    SyncRole.NOT_IN_GROUP -> ""
                }
            } else {
                when (entry.syncRole) {
                    SyncRole.MASTER -> "主控"
                    SyncRole.SLAVE -> "从控"
                    SyncRole.PAUSED -> "已暂停同步"
                    SyncRole.NOT_IN_GROUP -> ""
                }
            }
            SyncGroupRowModel(
                entry = entry,
                checked = checked,
                checkEnabled = !batchLocked && (checked || reason == null),
                disabledReason = reason,
                roleBadge = roleText.takeIf { syncOn && it.isNotEmpty() },
                roleBadgeVisible = syncOn && checked,
                authLabel = TerminalTileMapper.authHint(entry),
                showAuthLabel = !syncOn,
                canPause = !batchLocked && syncOn && checked && pauseBlockReason(pool, entry.deviceId) == null,
                pauseDisabledReason = if (batchLocked) {
                    if (checked) BatchSyncMessages.LOCKED else null
                } else if (syncOn && checked && entry.syncRole != SyncRole.PAUSED) {
                    pauseBlockReason(pool, entry.deviceId)
                } else {
                    null
                },
                canResume = !batchLocked && syncOn && checked && entry.syncRole == SyncRole.PAUSED &&
                    resumeBlockReason(pool, entry.deviceId) == null,
                resumeDisabledReason = if (batchLocked) {
                    if (checked) BatchSyncMessages.LOCKED else null
                } else if (syncOn && checked && entry.syncRole == SyncRole.PAUSED) {
                    resumeBlockReason(pool, entry.deviceId)
                } else {
                    null
                },
            )
        }
    }
}

/**
 * FR-22 同步组侧栏：每行复选框 + 状态点 + 名称 + 角色/授权徽标；
 * 未授权/离线项复选框置灰并给出原因；勾选即加入同步组，取消勾选即摘除。
 */
class SyncGroupPanel(
    private val pool: TerminalPoolModel,
    private val onSyncChanged: () -> Unit = {},
) : JPanel(BorderLayout(0, 6)) {
    val titleLabel = JLabel("同步组（0/0）").apply {
        name = "sync-group-title"
        font = font.deriveFont(Font.BOLD, 13f)
    }
    val rowsContainer = JPanel().apply {
        name = "sync-group-rows"
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        isOpaque = false
    }
    val noticeLabel = JLabel("").apply {
        name = "sync-group-notice"
        foreground = Color(0xB45309)
        font = font.deriveFont(12f)
    }

    val checkBoxes: MutableMap<String, JCheckBox> = LinkedHashMap()

    /** FR-25：每行的暂停/恢复按钮，按 deviceId 索引。 */
    val pauseButtons: MutableMap<String, javax.swing.JButton> = LinkedHashMap()
    var rowsModel: List<SyncGroupRowModel> = emptyList()
        private set

    private val poolListener: (TerminalPoolEvent) -> Unit = {
        SwingUtilities.invokeLater { refresh() }
    }

    init {
        name = "sync-group-panel"
        preferredSize = Dimension(250, 360)
        border = BorderFactory.createCompoundBorder(
            BorderFactory.createLineBorder(Color(0xE2E8F0)),
            BorderFactory.createEmptyBorder(8, 8, 8, 8),
        )
        add(titleLabel, BorderLayout.NORTH)
        add(rowsContainer, BorderLayout.CENTER)
        add(noticeLabel, BorderLayout.SOUTH)
        pool.addListener(poolListener)
        refresh()
    }

    fun refresh() {
        rowsModel = SyncUiFormatter.rows(pool)
        rowsContainer.removeAll()
        checkBoxes.clear()
        pauseButtons.clear()
        titleLabel.text = "${SyncUiFormatter.SYNC_TITLE}（${rowsModel.count { it.checked }}/${rowsModel.size}）"
        for (row in rowsModel) {
            val entry = row.entry
            val rowPanel = JPanel(BorderLayout(4, 0)).apply {
                name = "sync-row-${entry.deviceId}"
                isOpaque = false
                border = BorderFactory.createEmptyBorder(2, 0, 2, 0)
                maximumSize = Dimension(Int.MAX_VALUE, 30)
            }
            val check = JCheckBox().apply {
                name = "sync-check-${entry.deviceId}"
                isSelected = row.checked
                isEnabled = row.checkEnabled
                toolTipText = row.disabledReason ?: if (row.checked) "取消勾选以移出同步组" else "勾选加入同步组"
                isFocusPainted = false
            }
            check.addActionListener {
                noticeLabel.text = ""
                if (check.isSelected) {
                    when (val result = pool.joinSync(entry.deviceId)) {
                        is SyncMembershipResult.Ok -> Unit
                        is SyncMembershipResult.Rejected -> noticeLabel.text = result.reason
                    }
                } else {
                    pool.leaveSync(entry.deviceId)
                }
                onSyncChanged()
                refresh()
            }
            val tone = TerminalVisualMapper.resolve(entry, pool.syncEnabled).tone
            val dot = JLabel("●").apply {
                foreground = TerminalStatusOverlay.toneColor(tone)
                font = font.deriveFont(11f)
            }
            val nameLabel = JLabel(entry.displayName).apply {
                name = "sync-name-${entry.deviceId}"
                font = font.deriveFont(12f)
            }
            val badge = JLabel(
                when {
                    row.showAuthLabel -> row.authLabel
                    else -> row.roleBadge.orEmpty()
                },
            ).apply {
                name = "sync-badge-${entry.deviceId}"
                font = font.deriveFont(Font.BOLD, 11f)
                foreground = when {
                    row.showAuthLabel -> Color(0x64748B)
                    entry.syncRole == SyncRole.PAUSED -> Color(0xB45309)
                    else -> Color(0x1D4ED8)
                }
                isVisible = row.showAuthLabel || row.roleBadgeVisible
            }
            rowPanel.add(check, BorderLayout.WEST)
            rowPanel.add(
                JPanel(FlowLayout(FlowLayout.LEFT, 4, 0)).apply {
                    isOpaque = false
                    add(dot)
                    add(nameLabel)
                    add(badge)
                },
                BorderLayout.CENTER,
            )
            if (pool.syncEnabled && row.checked) {
                val paused = entry.syncRole == SyncRole.PAUSED
                val actionButton = javax.swing.JButton(if (paused) "恢复" else "暂停").apply {
                    name = if (paused) "sync-resume-${entry.deviceId}" else "sync-pause-${entry.deviceId}"
                    font = font.deriveFont(11f)
                    isFocusPainted = false
                    margin = java.awt.Insets(0, 5, 0, 5)
                    isEnabled = if (paused) row.canResume else row.canPause
                    toolTipText = if (paused) {
                        row.resumeDisabledReason ?: "恢复该台同步（校验仍为可控制）"
                    } else {
                        row.pauseDisabledReason ?: "暂停该台同步（仅本台单机操作，不广播）"
                    }
                    addActionListener {
                        val result = if (paused) {
                            pool.resumeSyncDetailed(entry.deviceId)
                        } else {
                            pool.pauseSyncDetailed(entry.deviceId)
                        }
                        noticeLabel.text = when (result) {
                            is SyncPauseResult.Ok -> if (paused) "" else "已暂停 ${entry.displayName} 同步，可继续在本机单机操作"
                            is SyncPauseResult.Rejected -> result.reason
                        }
                        if (result is SyncPauseResult.Ok) onSyncChanged()
                        refresh()
                    }
                }
                pauseButtons[entry.deviceId] = actionButton
                rowPanel.add(actionButton, BorderLayout.EAST)
            }
            checkBoxes[entry.deviceId] = check
            rowsContainer.add(rowPanel)
        }
        rowsContainer.revalidate()
        rowsContainer.repaint()
    }
}