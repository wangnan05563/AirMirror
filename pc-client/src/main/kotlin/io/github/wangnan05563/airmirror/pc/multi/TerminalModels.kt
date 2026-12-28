package io.github.wangnan05563.airmirror.pc.multi

/** 设备来源：复用现有 mDNS 发现与 PairedDeviceStore 信任记录，不引入新发现协议。 */
enum class TerminalSource(val label: String) {
    MDNS("mDNS 发现"),
    PAIRED("已信任设备"),
    MANUAL("手动添加"),

    /**
     * 由手机端主动连入多终端 Hub 的终端（P2A 入站）。
     * 入池时的 host/port 是手机侧临时源端口，PC 不能反向回拨，重连只能等手机端再次连入。
     */
    INBOUND("手机端连入"),
}

/**
 * 会话 / 授权态（FR-04 维度①）。
 *
 * 状态迁移表见 [TerminalPoolModel]；未授权终端只能停留在 [READ_ONLY]，
 * 必须逐台经过 [REQUESTING] 并被该台 Android 端同意后才进入 [ACTIVE]。
 */
enum class TerminalSessionState(val label: String) {
    DISCONNECTED("未连接"),
    CONNECTING("连接中"),
    READ_ONLY("只读（未授权）"),
    REQUESTING("请求授权中"),
    ACTIVE("可控制"),
    AUTH_INVALID("权限失效"),
    OFFLINE("离线"),
}

/** 同步角色（FR-04 维度②，仅同步开启时展示）。 */
enum class SyncRole(val label: String) {
    NOT_IN_GROUP("未加入同步组"),
    MASTER("主控"),
    SLAVE("从控"),
    PAUSED("已暂停同步"),
}

/** 批量任务态（FR-04 维度③）。 */
sealed class BatchTaskState {
    abstract val label: String

    data object Idle : BatchTaskState() { override val label = "空闲" }
    data object Waiting : BatchTaskState() { override val label = "等待中" }
    data class Running(val current: Int, val total: Int) : BatchTaskState() {
        override val label: String get() = "执行中 $current/$total"
    }
    data object Success : BatchTaskState() { override val label = "成功" }
    data class Failed(val reason: String = "") : BatchTaskState() {
        override val label: String get() = if (reason.isBlank()) "失败" else "失败：$reason"
    }
    data object Unauthorized : BatchTaskState() { override val label = "未授权" }
    data object Cancelled : BatchTaskState() { override val label = "已取消" }
}

/**
 * 入池前五项前置检查（FR-02）：API 24+、MediaProjection、AccessibilityService、
 * 前台服务、安全会话。缺一项就拒绝该终端入池/连接，且不影响其他终端。
 */
data class TerminalPreconditions(
    val apiLevel: Int,
    val mediaProjectionReady: Boolean,
    val accessibilityServiceReady: Boolean,
    val foregroundServiceReady: Boolean,
    val secureSessionReady: Boolean,
) {
    val missing: List<String>
        get() = buildList {
            if (apiLevel < MIN_API_LEVEL) add("API 24+（当前 API $apiLevel）")
            if (!mediaProjectionReady) add("MediaProjection")
            if (!accessibilityServiceReady) add("AccessibilityService")
            if (!foregroundServiceReady) add("前台服务")
            if (!secureSessionReady) add("安全会话")
        }

    val ok: Boolean get() = missing.isEmpty()

    companion object {
        const val MIN_API_LEVEL = 24
        val ALL_READY = TerminalPreconditions(
            apiLevel = MIN_API_LEVEL,
            mediaProjectionReady = true,
            accessibilityServiceReady = true,
            foregroundServiceReady = true,
            secureSessionReady = true,
        )
    }
}

/**
 * 会话安全属性（AC-13 基础安全）：访客会话与明文会话即使能力位存在也不得控制，
 * 更不能加入同步组或触发任何注入。
 */
data class TerminalSecurity(
    val guestSession: Boolean = false,
    val plaintext: Boolean = false,
) {
    val restricted: Boolean get() = guestSession || plaintext

    fun denialReason(): String? = when {
        guestSession -> "guest_forbidden：访客会话不允许控制"
        plaintext -> "insecure_session：明文会话不允许控制"
        else -> null
    }

    companion object {
        val SECURE = TerminalSecurity()
    }
}

