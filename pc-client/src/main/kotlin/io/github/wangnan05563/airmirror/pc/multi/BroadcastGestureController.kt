package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import kotlin.math.hypot

/**
 * FR-24：一次归一化指针采样。x/y 位于 [0,1] 的内容矩形坐标（不含黑边/标题栏）；
 * logicalX/logicalY 为源瓦片内的逻辑像素坐标，仅用于 8px tap/drag 阈值判定。
 */
data class PointerSample(
    val x: Double,
    val y: Double,
    val logicalX: Double,
    val logicalY: Double,
    val atMs: Long,
) {
    companion object {
        /** 由瓦片内容矩形（draw 坐标）内的指针位置构造：归一化并保留逻辑像素。 */
        fun fromContentRect(
            px: Double,
            py: Double,
            rectX: Double,
            rectY: Double,
            rectWidth: Double,
            rectHeight: Double,
            atMs: Long,
        ): PointerSample {
            val w = rectWidth.coerceAtLeast(1.0)
            val h = rectHeight.coerceAtLeast(1.0)
            val nx = ((px - rectX) / w).coerceIn(0.0, 1.0)
            val ny = ((py - rectY) / h).coerceIn(0.0, 1.0)
            return PointerSample(nx, ny, nx * w, ny * h, atMs)
        }
    }
}

enum class BroadcastGesturePhase { DOWN, MOVE, UP, SCROLL, GLOBAL }

enum class BroadcastOutcome {
    ACCEPTED_BROADCAST,
    ACCEPTED_LOCAL_ONLY,
    BLOCKED_SLAVE,
    IGNORED_BUSY,
    NO_SOURCE,
}

/** 拖动中多屏实时指针镜像：源与目标瓦片均按归一化坐标显示同一点。 */
data class PointerMirrorState(
    val sourceId: String,
    val x: Double,
    val y: Double,
    val participants: List<String>,
    val active: Boolean,
)

data class BroadcastDispatchResult(
    val eventSeq: Long,
    val sourceId: String?,
    val sourceRole: SyncRole?,
    val mode: SyncBroadcastMode,
    val phase: BroadcastGesturePhase?,
    val outcome: BroadcastOutcome,
    val localExecuted: Boolean,
    val broadcastTargets: List<String>,
    val delivered: List<String>,
    val notice: String?,
    val gestureKind: String? = null,
    val singleMachine: Boolean = false,
    val pointerMirror: PointerMirrorState? = null,
    val path: List<Pair<Double, Double>> = emptyList(),
    val droppedMoves: Int = 0,
    /** 本次事件已成功写入各会话的最后一个 input seq，用于把 input_stats 与同一事件组关联（NFR-01/02）。 */
    val deliveredSeqs: Map<String, Long> = emptyMap(),
)

/**
 * 网格瓦片的手势广播协调器（FR-24 / FR-25 / FR-28）：
 * - tap：位移 <8px 且时长 <500ms；long：位移 <8px 且时长 ≥500ms；drag：位移 ≥8px，越过阈值即下发 DOWN 并实时 MOVE/UP；
 * - 坐标以源内容矩形归一化后分别下发给各目标会话；目标与源瓦片共享 [PointerMirrorState] 指针镜像；
 * - 主从模式仅主控可作事件源，从控操作被拦截并提示；全广播任意可用成员可作源，一次手势期间源锁定；
 * - 暂停/未入组终端仅本机单机执行不广播，日志记录 single；同步关闭仅本台反馈；
 * - 单设备发送队列上限 32 事件/300ms，溢出只丢弃中间 MOVE，绝不丢 DOWN/UP；取消/停止时 releaseAll。
 */
