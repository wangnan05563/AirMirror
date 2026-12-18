package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec

/** 同步广播模式（FR-11 / FR-12）：主从模式仅主控可发起广播；全广播模式当前 Tab 终端为事件源。 */
enum class SyncBroadcastMode(val label: String) {
    MASTER_SLAVE("主从模式"),
    ALL_BROADCAST("全广播模式"),
}

/** 单屏大画面上的一次输入手势（FR-11 / AC-05）。 */
sealed class SyncGesture {
    abstract val atNs: Long

    data class Tap(val x: Double, val y: Double, override val atNs: Long) : SyncGesture()
    data class Drag(val points: List<Pair<Double, Double>>, override val atNs: Long) : SyncGesture()
    data class LongPress(val x: Double, val y: Double, override val atNs: Long) : SyncGesture()
    data class Scroll(val dy: Int, override val atNs: Long) : SyncGesture()
    data class Global(val action: ControlPacketCodec.InputAction, override val atNs: Long) : SyncGesture()
}

enum class SyncDispatchOutcome {
    /** 无终端/同步关闭/不可广播场景，仅本机执行（若本机可执行）。 */
    LOCAL_ONLY,

    /** 本机执行并成功下发给至少一台从控/其他成员。 */
    LOCAL_AND_BROADCAST,

    /** 主从模式下从控尝试操作：提示且不发送（本机与其它终端均不发送）。 */
    BLOCKED_SLAVE,

    /** FR-21：批量任务执行期间禁止手势广播（本机与其它终端均不发送）。 */
    BLOCKED_BATCH,

    /** 当前没有可操作的终端。 */
    NO_SOURCE,
}

/** 单屏 Tab 操作路由结果，供界面提示与可复核断言。 */
data class SyncDispatchResult(
    val sourceId: String?,
    val sourceRole: SyncRole?,
    val mode: SyncBroadcastMode,
    val outcome: SyncDispatchOutcome,
    val localExecuted: Boolean,
    val broadcastTargets: List<String>,
    val delivered: List<String>,
    val notice: String?,
)

/**
 * 单屏 Tab 视图下的同步联动路由器（FR-11 / AC-05）：
 * - 单屏 Tab 操作大画面时，以当前聚焦 Tab 为事件源；
 * - 主从模式：仅主控可发起广播，主控的 tap/拖动/长按/滚动/导航键在本机与全部可用从控同步生效；从控操作被提示且不发送；
 * - 全广播模式：当前 Tab 终端（已授权、已入组、未暂停、非受限）为事件源，本机 + 其余可用组内成员广播；
 * - 暂停/未入组终端在单屏下同样仅本机执行不广播；
 * - Tab 切换只改 selectedDeviceId，不改变同步组、也不触发重新授权（由 [WorkspaceLayoutController] 保证）。
 */