/** 添加终端时由发现结果 / 信任记录 / 手动输入转换来的描述。 */
data class TerminalDescriptor(
    val deviceId: String = "",
    val name: String,
    val host: String,
    val port: Int,
    val androidVersion: String? = null,
    val source: TerminalSource = TerminalSource.MANUAL,
    val lastSeenAtMs: Long = 0L,
    val security: TerminalSecurity = TerminalSecurity.SECURE,
)

/**
 * 设备池中的终端条目。展示名称取 [displayName]（别名优先），地址为 `host:port`；
 * [sessionState] / [syncRole] / [batchState] 三个维度正交，UI 按同步开关组合展示。
 */
data class TerminalEntry(
    val deviceId: String,
    val name: String,
    val host: String,
    val port: Int,
    val androidVersion: String? = null,
    val alias: String? = null,
    val source: TerminalSource = TerminalSource.MANUAL,
    val sessionState: TerminalSessionState = TerminalSessionState.DISCONNECTED,
    val syncRole: SyncRole = SyncRole.NOT_IN_GROUP,
    val batchState: BatchTaskState = BatchTaskState.Idle,
    val order: Int = 0,
    val addedAtMs: Long = 0L,
    val lastSeenAtMs: Long = 0L,
    val lastMessage: String? = null,
    val security: TerminalSecurity = TerminalSecurity.SECURE,
    /** FR-27：>1.5s 未收到该台 input_stats 时标记滞后；仅展示/提示，不因此摘除。 */
    val lagging: Boolean = false,
) {
    val displayName: String get() = alias?.takeIf { it.isNotBlank() } ?: name
    val address: String get() = "$host:$port"
    val inSyncGroup: Boolean get() = syncRole != SyncRole.NOT_IN_GROUP
    val controllable: Boolean get() = sessionState == TerminalSessionState.ACTIVE && !security.restricted
    val canJoinSync: Boolean get() = controllable

    /** 入站终端：PC 只持有被动接受的连接，没有可回拨的监听端点，禁止出站 connect。 */
    val inboundOnly: Boolean get() = source == TerminalSource.INBOUND
}

sealed class AddTerminalResult {
    data class Added(val entry: TerminalEntry) : AddTerminalResult()
    data class AlreadyExists(val entry: TerminalEntry) : AddTerminalResult()
    data class Rejected(val reason: String) : AddTerminalResult()
}

sealed class SyncMembershipResult {
    data class Ok(val entry: TerminalEntry) : SyncMembershipResult()
    data class Rejected(val reason: String) : SyncMembershipResult()
}

sealed class SyncToggleResult {
    data class Ok(val enabled: Boolean) : SyncToggleResult()
    data class Rejected(val reason: String) : SyncToggleResult()
}

/** FR-23：同步模式切换结果；成功时可携带自动改选主控提示。 */
sealed class SyncModeSwitchResult {
    data class Ok(
        val mode: SyncBroadcastMode,
        val autoMasterNotice: String? = null,
    ) : SyncModeSwitchResult()
    data class Rejected(val reason: String) : SyncModeSwitchResult()
}

object SyncModeMessages {
    const val MODE_DISABLED_SYNC_OFF = "同步未开启，模式选择器不可用"
    const val MODE_DISABLED_NEED_TWO = "同步组可用成员不足 2 台，模式选择器不可用"
    const val MASTER_AUTO_PREFIX = "主控不可用，已自动切换为 "
}

/** FR-26：主控切换结果；拒绝时带用户可见原因，成功时带新主控与原主控。 */
sealed class SyncMasterSwitchResult {
    abstract val master: TerminalEntry?
    data class Ok(
        override val master: TerminalEntry,
        val previousMasterId: String?,
        val notice: String,
    ) : SyncMasterSwitchResult()
    data class Rejected(val reason: String) : SyncMasterSwitchResult() {
        override val master: TerminalEntry? = null
    }
}