class BroadcastGestureController(
    private val pool: TerminalPoolModel,
    private val sessions: TerminalSessionManager,
    private val modeProvider: () -> SyncBroadcastMode = { pool.syncMode },
    private val eventLog: EventLogModel = sessions.eventLog,
    private val onNotice: (String) -> Unit = {},
) {
    private val lock = Any()
    private var eventSeq: Long = 0L
    private var active: ActiveGesture? = null
    private var mirror: PointerMirrorState? = null
    private val queues = HashMap<String, DeviceQueue>()

    /**
     * FR-27：确定性失效/暂停即时生效于进行中的手势：
     * - 源离开可广播状态（断线/权限失效/暂停/移除）→ 取消当前手势并向其余健康目标补 CANCEL；
     * - 目标失效 → 仅从当前手势目标快照剔除该台，其余终端继续完成当前手势；
     * - 主控手动切换只改角色，不取消手势，保持 FR-26 的原目标快照语义。
     */
    private val poolListener: (TerminalPoolEvent) -> Unit = { event ->
        when (event) {
            is TerminalPoolEvent.Updated -> handlePoolEntryChange()
            is TerminalPoolEvent.Removed -> handlePoolEntryChange()
            // FR-28：停止同步/自动关同步时，进行中的同步手势立即收口补 CANCEL，禁止再向目标发送。
            is TerminalPoolEvent.SyncEnabledChanged -> if (!event.enabled) cancelActive()
            // FR-21：批量任务开始即暂停手势广播，进行中的手势立即收口，之后所有手势拦截提示。
            is TerminalPoolEvent.BatchSyncLockChanged -> if (event.active) cancelActive()
            else -> Unit
        }
    }

    init {
        pool.addListener(poolListener)
    }

    fun dispose() {
        pool.removeListener(poolListener)
    }

    val isGestureActive: Boolean get() = synchronized(lock) { active != null }
    val activeSourceId: String? get() = synchronized(lock) { active?.sourceId }
    val activeMirror: PointerMirrorState? get() = synchronized(lock) { mirror }

    fun pointerDown(deviceId: String, sample: PointerSample): BroadcastDispatchResult = synchronized(lock) {
        val mode = modeProvider()
        if (pool.batchTaskActive) {
            return@synchronized ignoredBatch(deviceId, mode, BroadcastGesturePhase.DOWN)
        }
        if (active != null) {
            return@synchronized ignoredBusy(deviceId, mode, BroadcastGesturePhase.DOWN)
        }
        val source = pool.get(deviceId)
            ?: return@synchronized noSource(mode, BroadcastGesturePhase.DOWN)
        val syncOn = pool.syncEnabled
        if (syncOn && mode == SyncBroadcastMode.MASTER_SLAVE && source.syncRole == SyncRole.SLAVE) {
            val notice = MASTER_SLAVE_BLOCKED_MESSAGE
            onNotice(notice)
            eventLog.record("gesture_sync", "blocked_slave", 0, 0L)
            return@synchronized BroadcastDispatchResult(
                eventSeq = ++eventSeq,
                sourceId = deviceId,
                sourceRole = source.syncRole,
                mode = mode,
                phase = BroadcastGesturePhase.DOWN,
                outcome = BroadcastOutcome.BLOCKED_SLAVE,
                localExecuted = false,
                broadcastTargets = emptyList(),
                delivered = emptyList(),
                notice = notice,
            )
        }
        val singleMachine = syncOn && (source.syncRole == SyncRole.PAUSED || source.syncRole == SyncRole.NOT_IN_GROUP)
        val localOnly = !syncOn || source.security.restricted || source.syncRole == SyncRole.PAUSED ||
            source.syncRole == SyncRole.NOT_IN_GROUP || source.sessionState != TerminalSessionState.ACTIVE
        val localNotice = when {
            !syncOn || source.security.restricted -> null
            source.syncRole == SyncRole.PAUSED -> TabSyncController.PAUSED_LOCAL_ONLY_MESSAGE
            source.syncRole == SyncRole.NOT_IN_GROUP -> TabSyncController.NOT_IN_GROUP_LOCAL_ONLY_MESSAGE
            source.sessionState != TerminalSessionState.ACTIVE -> null
            else -> null
        }
        val targets = if (localOnly) emptyList() else broadcastTargets(source, mode)
        val gesture = ActiveGesture(
            seq = ++eventSeq,
            sourceId = deviceId,
            sourceRole = source.syncRole,
            mode = mode,
            syncOn = syncOn,
            localOnly = localOnly,
            singleMachine = singleMachine,
            notice = localNotice,
            targets = targets.toMutableList(),
            start = sample,
            last = sample,
            atNs = sample.atMs * 1_000_000L,
        )
        active = gesture
        mirror = PointerMirrorState(deviceId, sample.x, sample.y, listOf(deviceId) + targets, true)
        if (localNotice != null) onNotice(localNotice)
        BroadcastDispatchResult(
            eventSeq = gesture.seq,
            sourceId = deviceId,
            sourceRole = source.syncRole,
            mode = mode,
            phase = BroadcastGesturePhase.DOWN,
            outcome = if (targets.isEmpty()) BroadcastOutcome.ACCEPTED_LOCAL_ONLY else BroadcastOutcome.ACCEPTED_BROADCAST,
            localExecuted = false,
            broadcastTargets = targets,
            delivered = emptyList(),
            notice = localNotice,
            singleMachine = singleMachine,
            pointerMirror = mirror,
        )
    }

    fun pointerMove(deviceId: String, sample: PointerSample): BroadcastDispatchResult = synchronized(lock) {
        val mode = modeProvider()
        if (pool.batchTaskActive) {
            return@synchronized ignoredBatch(deviceId, mode, BroadcastGesturePhase.MOVE)
        }
        val gesture = active
        if (gesture == null) return@synchronized noSource(mode, BroadcastGesturePhase.MOVE)
        if (gesture.sourceId != deviceId) return@synchronized ignoredBusy(deviceId, mode, BroadcastGesturePhase.MOVE)
        gesture.last = sample
        if (!gesture.isDrag && displacement(gesture.start, sample) >= DRAG_THRESHOLD_PX) {
            gesture.isDrag = true
            gesture.path += gesture.start.x to gesture.start.y
            gesture.path += sample.x to sample.y
            emitStream(gesture, gesture.start, gesture.atNs, isBegin = true)
        } else if (gesture.isDrag) {
            appendAggregatedPoint(gesture, sample)
            emitStream(gesture, sample, sample.atMs * 1_000_000L, isMove = true)
        }
        mirror = PointerMirrorState(deviceId, sample.x, sample.y, listOf(deviceId) + gesture.targets, true)
        BroadcastDispatchResult(
            eventSeq = gesture.seq,
            sourceId = deviceId,
            sourceRole = gesture.sourceRole,
            mode = gesture.mode,
            phase = BroadcastGesturePhase.MOVE,
            outcome = if (gesture.targets.isEmpty()) BroadcastOutcome.ACCEPTED_LOCAL_ONLY else BroadcastOutcome.ACCEPTED_BROADCAST,
            localExecuted = gesture.sourceDelivered && gesture.isDrag,
            broadcastTargets = gesture.targets,
            delivered = gesture.delivered.toList(),
            notice = null,
            singleMachine = gesture.singleMachine,
            pointerMirror = mirror,
            droppedMoves = gesture.droppedMoves,
            deliveredSeqs = gesture.deliveredSeqs.toMap(),
        )
    }

    fun pointerUp(deviceId: String, sample: PointerSample): BroadcastDispatchResult = synchronized(lock) {
        val mode = modeProvider()
        if (pool.batchTaskActive) {
            return@synchronized ignoredBatch(deviceId, mode, BroadcastGesturePhase.UP)
        }
        val gesture = active
        if (gesture == null) return@synchronized noSource(mode, BroadcastGesturePhase.UP)
        if (gesture.sourceId != deviceId) return@synchronized ignoredBusy(deviceId, mode, BroadcastGesturePhase.UP)
        gesture.last = sample
        val endNs = sample.atMs * 1_000_000L
        val duration = (sample.atMs - gesture.start.atMs).coerceAtLeast(0L)
        val displacement = displacement(gesture.start, sample)

        // 抬手时若此前没有 MOVE 事件且总位移已越过阈值，仍按拖动补齐 DOWN→UP
        if (!gesture.isDrag && displacement >= DRAG_THRESHOLD_PX) {
            gesture.isDrag = true
            gesture.path += gesture.start.x to gesture.start.y
            emitStream(gesture, gesture.start, gesture.atNs, isBegin = true)
        }

        val kind: String
        if (gesture.isDrag) {
            appendAggregatedPoint(gesture, sample)
            val endPoint = sample.x to sample.y
            if (gesture.path.lastOrNull() != endPoint) gesture.path += endPoint
            if (gesture.path.size > MAX_DRAG_POINTS) {
                val capped = ArrayList<Pair<Double, Double>>()
                capped += gesture.start.x to gesture.start.y
                capped += gesture.path.takeLast(MAX_DRAG_POINTS - 1)
                gesture.path.clear()
                gesture.path.addAll(capped)
            }
            emitStream(gesture, sample, endNs, isEnd = true)
            kind = "drag"
        } else if (duration >= LONG_PRESS_MS) {
            gesture.kind = "long"
            executeWhole(gesture, sample, isTap = false, isLong = true, atNs = endNs)
            kind = "long"
        } else {
            gesture.kind = "tap"
            executeWhole(gesture, sample, isTap = true, isLong = false, atNs = endNs)
            kind = "tap"
        }

        val delivered = gesture.delivered.toList()
        val localOk = gesture.sourceDelivered
        val outcome = when {
            gesture.targets.isNotEmpty() && delivered.any { it != gesture.sourceId } -> BroadcastOutcome.ACCEPTED_BROADCAST
            else -> BroadcastOutcome.ACCEPTED_LOCAL_ONLY
        }
        val result = BroadcastDispatchResult(
            eventSeq = gesture.seq,
            sourceId = deviceId,
            sourceRole = gesture.sourceRole,
            mode = gesture.mode,
            phase = BroadcastGesturePhase.UP,
            outcome = outcome,
            localExecuted = localOk,
            broadcastTargets = gesture.targets,
            delivered = delivered,
            notice = null,
            gestureKind = kind,
            singleMachine = gesture.singleMachine,
            pointerMirror = null,
            path = gesture.path.toList(),
            droppedMoves = gesture.droppedMoves,
            deliveredSeqs = gesture.deliveredSeqs.toMap(),
        )
        recordGestureLog(gesture, kind, outcome, duration)
        finish(gesture)
        result
    }

    /** 滚轮：屏幕中央纵向滑动；全广播手势进行中忽略并提示「同步操作进行中」。 */
    fun scroll(deviceId: String, dy: Int, atMs: Long = System.currentTimeMillis()): BroadcastDispatchResult =
        synchronized(lock) { dispatchDiscrete(deviceId, BroadcastGesturePhase.SCROLL, "scroll", atMs) { session, atNs -> session.scroll(dy, atNs) } }

    /** 导航键 Back/Home/Recents：源与规则同手势。 */
    fun global(
        deviceId: String,
        action: ControlPacketCodec.InputAction,
        atMs: Long = System.currentTimeMillis(),
    ): BroadcastDispatchResult = synchronized(lock) {
        dispatchDiscrete(deviceId, BroadcastGesturePhase.GLOBAL, "global", atMs) { session, atNs -> session.global(action, atNs) }
    }

    /** 布局切换/停止/失焦：对进行中的拖动补齐 CANCEL，清空指针镜像，绝不悬挂 DOWN。 */
    fun cancelActive(): Boolean = synchronized(lock) {
        val gesture = active ?: return@synchronized false
        if (gesture.isDrag) {
            val sample = gesture.last
            for (id in listOf(gesture.sourceId) + gesture.targets) {
                val session = sessions.session(id) ?: continue
                val ok = runCatching { session.dragCancel(sample.x, sample.y, sample.atMs * 1_000_000L) }.getOrDefault(false)
                if (ok) gesture.delivered += id
                if (id == gesture.sourceId) gesture.sourceDelivered = ok
            }
        }
        recordGestureLog(gesture, gesture.kind ?: "cancel", BroadcastOutcome.ACCEPTED_LOCAL_ONLY, 0L)
        finish(gesture)
        true
    }

    private fun handlePoolEntryChange() {
        var cancelSource = false
        synchronized(lock) {
            val gesture = active ?: return
            val source = pool.get(gesture.sourceId)
            if (source == null || !source.canBroadcastForGesture()) {
                cancelSource = true
                return@synchronized
            }
            if (gesture.targets.isNotEmpty()) {
                gesture.targets.removeAll { id -> pool.get(id)?.canBroadcastForGesture() != true }
                mirror = mirror?.let { current ->
                    val participants = current.participants.filter { it == gesture.sourceId || it in gesture.targets }
                    current.copy(participants = participants)
                }
            }
        }
        if (cancelSource) cancelActive()
    }

    private fun TerminalEntry.canBroadcastForGesture(): Boolean {
        if (sessionState != TerminalSessionState.ACTIVE || security.restricted) return false
        if (syncRole == SyncRole.PAUSED) return false
        if (pool.syncEnabled && syncRole == SyncRole.NOT_IN_GROUP) return false
        return true
    }

    private fun dispatchDiscrete(
        deviceId: String,
        phase: BroadcastGesturePhase,
        kind: String,
        atMs: Long,
        action: (TerminalSession, Long) -> Boolean,
    ): BroadcastDispatchResult {
        val mode = modeProvider()
        if (pool.batchTaskActive) return ignoredBatch(deviceId, mode, phase)
        if (active != null) return ignoredBusy(deviceId, mode, phase)
        val source = pool.get(deviceId) ?: return noSource(mode, phase)
        if (pool.syncEnabled && mode == SyncBroadcastMode.MASTER_SLAVE && source.syncRole == SyncRole.SLAVE) {
            val notice = MASTER_SLAVE_BLOCKED_MESSAGE
            onNotice(notice)
            eventLog.record("gesture_sync", "blocked_slave", 0, 0L)
            return BroadcastDispatchResult(
                eventSeq = ++eventSeq,
                sourceId = deviceId,
                sourceRole = source.syncRole,
                mode = mode,
                phase = phase,
                outcome = BroadcastOutcome.BLOCKED_SLAVE,
                localExecuted = false,
                broadcastTargets = emptyList(),
                delivered = emptyList(),
                notice = notice,
            )
        }
        val syncOn = pool.syncEnabled
        val singleMachine = syncOn && (source.syncRole == SyncRole.PAUSED || source.syncRole == SyncRole.NOT_IN_GROUP)
        val localOnly = !syncOn || source.security.restricted || source.syncRole == SyncRole.PAUSED ||
            source.syncRole == SyncRole.NOT_IN_GROUP || source.sessionState != TerminalSessionState.ACTIVE
        val notice = when {
            !syncOn || source.security.restricted -> null
            source.syncRole == SyncRole.PAUSED -> TabSyncController.PAUSED_LOCAL_ONLY_MESSAGE
            source.syncRole == SyncRole.NOT_IN_GROUP -> TabSyncController.NOT_IN_GROUP_LOCAL_ONLY_MESSAGE
            else -> null
        }
        val targets = if (localOnly) emptyList() else broadcastTargets(source, mode)
        val atNs = atMs * 1_000_000L
        val gesture = ActiveGesture(
            seq = ++eventSeq,
            sourceId = deviceId,
            sourceRole = source.syncRole,
            mode = mode,
            syncOn = syncOn,
            localOnly = localOnly,
            singleMachine = singleMachine,
            notice = notice,
            targets = targets.toMutableList(),
            start = PointerSample(0.5, 0.5, 0.0, 0.0, atMs),
            last = PointerSample(0.5, 0.5, 0.0, 0.0, atMs),
            atNs = atNs,
        )
        gesture.kind = kind
        sessions.session(deviceId)?.let { session ->
            val ok = runCatching { action(session, atNs) }.getOrDefault(false)
            gesture.sourceDelivered = ok && session.state == TerminalSessionState.ACTIVE
            if (gesture.sourceDelivered) recordDeliveredSeq(gesture, deviceId, session)
        }
        if (gesture.sourceDelivered) gesture.delivered += deviceId
        for (targetId in targets) {
            val session = sessions.session(targetId) ?: continue
            val ok = runCatching { action(session, atNs) }.getOrDefault(false)
            if (ok && session.state == TerminalSessionState.ACTIVE) {
                gesture.delivered += targetId
                recordDeliveredSeq(gesture, targetId, session)
            }
        }
        if (notice != null) onNotice(notice)
        val delivered = gesture.delivered.toList()
        val outcome = when {
            targets.isNotEmpty() && delivered.any { it != deviceId } -> BroadcastOutcome.ACCEPTED_BROADCAST
            else -> BroadcastOutcome.ACCEPTED_LOCAL_ONLY
        }
        recordGestureLog(gesture, kind, outcome, 0L)
        active = null
        mirror = null
        return BroadcastDispatchResult(
            eventSeq = gesture.seq,
            sourceId = deviceId,
            sourceRole = source.syncRole,
            mode = mode,
            phase = phase,
            outcome = outcome,
            localExecuted = gesture.sourceDelivered,
            broadcastTargets = targets,
            delivered = delivered,
            notice = notice,
            gestureKind = kind,
            singleMachine = singleMachine,
            deliveredSeqs = gesture.deliveredSeqs.toMap(),
        )
    }

    private fun executeWhole(gesture: ActiveGesture, sample: PointerSample, isTap: Boolean, isLong: Boolean, atNs: Long) {
        val x = sample.x
        val y = sample.y
        val localSession = sessions.session(gesture.sourceId)
        val localOk = runCatching {
            localSession != null && when {
                isTap -> localSession.tap(x, y, atNs)
                isLong -> localSession.longPress(x, y, atNs)
                else -> false
            }
        }.getOrDefault(false)
        gesture.sourceDelivered = localOk && localSession?.state == TerminalSessionState.ACTIVE
        if (gesture.sourceDelivered) {
            gesture.delivered += gesture.sourceId
            localSession?.let { recordDeliveredSeq(gesture, gesture.sourceId, it) }
        }
        for (targetId in gesture.targets) {
            val session = sessions.session(targetId) ?: continue
            val ok = runCatching {
                when {
                    isTap -> session.tap(x, y, atNs)
                    isLong -> session.longPress(x, y, atNs)
                    else -> false
                }
            }.getOrDefault(false)
            if (ok && session.state == TerminalSessionState.ACTIVE) {
                gesture.delivered += targetId
                recordDeliveredSeq(gesture, targetId, session)
            }
        }
    }

    private fun recordDeliveredSeq(gesture: ActiveGesture, deviceId: String, session: TerminalSession) {
        val seq = session.currentInputSeq()
        if (seq > 0L) gesture.deliveredSeqs[deviceId] = seq
    }

    private fun emitStream(
        gesture: ActiveGesture,
        sample: PointerSample,
        atNs: Long,
        isBegin: Boolean = false,
        isMove: Boolean = false,
        isEnd: Boolean = false,
    ) {
        val x = sample.x
        val y = sample.y
        val localOk = runCatching {
            val session = sessions.session(gesture.sourceId) ?: return@runCatching false
            val ok = when {
                isBegin -> session.dragBegin(x, y, atNs)
                isMove -> allowMove(gesture.sourceId, sample.atMs) && session.dragMove(x, y, atNs)
                isEnd -> session.dragEnd(x, y, atNs)
                else -> false
            }
            if (ok) recordSent(gesture.sourceId, sample.atMs)
            ok
        }.getOrDefault(false)
        if (localOk) {
            gesture.sourceDelivered = true
            gesture.delivered += gesture.sourceId
            sessions.session(gesture.sourceId)?.let { recordDeliveredSeq(gesture, gesture.sourceId, it) }
        }
        for (targetId in gesture.targets) {
            if (isMove && !allowMove(targetId, sample.atMs)) {
                gesture.droppedMoves++
                continue
            }
            val ok = runCatching {
                val session = sessions.session(targetId) ?: return@runCatching false
                val sent = when {
                    isBegin -> session.dragBegin(x, y, atNs)
                    isMove -> session.dragMove(x, y, atNs)
                    isEnd -> session.dragEnd(x, y, atNs)
                    else -> false
                }
                if (sent) recordSent(targetId, sample.atMs)
                sent
            }.getOrDefault(false)
            if (ok) {
                gesture.delivered += targetId
                sessions.session(targetId)?.let { recordDeliveredSeq(gesture, targetId, it) }
            }
        }
    }

    private fun allowMove(deviceId: String, atMs: Long): Boolean {
        val q = queues.getOrPut(deviceId) { DeviceQueue() }
        val cutoff = atMs - RATE_WINDOW_MS
        while (q.timestamps.isNotEmpty() && q.timestamps.first() < cutoff) q.timestamps.removeFirst()
        // DOWN/UP/整手势不受限；MOVE 超出单设备 32 事件/300ms 时丢弃中间 MOVE
        return q.timestamps.size < MAX_EVENTS_PER_WINDOW
    }

    private fun recordSent(deviceId: String, atMs: Long) {
        val q = queues.getOrPut(deviceId) { DeviceQueue() }
        val cutoff = atMs - RATE_WINDOW_MS
        while (q.timestamps.isNotEmpty() && q.timestamps.first() < cutoff) q.timestamps.removeFirst()
        q.timestamps.addLast(atMs)
    }

    private fun broadcastTargets(source: TerminalEntry, mode: SyncBroadcastMode): List<String> =
        pool.syncMembers()
            .asSequence()
            .filter { it.deviceId != source.deviceId }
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

    private fun appendAggregatedPoint(gesture: ActiveGesture, sample: PointerSample) {
        // 起点 + 最多 8 个中间聚合点 + 终点 = ≤10 点
        val point = sample.x to sample.y
        if (gesture.path.isEmpty()) gesture.path += gesture.start.x to gesture.start.y
        if (gesture.path.size < MAX_DRAG_POINTS - 1) {
            if (gesture.path.last() != point) gesture.path += point
        } else {
            gesture.path[gesture.path.lastIndex] = point
        }
    }

    private fun displacement(a: PointerSample, b: PointerSample): Double =
        hypot(b.logicalX - a.logicalX, b.logicalY - a.logicalY)

    private fun recordGestureLog(gesture: ActiveGesture, kind: String, outcome: BroadcastOutcome, durationMs: Long) {
        val single = gesture.singleMachine || (gesture.syncOn && gesture.localOnly)
        val eventType = when {
            single -> EVENT_SINGLE
            !gesture.syncOn -> EVENT_LOCAL
            else -> EVENT_SYNC
        }
        val result = when {
            single -> if (gesture.sourceRole == SyncRole.PAUSED) "paused" else "not_in_group"
            !gesture.syncOn -> "sync_off"
            outcome == BroadcastOutcome.ACCEPTED_BROADCAST -> "ok"
            else -> "local_only"
        }
        val count = if (gesture.targets.isEmpty()) 1 else 1 + gesture.targets.size
        eventLog.record(eventType, result, count, durationMs)
    }

    private fun finish(gesture: ActiveGesture) {
        active = null
        mirror = null
    }

    private fun ignoredBatch(deviceId: String, mode: SyncBroadcastMode, phase: BroadcastGesturePhase): BroadcastDispatchResult {
        val notice = BatchSyncMessages.GESTURE_BLOCKED
        onNotice(notice)
        return BroadcastDispatchResult(
            eventSeq = ++eventSeq,
            sourceId = deviceId,
            sourceRole = pool.get(deviceId)?.syncRole,
            mode = mode,
            phase = phase,
            outcome = BroadcastOutcome.IGNORED_BUSY,
            localExecuted = false,
            broadcastTargets = emptyList(),
            delivered = emptyList(),
            notice = notice,
        )
    }

    private fun ignoredBusy(deviceId: String, mode: SyncBroadcastMode, phase: BroadcastGesturePhase): BroadcastDispatchResult {
        val notice = BUSY_MESSAGE
        onNotice(notice)
        return BroadcastDispatchResult(
            eventSeq = ++eventSeq,
            sourceId = deviceId,
            sourceRole = pool.get(deviceId)?.syncRole,
            mode = mode,
            phase = phase,
            outcome = BroadcastOutcome.IGNORED_BUSY,
            localExecuted = false,
            broadcastTargets = emptyList(),
            delivered = emptyList(),
            notice = notice,
        )
    }

    private fun noSource(mode: SyncBroadcastMode, phase: BroadcastGesturePhase): BroadcastDispatchResult =
        BroadcastDispatchResult(
            eventSeq = ++eventSeq,
            sourceId = null,
            sourceRole = null,
            mode = mode,
            phase = phase,
            outcome = BroadcastOutcome.NO_SOURCE,
            localExecuted = false,
            broadcastTargets = emptyList(),
            delivered = emptyList(),
            notice = null,
        )

    private class ActiveGesture(
        val seq: Long,
        val sourceId: String,
        val sourceRole: SyncRole,
        val mode: SyncBroadcastMode,
        val syncOn: Boolean,
        val localOnly: Boolean,
        val singleMachine: Boolean,
        val notice: String?,
        val targets: MutableList<String>,
        val start: PointerSample,
        var last: PointerSample,
        val atNs: Long,
    ) {
        val path = ArrayList<Pair<Double, Double>>()
        val delivered = LinkedHashSet<String>()
        val deliveredSeqs = LinkedHashMap<String, Long>()
        var isDrag: Boolean = false
        var sourceDelivered: Boolean = false
        var kind: String? = null
        var droppedMoves: Int = 0
    }

    private class DeviceQueue {
        val timestamps = ArrayDeque<Long>()
    }

    companion object {
        const val DRAG_THRESHOLD_PX = 8.0
        const val LONG_PRESS_MS = 500L
        const val MAX_DRAG_POINTS = 10
        const val MAX_EVENTS_PER_WINDOW = 32
        const val RATE_WINDOW_MS = 300L
        const val BUSY_MESSAGE = "同步操作进行中"
        const val MASTER_SLAVE_BLOCKED_MESSAGE = "主从模式请在主控终端上操作，或切换为全广播模式"
        const val EVENT_SYNC = "gesture_sync"
        const val EVENT_SINGLE = "gesture_single"
        const val EVENT_LOCAL = "gesture_local"
    }
}