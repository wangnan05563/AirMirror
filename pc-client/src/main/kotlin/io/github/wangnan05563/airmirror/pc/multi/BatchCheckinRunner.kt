package io.github.wangnan05563.airmirror.pc.multi

/** FR-18/FR-19：批量签到中单台终端的状态（成功文案固定为「已执行（注入成功）」，不等同业务签到结果）。 */
enum class BatchItemStatus(val label: String) {
    WAITING("等待中"),
    RUNNING("执行中"),
    SUCCESS("已执行（注入成功）"),
    FAILED("失败"),
    TIMEOUT("超时"),
    UNAUTHORIZED("未授权"),
    CANCELLED("已取消"),
}

/** FR-18/FR-19：一台终端的批量签到快照（供进度视图与结果汇总复用）。 */
data class BatchCheckinItem(
    val deviceId: String,
    val displayName: String,
    val totalSteps: Int,
    val status: BatchItemStatus = BatchItemStatus.WAITING,
    val currentStep: Int = 0,
    val failedStep: Int? = null,
    val errorCode: String? = null,
    val message: String? = null,
) {
    val progressText: String
        get() = when (status) {
            BatchItemStatus.WAITING -> "等待中"
            BatchItemStatus.RUNNING -> "执行中 $currentStep/$totalSteps 步"
            BatchItemStatus.SUCCESS -> "已执行（注入成功）"
            BatchItemStatus.FAILED ->
                if (message.isNullOrBlank()) "失败：${errorCode ?: "unknown"}" else "失败：$message"
            BatchItemStatus.TIMEOUT ->
                if (message.isNullOrBlank()) "超时：${errorCode ?: "timeout"}" else "超时：$message"
            BatchItemStatus.UNAUTHORIZED ->
                if (message.isNullOrBlank()) "未授权" else "未授权：$message"
            BatchItemStatus.CANCELLED ->
                if (message.isNullOrBlank()) "已取消" else "已取消：$message"
        }
}

data class BatchCheckinSnapshot(
    val running: Boolean,
    val items: List<BatchCheckinItem>,
    val startedAtMs: Long,
    val finishedAtMs: Long?,
    val cancelRequested: Boolean = false,
)

/**
 * FR-18 / FR-19 内置签到动作序列执行器（MVP，纯状态机 + 外部时钟驱动）。
 *
 * - 仅回放 [BatchCheckinBuiltIn.STEPS] 的固定 P2A 点击手势（打开签到页 → 点击签到，间隔 500ms）；
 * - 逐台顺序执行；每步发送后等待该步全部 input seq 的 `input_stats`，全部 `injected>0` 才算该步成功；
 * - 成功口径为协议层注入成功（条目文案「已执行（注入成功）」），不做截图/OCR，也不代表业务页面完成签到；
 * - 单步等待超过 [stepTimeoutMs] 未集齐有效统计记 `timeout`；`injected<=0` 记 `injection_failed`；
 *   执行前失去 ACTIVE 授权/会话不可用记 `unauthorized` / `offline` 并跳过该台，不影响其余终端。
 *
 * 调用方（Swing Timer 或测试假时钟）周期性调用 [tick] 推进状态机；本类不自行创建线程。
 */