object SyncMasterMessages {
    const val SYNC_OFF = "同步未开启，无法切换主控"
    const val ALL_BROADCAST = "全广播模式不提供主控"
    const val NOT_IN_GROUP = "该终端未加入同步组"
    const val PAUSED = "已暂停同步的终端不能设为主控"
    const val NOT_CONTROLLABLE = "该终端当前不可控制，无法设为主控"
    const val ALREADY_MASTER = "该终端已是主控"
    const val MANUAL_PREFIX = "已设 "
    const val MANUAL_SUFFIX = " 为主控"
}

/** FR-25：单台暂停/恢复同步的结果，拒绝时带用户可见原因。 */
sealed class SyncPauseResult {
    data class Ok(val entry: TerminalEntry, val resumed: Boolean = false) : SyncPauseResult()
    data class Rejected(val reason: String) : SyncPauseResult()
}

object SyncPauseMessages {
    const val SYNC_OFF = "同步未开启，无法暂停同步"
    const val NOT_IN_GROUP = "该终端未加入同步组"
    const val ALREADY_PAUSED = "该终端已暂停同步"
    const val NOT_CONTROLLABLE = "该终端当前不可控制，无法暂停同步"
    const val MASTER_CANNOT_PAUSE = "主控不可暂停"
    const val LAST_BROADCASTABLE = "至少保留 1 台可广播成员，最后一台不可暂停"
    const val RESUME_REQUIRES_CONTROL = "终端当前不可控制，请重新授权后再恢复同步"
    const val NOT_PAUSED = "该终端未处于暂停同步状态"
    /** FR-27：卡顿自动暂停提示必须体现可恢复，瓦片徽标统一为「已暂停 · 滞后」。 */
    const val AUTO_PAUSED_SUFFIX = " 已暂停 · 滞后（可恢复）"
}

/** FR-21：批量任务执行期间同步配置锁定与广播暂停的用户可见文案。 */
object BatchSyncMessages {
    const val LOCKED = "批量任务执行中，同步配置已锁定，请稍候"
    const val LOCKED_SHORT = "批量任务执行中，同步配置已锁定"
    const val MODE_LOCKED = "批量任务执行中不可切换模式"
    const val GESTURE_BLOCKED = "批量任务执行中，请稍候再操作"
    const val PAUSED_STATUS = "已暂停（批量签到中）"
    const val PAUSED_HINT = "已暂停（批量签到中）：手势广播已暂停，任务结束后自动恢复"
    const val OFF_HINT = "同步未开启：批量任务执行期间同步配置锁定，结束后保持关闭"
    const val RESUMED_NOTICE = "批量签到已结束，同步广播已恢复"
    const val KEPT_OFF_NOTICE = "批量签到已结束：同步保持关闭"
}

/** 设备池事件：供瓦片 / Tab / 同步组列表 / 事件日志实时刷新。 */
sealed class TerminalPoolEvent {
    data class Added(val entry: TerminalEntry) : TerminalPoolEvent()
    data class Removed(val entry: TerminalEntry) : TerminalPoolEvent()
    data class Updated(val entry: TerminalEntry, val reason: String) : TerminalPoolEvent()
    data class LayoutChanged(val layout: LayoutMode) : TerminalPoolEvent()
    data class SelectionChanged(val deviceId: String?) : TerminalPoolEvent()
    data class SyncEnabledChanged(val enabled: Boolean) : TerminalPoolEvent()
    /** FR-08：设置中切换「画质优先 / 流畅优先」。 */
    data class QualityPriorityChanged(val priority: QualityPriority) : TerminalPoolEvent()
    data class SyncDisabled(val reason: String) : TerminalPoolEvent()
    /** FR-23：主从/全广播模式切换；[notice] 用于自动改选主控提示。 */
    data class SyncModeChanged(val mode: SyncBroadcastMode, val notice: String? = null) : TerminalPoolEvent()
    /** FR-21：批量任务同步排斥锁变化；[pausedSync] 表示进入/离开时同步开关是否开启。 */
    data class BatchSyncLockChanged(val active: Boolean, val pausedSync: Boolean) : TerminalPoolEvent()
    /** 状态变化提示（FR-27 日志/提示）：只带设备与原因码，不携带坐标或输入文本。 */
    data class Notice(val deviceId: String, val eventType: String, val message: String) : TerminalPoolEvent()
}