class TabSyncController(
    private val pool: TerminalPoolModel,
    private val sessions: TerminalSessionManager,
    private val layoutController: WorkspaceLayoutController = WorkspaceLayoutController(pool),
    private val modeProvider: () -> SyncBroadcastMode = { pool.syncMode },
    private val onNotice: (String) -> Unit = {},
) {
    val mode: SyncBroadcastMode get() = modeProvider()

    /** 当前 Tab 事件源：单屏聚焦设备（未选时回退首台）。 */
    val currentSourceId: String? get() = layoutController.focusedDeviceId()

    fun tap(x: Double, y: Double, atNs: Long = System.nanoTime()): SyncDispatchResult =
        dispatch(SyncGesture.Tap(x, y, atNs))

    fun drag(points: List<Pair<Double, Double>>, atNs: Long = System.nanoTime()): SyncDispatchResult =
        dispatch(SyncGesture.Drag(points, atNs))

    fun longPress(x: Double, y: Double, atNs: Long = System.nanoTime()): SyncDispatchResult =
        dispatch(SyncGesture.LongPress(x, y, atNs))

    fun scroll(dy: Int, atNs: Long = System.nanoTime()): SyncDispatchResult =
        dispatch(SyncGesture.Scroll(dy, atNs))

    fun global(action: ControlPacketCodec.InputAction, atNs: Long = System.nanoTime()): SyncDispatchResult =
        dispatch(SyncGesture.Global(action, atNs))

    /** 分发一次手势：返回本机执行、广播目标与送达结果；需要提示时同步回调 [onNotice]。 */
    fun dispatch(gesture: SyncGesture): SyncDispatchResult {
        val sourceId = currentSourceId
        val source = sourceId?.let { pool.get(it) }
        val mode = mode
        if (sourceId == null || source == null) {
            return SyncDispatchResult(null, null, mode, SyncDispatchOutcome.NO_SOURCE, false, emptyList(), emptyList(), null)
        }
        if (pool.batchTaskActive) {
            val notice = BatchSyncMessages.GESTURE_BLOCKED
            onNotice(notice)
            return SyncDispatchResult(
                sourceId = sourceId,
                sourceRole = source.syncRole,
                mode = mode,
                outcome = SyncDispatchOutcome.BLOCKED_BATCH,
                localExecuted = false,
                broadcastTargets = emptyList(),
                delivered = emptyList(),
                notice = notice,
            )
        }
        val syncOn = pool.syncEnabled
        val inGroup = source.syncRole != SyncRole.NOT_IN_GROUP
        val paused = source.syncRole == SyncRole.PAUSED
        val restricted = source.security.restricted

        // 主从模式：从控操作被提示且不发送（本机也不发送）
        if (syncOn && mode == SyncBroadcastMode.MASTER_SLAVE && source.syncRole == SyncRole.SLAVE) {
            val notice = SLAVE_BLOCKED_MESSAGE
            onNotice(notice)
            return SyncDispatchResult(
                sourceId = sourceId,
                sourceRole = source.syncRole,
                mode = mode,
                outcome = SyncDispatchOutcome.BLOCKED_SLAVE,
                localExecuted = false,
                broadcastTargets = emptyList(),
                delivered = emptyList(),
                notice = notice,
            )
        }

        val local = execute(sourceId, gesture)

        // 仅本机执行（不广播）的场景
        val localOnlyNotice: String? = when {
            !syncOn -> null
            restricted -> null
            paused -> PAUSED_LOCAL_ONLY_MESSAGE
            !inGroup -> NOT_IN_GROUP_LOCAL_ONLY_MESSAGE
            source.sessionState != TerminalSessionState.ACTIVE -> null
            else -> null
        }
        if (!syncOn || restricted || paused || !inGroup || source.sessionState != TerminalSessionState.ACTIVE) {
            if (localOnlyNotice != null) onNotice(localOnlyNotice)
            return SyncDispatchResult(
                sourceId = sourceId,
                sourceRole = source.syncRole,
                mode = mode,
                outcome = SyncDispatchOutcome.LOCAL_ONLY,
                localExecuted = local,
                broadcastTargets = emptyList(),
                delivered = emptyList(),
                notice = localOnlyNotice,
            )
        }

        // 同步开启且事件源可广播：计算目标成员
        val targets = pool.syncMembers()
            .asSequence()
            .filter { it.deviceId != sourceId }
            .filter { it.sessionState == TerminalSessionState.ACTIVE && !it.security.restricted }
            .filter { it.syncRole != SyncRole.NOT_IN_GROUP && it.syncRole != SyncRole.PAUSED }
            .filter { target ->
                when (mode) {
                    SyncBroadcastMode.MASTER_SLAVE -> source.syncRole == SyncRole.MASTER && target.syncRole == SyncRole.SLAVE
                    SyncBroadcastMode.ALL_BROADCAST -> true
                }
            }
            .map { it.deviceId }
            .toList()

        if (targets.isEmpty()) {
            return SyncDispatchResult(
                sourceId = sourceId,
                sourceRole = source.syncRole,
                mode = mode,
                outcome = SyncDispatchOutcome.LOCAL_ONLY,
                localExecuted = local,
                broadcastTargets = emptyList(),
                delivered = emptyList(),
                notice = null,
            )
        }

        val delivered = ArrayList<String>()
        for (targetId in targets) {
            if (execute(targetId, gesture)) delivered += targetId
        }
        return SyncDispatchResult(
            sourceId = sourceId,
            sourceRole = source.syncRole,
            mode = mode,
            outcome = if (delivered.isEmpty()) SyncDispatchOutcome.LOCAL_ONLY else SyncDispatchOutcome.LOCAL_AND_BROADCAST,
            localExecuted = local,
            broadcastTargets = targets,
            delivered = delivered,
            notice = null,
        )
    }

    private fun execute(deviceId: String, gesture: SyncGesture): Boolean {
        val session = sessions.session(deviceId) ?: return false
        val delivered = when (gesture) {
            is SyncGesture.Tap -> session.tap(gesture.x, gesture.y, gesture.atNs)
            is SyncGesture.Drag -> session.drag(gesture.points, gesture.atNs)
            is SyncGesture.LongPress -> session.longPress(gesture.x, gesture.y, gesture.atNs)
            is SyncGesture.Scroll -> session.scroll(gesture.dy, gesture.atNs)
            is SyncGesture.Global -> session.global(gesture.action, gesture.atNs)
        }
        return delivered && session.state == TerminalSessionState.ACTIVE
    }

    companion object {
        const val SLAVE_BLOCKED_MESSAGE = "当前标签为从控，主从模式下仅主控可操作；已阻止发送"
        const val PAUSED_LOCAL_ONLY_MESSAGE = "当前终端已暂停同步，仅在本机执行，不广播"
        const val NOT_IN_GROUP_LOCAL_ONLY_MESSAGE = "当前终端未加入同步组，仅在本机执行，不广播"
    }
}