class BatchCheckinRunner(
    private val pool: TerminalPoolModel,
    private val sessionManager: TerminalSessionManager,
    private val sequence: List<CheckinStepSummary> = BatchCheckinBuiltIn.STEPS,
    private val stepIntervalMs: Long = BatchCheckinBuiltIn.STEP_INTERVAL_MS,
    private val stepTimeoutMs: Long = DEFAULT_STEP_TIMEOUT_MS,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val onUpdate: (BatchCheckinSnapshot) -> Unit = {},
    private val onFinished: (BatchCheckinSnapshot) -> Unit = {},
) {
    private data class Failure(
        val status: BatchItemStatus,
        val code: String,
        val message: String,
    )

    private val lock = Any()
    private var running: Boolean = false
    private var items: List<BatchCheckinItem> = emptyList()
    private var currentDeviceId: String? = null
    /** 最近一次已发送步骤的 0-based 下标；-1 表示当前终端尚未发送任何步骤。 */
    private var stepIndex: Int = -1
    private var awaitingStats: Boolean = false
    private var pendingSeqs: List<Long> = emptyList()
    private var stepSentAtMs: Long = 0L
    private var nextStepAtMs: Long? = null
    private var startedAtMs: Long = 0L
    private var finishedAtMs: Long? = null
    private var cancelRequested: Boolean = false

    val isRunning: Boolean get() = synchronized(lock) { running }

    fun snapshot(): BatchCheckinSnapshot = synchronized(lock) { snapshotLocked() }

    /**
     * 开始一轮批量签到。空目标或已有任务执行中返回 false；目标按传入顺序去重并初始化为「等待中」。
     */
    fun start(targetIds: List<String>, atMs: Long = nowMs()): Boolean {
        val targets = targetIds.distinct()
        if (targets.isEmpty() || sequence.isEmpty()) return false
        synchronized(lock) {
            if (running) return false
            val initial = targets.map { id ->
                BatchCheckinItem(
                    deviceId = id,
                    displayName = pool.get(id)?.displayName ?: id,
                    totalSteps = sequence.size,
                )
            }
            items = initial
            running = true
            currentDeviceId = null
            stepIndex = -1
            awaitingStats = false
            pendingSeqs = emptyList()
            stepSentAtMs = 0L
            nextStepAtMs = null
            startedAtMs = atMs
            finishedAtMs = null
            cancelRequested = false
            for (item in initial) pool.setBatchState(item.deviceId, BatchTaskState.Waiting)
            emitLocked()
        }
        drive(atMs)
        return true
    }

    /** 推进状态机：发送到期步骤、核对 input_stats、处理超时/注入失败并切换到下一台。 */
    fun tick(atMs: Long = nowMs()) {
        if (!synchronized(lock) { running }) return
        drive(atMs)
    }

    /**
     * FR-19「取消剩余」：未开始终端立即标已取消；等待步骤间隔的当前终端立即标已取消；
     * 当前步骤已下发且等待 input_stats 时，等该步骤收口（成功/失败/超时）后标已取消，不重发后续步骤。
     * 任务未运行或已请求过取消时返回 false。
     */
    fun cancelRemaining(atMs: Long = nowMs()): Boolean {
        synchronized(lock) {
            if (!running || cancelRequested) return false
            cancelRequested = true
            val waitingIds = items.filter { it.status == BatchItemStatus.WAITING }.map { it.deviceId }
            if (waitingIds.isNotEmpty()) {
                items = items.map { item ->
                    if (item.status == BatchItemStatus.WAITING) {
                        item.copy(
                            status = BatchItemStatus.CANCELLED,
                            errorCode = ERROR_CANCELLED,
                            message = CANCEL_REASON,
                        )
                    } else {
                        item
                    }
                }
                for (waitingId in waitingIds) pool.setBatchState(waitingId, BatchTaskState.Cancelled)
            }
            val id = currentDeviceId
            if (id != null && !awaitingStats) {
                // 当前没有在途步骤（尚未发第一步或已在步骤间隔内）：立即收口为已取消。
                val current = items.firstOrNull { it.deviceId == id }
                finishItem(
                    id,
                    BatchItemStatus.CANCELLED,
                    currentStep = current?.currentStep ?: 0,
                    errorCode = ERROR_CANCELLED,
                    message = CANCEL_REASON,
                )
            }
            emitLocked()
        }
        drive(atMs)
        return true
    }

    private fun drive(atMs: Long) {
        synchronized(lock) {
            while (running) {
                val id = currentDeviceId
                if (id == null) {
                    val next = items.firstOrNull { it.status == BatchItemStatus.WAITING }
                    if (next == null) {
                        running = false
                        finishedAtMs = atMs
                        emitLocked()
                        onFinished(snapshotLocked())
                        return
                    }
                    currentDeviceId = next.deviceId
                    stepIndex = -1
                    awaitingStats = false
                    pendingSeqs = emptyList()
                    stepSentAtMs = 0L
                    nextStepAtMs = null
                    updateItem(next.deviceId) {
                        it.copy(
                            status = BatchItemStatus.RUNNING,
                            currentStep = 0,
                            failedStep = null,
                            errorCode = null,
                            message = null,
                        )
                    }
                    pool.setBatchState(next.deviceId, BatchTaskState.Running(0, sequence.size))
                    emitLocked()
                    continue
                }

                if (awaitingStats) {
                    val stats = pendingSeqs.map { seq -> sessionManager.session(id)?.inputStat(seq) }
                    val rejected = stats.firstOrNull { it != null && it.injected <= 0L }
                    if (rejected != null) {
                        val stepNo = stepIndex + 1
                        if (cancelRequested) {
                            finishItem(
                                id,
                                BatchItemStatus.CANCELLED,
                                currentStep = stepNo,
                                errorCode = ERROR_CANCELLED,
                                message = "$CANCEL_REASON（当前步骤已结束）",
                            )
                        } else {
                            finishItem(
                                id,
                                BatchItemStatus.FAILED,
                                currentStep = stepNo,
                                failedStep = stepNo,
                                errorCode = ERROR_INJECTION_FAILED,
                                message = "步骤 $stepNo 注入失败（$ERROR_INJECTION_FAILED，seq=${rejected.seq} injected=${rejected.injected}）",
                            )
                        }
                        continue
                    }
                    if (stats.all { it != null && it.injected > 0L }) {
                        if (cancelRequested) {
                            finishItem(
                                id,
                                BatchItemStatus.CANCELLED,
                                currentStep = stepIndex + 1,
                                errorCode = ERROR_CANCELLED,
                                message = "$CANCEL_REASON（已完成当前步骤）",
                            )
                            continue
                        }
                        if (stepIndex >= sequence.lastIndex) {
                            finishItem(
                                id,
                                BatchItemStatus.SUCCESS,
                                currentStep = sequence.size,
                            )
                            continue
                        }
                        // 当前步骤已确认注入成功；间隔 stepIntervalMs 后发送下一步。
                        awaitingStats = false
                        pendingSeqs = emptyList()
                        nextStepAtMs = atMs + stepIntervalMs
                        emitLocked()
                        return
                    }
                    // 等待统计期间会话掉线/授权失效：不空等超时，立即落未授权/不可用并跳过该台。
                    val lost = eligibilityFailure(id)
                    if (lost != null) {
                        val stepNo = stepIndex + 1
                        if (cancelRequested) {
                            finishItem(
                                id,
                                BatchItemStatus.CANCELLED,
                                currentStep = stepNo,
                                errorCode = ERROR_CANCELLED,
                                message = "$CANCEL_REASON（当前步骤已中止）",
                            )
                        } else {
                            finishItem(
                                id,
                                lost.status,
                                currentStep = stepNo,
                                failedStep = stepNo,
                                errorCode = lost.code,
                                message = lost.message,
                            )
                        }
                        continue
                    }
                    if (atMs - stepSentAtMs >= stepTimeoutMs) {
                        val stepNo = stepIndex + 1
                        if (cancelRequested) {
                            finishItem(
                                id,
                                BatchItemStatus.CANCELLED,
                                currentStep = stepNo,
                                errorCode = ERROR_CANCELLED,
                                message = "$CANCEL_REASON（当前步骤超时结束）",
                            )
                        } else {
                            finishItem(
                                id,
                                BatchItemStatus.TIMEOUT,
                                currentStep = stepNo,
                                failedStep = stepNo,
                                errorCode = ERROR_TIMEOUT,
                                message = "步骤 $stepNo 超时（$ERROR_TIMEOUT，未收到有效 input_stats）",
                            )
                        }
                        continue
                    }
                    return
                }

                if (cancelRequested) {
                    val current = items.firstOrNull { it.deviceId == id }
                    finishItem(
                        id,
                        BatchItemStatus.CANCELLED,
                        currentStep = current?.currentStep ?: 0,
                        errorCode = ERROR_CANCELLED,
                        message = CANCEL_REASON,
                    )
                    continue
                }

                val scheduledAt = nextStepAtMs
                if (scheduledAt != null && atMs < scheduledAt) return

                val unavailable = eligibilityFailure(id)
                if (unavailable != null) {
                    finishItem(
                        id,
                        unavailable.status,
                        currentStep = (stepIndex + 1).coerceAtLeast(0),
                        failedStep = if (stepIndex >= 0) stepIndex + 1 else null,
                        errorCode = unavailable.code,
                        message = unavailable.message,
                    )
                    continue
                }
                val session = sessionManager.session(id)
                if (session == null) {
                    finishItem(
                        id,
                        BatchItemStatus.FAILED,
                        currentStep = (stepIndex + 1).coerceAtLeast(0),
                        failedStep = if (stepIndex >= 0) stepIndex + 1 else null,
                        errorCode = ERROR_OFFLINE,
                        message = "终端会话不存在",
                    )
                    continue
                }
                val nextStepIndex = stepIndex + 1
                val step = sequence[nextStepIndex]
                val gesture = step.gesture
                if (gesture !is CheckinGesture.Tap) {
                    finishItem(
                        id,
                        BatchItemStatus.FAILED,
                        currentStep = nextStepIndex + 1,
                        failedStep = nextStepIndex + 1,
                        errorCode = ERROR_UNSUPPORTED_GESTURE,
                        message = "步骤 ${nextStepIndex + 1} 手势不受支持",
                    )
                    continue
                }
                val seqBefore = session.currentInputSeq()
                val sent = session.tap(gesture.x, gesture.y, atMs * 1_000_000L)
                if (!sent) {
                    val afterFailure = eligibilityFailure(id)
                    if (afterFailure != null) {
                        finishItem(
                            id,
                            afterFailure.status,
                            currentStep = nextStepIndex + 1,
                            failedStep = nextStepIndex + 1,
                            errorCode = afterFailure.code,
                            message = afterFailure.message,
                        )
                    } else {
                        finishItem(
                            id,
                            BatchItemStatus.FAILED,
                            currentStep = nextStepIndex + 1,
                            failedStep = nextStepIndex + 1,
                            errorCode = ERROR_SEND_FAILED,
                            message = "步骤 ${nextStepIndex + 1} 指令发送失败",
                        )
                    }
                    continue
                }
                val seqAfter = session.currentInputSeq()
                if (seqAfter <= seqBefore) {
                    finishItem(
                        id,
                        BatchItemStatus.FAILED,
                        currentStep = nextStepIndex + 1,
                        failedStep = nextStepIndex + 1,
                        errorCode = ERROR_SEND_FAILED,
                        message = "步骤 ${nextStepIndex + 1} 未产生 input seq",
                    )
                    continue
                }
                stepIndex = nextStepIndex
                awaitingStats = true
                pendingSeqs = (seqBefore + 1..seqAfter).toList()
                stepSentAtMs = atMs
                nextStepAtMs = null
                updateItem(id) {
                    it.copy(
                        status = BatchItemStatus.RUNNING,
                        currentStep = nextStepIndex + 1,
                        failedStep = null,
                        errorCode = null,
                        message = null,
                    )
                }
                pool.setBatchState(id, BatchTaskState.Running(nextStepIndex + 1, sequence.size))
                emitLocked()
                // 若传输层同步回传了 input_stats，循环会立即进入统计校验；否则等下一次 tick。
            }
        }
    }

    private fun eligibilityFailure(id: String): Failure? {
        val entry = pool.get(id)
            ?: return Failure(BatchItemStatus.FAILED, ERROR_OFFLINE, "终端不在设备池")
        entry.security.denialReason()?.let { reason ->
            return Failure(BatchItemStatus.UNAUTHORIZED, ERROR_UNAUTHORIZED, reason)
        }
        val session = sessionManager.session(id)
        val sessionState = session?.state ?: entry.sessionState
        if (entry.sessionState != TerminalSessionState.ACTIVE || sessionState != TerminalSessionState.ACTIVE) {
            return when (sessionState) {
                TerminalSessionState.OFFLINE, TerminalSessionState.DISCONNECTED ->
                    Failure(BatchItemStatus.FAILED, ERROR_OFFLINE, "终端离线或会话不可用（${sessionState.label}）")
                else -> Failure(
                    BatchItemStatus.UNAUTHORIZED,
                    ERROR_UNAUTHORIZED,
                    "终端未授权或已失去控制权限（${sessionState.label}）",
                )
            }
        }
        if (session == null) {
            return Failure(BatchItemStatus.FAILED, ERROR_OFFLINE, "终端会话不存在")
        }
        return null
    }

    private fun finishItem(
        id: String,
        status: BatchItemStatus,
        currentStep: Int,
        failedStep: Int? = null,
        errorCode: String? = null,
        message: String? = null,
    ) {
        updateItem(id) {
            it.copy(
                status = status,
                currentStep = currentStep,
                failedStep = failedStep,
                errorCode = errorCode,
                message = message,
            )
        }
        val poolState = when (status) {
            BatchItemStatus.SUCCESS -> BatchTaskState.Success
            BatchItemStatus.FAILED, BatchItemStatus.TIMEOUT ->
                BatchTaskState.Failed(errorCode ?: status.name.lowercase())
            BatchItemStatus.UNAUTHORIZED -> BatchTaskState.Unauthorized
            BatchItemStatus.CANCELLED -> BatchTaskState.Cancelled
            BatchItemStatus.WAITING, BatchItemStatus.RUNNING -> BatchTaskState.Running(currentStep, sequence.size)
        }
        pool.setBatchState(id, poolState)
        currentDeviceId = null
        stepIndex = -1
        awaitingStats = false
        pendingSeqs = emptyList()
        nextStepAtMs = null
        emitLocked()
    }

    private fun updateItem(id: String, transform: (BatchCheckinItem) -> BatchCheckinItem) {
        items = items.map { if (it.deviceId == id) transform(it) else it }
    }

    private fun snapshotLocked(): BatchCheckinSnapshot =
        BatchCheckinSnapshot(
            running = running,
            items = items,
            startedAtMs = startedAtMs,
            finishedAtMs = finishedAtMs,
            cancelRequested = cancelRequested,
        )

    private fun emitLocked() {
        onUpdate(snapshotLocked())
    }

    companion object {
        const val DEFAULT_STEP_TIMEOUT_MS: Long = 3_000L
        const val ERROR_INJECTION_FAILED: String = "injection_failed"
        const val ERROR_TIMEOUT: String = "timeout"
        const val ERROR_UNAUTHORIZED: String = "unauthorized"
        const val ERROR_OFFLINE: String = "offline"
        const val ERROR_SEND_FAILED: String = "send_failed"
        const val ERROR_UNSUPPORTED_GESTURE: String = "unsupported_gesture"
        const val ERROR_CANCELLED: String = "user_cancelled"
        const val CANCEL_REASON: String = "用户取消剩余"
    }
}