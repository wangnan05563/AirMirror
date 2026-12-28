package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.MdnsDiscovery
import io.github.wangnan05563.airmirror.pc.PairedDeviceStore
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

/**
 * 多终端设备池模型（PRD §4.1 / FR-01）：
 * - 设备池上限 16 台；复用 mDNS 发现与 PairedDeviceStore 信任记录做去重与导入，不新增发现协议；
 * - 维护会话/授权态、同步角色、批量任务态三个正交维度；
 * - 只有 ACTIVE（已授权）终端可加入同步组，同步组上限 9 台；离开 ACTIVE 立刻移出同步组；
 * - 断线重连后回到 READ_ONLY，不自动回到同步组；
 * - 仅持久化布局、别名与顺序（terminals.json），不保存令牌或授权状态。
 */
class TerminalPoolModel(
    prefsFile: Path? = TerminalPrefsStore.defaultFile(),
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val listeners = CopyOnWriteArrayList<(TerminalPoolEvent) -> Unit>()
    private val prefsStore: TerminalPrefsStore? = prefsFile?.let { TerminalPrefsStore(it) }
    private val entries = LinkedHashMap<String, TerminalEntry>()
    private var prefs: TerminalPrefs = prefsStore?.load() ?: TerminalPrefs()
    private var layoutMode: LayoutMode = prefs.layout
    private var selected: String? = null
    private var syncOn: Boolean = false
    private var mode: SyncBroadcastMode = SyncBroadcastMode.MASTER_SLAVE
    private var batchActiveFlag: Boolean = false

    val layout: LayoutMode get() = synchronized(lock) { layoutMode }
    val selectedDeviceId: String? get() = synchronized(lock) { selected }
    val syncEnabled: Boolean get() = synchronized(lock) { syncOn }
    val syncMode: SyncBroadcastMode get() = synchronized(lock) { mode }
    /** FR-21：批量任务执行中（同步配置锁定、手势广播暂停）；同步开关本身保持开启。 */
    val batchTaskActive: Boolean get() = synchronized(lock) { batchActiveFlag }
    /** FR-21：批量任务执行中且同步开关仍为开启（状态条显示「已暂停（批量签到中）」）。 */
    val syncPausedForBatch: Boolean get() = synchronized(lock) { batchActiveFlag && syncOn }
    /** 当前是否允许向其他终端广播手势：同步开启且不处于批量任务暂停期。 */
    val syncBroadcastActive: Boolean get() = synchronized(lock) { syncOn && !batchActiveFlag }
    val qualityPriority: QualityPriority get() = synchronized(lock) { prefs.qualityPriority }

    fun addListener(listener: (TerminalPoolEvent) -> Unit) {
        listeners += listener
    }

    fun removeListener(listener: (TerminalPoolEvent) -> Unit) {
        listeners -= listener
    }

    /** 按展示顺序（order）返回当前全部终端快照。 */
    fun entries(): List<TerminalEntry> = synchronized(lock) { sortedLocked() }

    fun size(): Int = synchronized(lock) { entries.size }

    fun get(deviceId: String): TerminalEntry? = synchronized(lock) { entries[deviceId] }

    /** 复用已信任设备记录添加终端。 */
    fun addFromPaired(device: PairedDeviceStore.Device, preconditions: TerminalPreconditions? = null): AddTerminalResult =
        add(
            TerminalDescriptor(
                deviceId = device.deviceId,
                name = device.name,
                host = device.host,
                port = device.port,
                source = TerminalSource.PAIRED,
                lastSeenAtMs = device.lastUsedAt,
            ),
            preconditions,
        )

    /** 复用现有 mDNS 发现结果添加终端（指纹作为稳定 deviceId）。 */
    fun addFromMdns(device: MdnsDiscovery.Device, preconditions: TerminalPreconditions? = null): AddTerminalResult =
        add(
            TerminalDescriptor(
                deviceId = device.fingerprint.ifBlank { "${device.host}:${device.port}" },
                name = device.name,
                host = device.host,
                port = device.port,
                source = TerminalSource.MDNS,
                lastSeenAtMs = device.lastSeenAt,
            ),
            preconditions,
        )

    /**
     * 添加终端：重复设备返回 [AddTerminalResult.AlreadyExists]；池满返回 16 台上限提示；
     * 带 [preconditions] 时先校验 FR-02 五项前置条件，缺项拒绝入池。
     */
    fun add(descriptor: TerminalDescriptor, preconditions: TerminalPreconditions? = null): AddTerminalResult {
        val events = ArrayList<TerminalPoolEvent>()
        val result = synchronized(lock) {
            val host = descriptor.host.trim()
            if (host.isBlank()) return@synchronized AddTerminalResult.Rejected("终端地址不能为空")
            if (descriptor.port !in 1..65_535) return@synchronized AddTerminalResult.Rejected("端口不合法：${descriptor.port}")
            val id = descriptor.deviceId.trim().ifEmpty { "${host.lowercase()}:${descriptor.port}" }
            entries.values.firstOrNull {
                it.deviceId == id || (it.host.equals(host, ignoreCase = true) && it.port == descriptor.port)
            }?.let { return@synchronized AddTerminalResult.AlreadyExists(it) }
            if (preconditions != null && !preconditions.ok) {
                return@synchronized AddTerminalResult.Rejected("不满足入池前置条件：缺少${preconditions.missing.joinToString("、")}")
            }
            if (entries.size >= MAX_TERMINALS) return@synchronized AddTerminalResult.Rejected(POOL_FULL_MESSAGE)

            val savedOrder = prefs.order.indexOf(id)
            // 已保存设备恢复原格位；新设备追加到所有已保存顺序之后，避免先加入的新设备抢占尚未加载设备的格位
            val order = if (savedOrder >= 0) {
                savedOrder
            } else {
                maxOf(nextOrderLocked(), prefs.order.size)
            }
            val entry = TerminalEntry(
                deviceId = id,
                name = descriptor.name.trim().ifEmpty { host },
                host = host,
                port = descriptor.port,
                androidVersion = descriptor.androidVersion,
                alias = prefs.aliases[id]?.takeIf { it.isNotBlank() },
                source = descriptor.source,
                sessionState = TerminalSessionState.DISCONNECTED,
                order = order,
                addedAtMs = nowMs(),
                lastSeenAtMs = descriptor.lastSeenAtMs,
                security = descriptor.security,
            )
            entries[id] = entry
            saveLocked()
            events += TerminalPoolEvent.Added(entry)
            AddTerminalResult.Added(entry)
        }
        publish(events)
        return result
    }

    /** 移除终端：模型层只移除工作区条目并让出同步位；信任记录由 PairedDeviceStore 另行保留。 */
    fun remove(deviceId: String): TerminalEntry? {
        val events = ArrayList<TerminalPoolEvent>()
        val removed = synchronized(lock) {
            val entry = entries.remove(deviceId) ?: return@synchronized null
            prefs = prefs.copy(order = prefs.order - deviceId, aliases = prefs.aliases - deviceId)
            if (selected == deviceId) {
                selected = sortedLocked().firstOrNull()?.deviceId
                events += TerminalPoolEvent.SelectionChanged(selected)
            }
            events += TerminalPoolEvent.Removed(entry)
            events += normalizeSyncLocked()
            saveLocked()
            entry
        }
        publish(events)
        return removed
    }

    fun rename(deviceId: String, alias: String): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val ok = synchronized(lock) {
            val current = entries[deviceId] ?: return@synchronized false
            val trimmed = alias.trim().ifEmpty { null }
            if (current.alias == trimmed) return@synchronized false
            val updated = current.copy(alias = trimmed)
            entries[deviceId] = updated
            saveLocked()
            events += TerminalPoolEvent.Updated(updated, "rename")
            true
        }
        publish(events)
        return ok
    }

    fun updateDeviceInfo(deviceId: String, androidVersion: String?): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val ok = synchronized(lock) {
            val current = entries[deviceId] ?: return@synchronized false
            if (current.androidVersion == androidVersion) return@synchronized false
            val updated = current.copy(androidVersion = androidVersion)
            entries[deviceId] = updated
            events += TerminalPoolEvent.Updated(updated, "device_info")
            true
        }
        publish(events)
        return ok
    }

    fun reorder(orderedDeviceIds: List<String>): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val ok = synchronized(lock) {
            val desired = orderedDeviceIds.filter { entries.containsKey(it) }.distinct()
            val rest = sortedLocked().map { it.deviceId }.filter { it !in desired }
            val newOrder = desired + rest
            if (newOrder.size != entries.size) return@synchronized false
            var changed = false
            newOrder.forEachIndexed { index, id ->
                val current = entries[id] ?: return@forEachIndexed
                if (current.order != index) {
                    val updated = current.copy(order = index)
                    entries[id] = updated
                    events += TerminalPoolEvent.Updated(updated, "reorder")
                    changed = true
                }
            }
            if (changed) {
                prefs = prefs.copy(order = newOrder + prefs.order.filter { it !in entries })
                saveLocked()
            }
            changed
        }
        publish(events)
        return ok
    }

    /** 上移一位（调整展示顺序并持久化）；已在首位返回 false。 */
    fun moveUp(deviceId: String): Boolean = moveBy(deviceId, -1)

    /** 下移一位（调整展示顺序并持久化）；已在末位返回 false。 */
    fun moveDown(deviceId: String): Boolean = moveBy(deviceId, 1)

    private fun moveBy(deviceId: String, delta: Int): Boolean {
        val ordered = entries().map { it.deviceId }
        val index = ordered.indexOf(deviceId)
        if (index < 0) return false
        val target = index + delta
        if (target !in ordered.indices) return false
        val swapped = ordered.toMutableList()
        val tmp = swapped[index]
        swapped[index] = swapped[target]
        swapped[target] = tmp
        return reorder(swapped)
    }

    /** 自动排列（FR-15）：按当前顺序紧凑填充格位并持久化（可清理移除后的空洞）。 */
    fun autoArrange(): Boolean = reorder(entries().map { it.deviceId })

    /**
     * 标记/清除卡顿滞后（FR-27）：仅影响展示与提示，不摘除、不改同步角色；
     * 自动暂停由会话管理器的 evaluateHealth/checkHealthAll 驱动。
     */
    fun setLagging(deviceId: String, lagging: Boolean): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val ok = synchronized(lock) {
            val current = entries[deviceId] ?: return@synchronized false
            if (current.lagging == lagging) return@synchronized false
            val updated = current.copy(lagging = lagging)
            entries[deviceId] = updated
            events += TerminalPoolEvent.Updated(updated, if (lagging) "lagging" else "lag_cleared")
            true
        }
        publish(events)
        return ok
    }

    fun setLayout(mode: LayoutMode): Boolean {
        val changed = synchronized(lock) {
            if (layoutMode == mode) return@synchronized false
            layoutMode = mode
            saveLocked()
            true
        }
        if (changed) publish(listOf(TerminalPoolEvent.LayoutChanged(mode)))
        return changed
    }

    fun setQualityPriority(priority: QualityPriority): Boolean {
        val changed = synchronized(lock) {
            if (prefs.qualityPriority == priority) return@synchronized false
            prefs = prefs.copy(qualityPriority = priority)
            prefsStore?.save(prefs)
            true
        }
        if (changed) publish(listOf(TerminalPoolEvent.QualityPriorityChanged(priority)))
        return changed
    }

    fun select(deviceId: String?): Boolean {
        val changed = synchronized(lock) {
            if (deviceId != null && !entries.containsKey(deviceId)) return@synchronized false
            if (selected == deviceId) return@synchronized false
            selected = deviceId
            true
        }
        if (changed) publish(listOf(TerminalPoolEvent.SelectionChanged(deviceId)))
        return changed
    }

    /**
     * 会话/授权态迁移；非法迁移返回 false 且不改变状态。
     * 离开 ACTIVE 会立刻移出同步组；组内人数不足 2 时自动关闭同步并给出原因。
     */
    fun transition(deviceId: String, next: TerminalSessionState, reason: String? = null): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val ok = synchronized(lock) {
            val current = entries[deviceId] ?: return@synchronized false
            if (current.sessionState == next) return@synchronized false
            if (!canTransition(current.sessionState, next)) return@synchronized false
            if (next == TerminalSessionState.ACTIVE && current.security.restricted) return@synchronized false
            var updated = current.copy(
                sessionState = next,
                lastMessage = reason?.takeIf { it.isNotBlank() } ?: current.lastMessage,
                lagging = if (next == TerminalSessionState.ACTIVE) current.lagging else false,
            )
            entries[deviceId] = updated
            events += TerminalPoolEvent.Updated(updated, reason ?: "state:${next.name}")
            if (current.sessionState == TerminalSessionState.ACTIVE && next != TerminalSessionState.ACTIVE) {
                val notice = when (next) {
                    TerminalSessionState.AUTH_INVALID ->
                        "${current.displayName} 控制权限已失效，请重新授权后加入同步"
                    TerminalSessionState.OFFLINE ->
                        "${current.displayName} 已离线，已移出同步"
                    else -> "${current.displayName} 已退出可控制状态，已移出同步组"
                }
                events += TerminalPoolEvent.Notice(deviceId, "sync_removed:${next.name}", notice)
            }
            if (next != TerminalSessionState.ACTIVE && updated.syncRole != SyncRole.NOT_IN_GROUP) {
                updated = updated.copy(syncRole = SyncRole.NOT_IN_GROUP)
                entries[deviceId] = updated
                events += TerminalPoolEvent.Updated(updated, "sync_removed:${next.name}")
            }
            events += normalizeSyncLocked()
            true
        }
        publish(events)
        return ok
    }

    /**
     * 握手完成后同步该终端的安全属性（例如明文会话 -> [TerminalSecurity.restricted]）。
     * 若新属性受限而终端仍处于 ACTIVE，立刻回落 READ_ONLY 并移出同步组（AC-13 / AC-26）。
     * 属性未变化时返回 false 且不发布事件。
     */
    fun updateSecurity(deviceId: String, security: TerminalSecurity): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val changed = synchronized(lock) {
            val current = entries[deviceId] ?: return@synchronized false
            if (current.security == security) return@synchronized false
            entries[deviceId] = current.copy(security = security)
            events += TerminalPoolEvent.Updated(entries.getValue(deviceId), "security")
            true
        }
        if (changed) {
            publish(events)
            val entry = get(deviceId)
            if (security.restricted && entry?.sessionState == TerminalSessionState.ACTIVE) {
                transition(deviceId, TerminalSessionState.READ_ONLY, security.denialReason() ?: "会话安全属性变更")
            }
        }
        return changed
    }

    fun setBatchState(deviceId: String, state: BatchTaskState): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val ok = synchronized(lock) {
            val current = entries[deviceId] ?: return@synchronized false
            if (current.batchState == state) return@synchronized false
            val updated = current.copy(batchState = state)
            entries[deviceId] = updated
            events += TerminalPoolEvent.Updated(updated, "batch:${state.label}")
            true
        }
        publish(events)
        return ok
    }

    /**
     * FR-21：进入批量任务同步排斥期。返回进入前同步开关是否开启（true 表示已自动暂停广播，
     * 任务结束后需恢复并提示；false 表示启动时本就关闭，结束后必须保持关闭、不自动开启）。
     * 重复调用不改变状态并返回 false；同步开关保持开启，仅暂停手势广播与锁定同步配置。
     */
    fun beginBatchTask(): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val pausedSync = synchronized(lock) {
            if (batchActiveFlag) return@synchronized false
            batchActiveFlag = true
            val wasOn = syncOn
            events += TerminalPoolEvent.BatchSyncLockChanged(active = true, pausedSync = wasOn)
            wasOn
        }
        publish(events)
        return pausedSync
    }

    /**
     * FR-21：结束批量任务同步排斥期并解除配置锁定。返回广播是否恢复（同步开关仍开启则为 true）。
     * 启动时同步关闭的场景不会自动开启同步。
     */
    fun endBatchTask(): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val resumed = synchronized(lock) {
            if (!batchActiveFlag) return@synchronized false
            batchActiveFlag = false
            val stillOn = syncOn
            events += TerminalPoolEvent.BatchSyncLockChanged(active = false, pausedSync = stillOn)
            stillOn
        }
        publish(events)
        return resumed
    }

    /** 把已授权终端加入同步组；未授权 / 离线终端拒绝，满 9 台拒绝。 */
    fun joinSync(deviceId: String, asMaster: Boolean = false): SyncMembershipResult {
        val events = ArrayList<TerminalPoolEvent>()
        val result = synchronized(lock) {
            if (batchActiveFlag) return@synchronized SyncMembershipResult.Rejected(BatchSyncMessages.LOCKED)
            val current = entries[deviceId] ?: return@synchronized SyncMembershipResult.Rejected("终端不存在：$deviceId")
            current.security.denialReason()?.let { denial ->
                return@synchronized SyncMembershipResult.Rejected(denial)
            }
            if (current.sessionState != TerminalSessionState.ACTIVE) {
                return@synchronized SyncMembershipResult.Rejected(
                    "仅已授权（可控制）终端可加入同步组，该终端当前为${current.sessionState.label}",
                )
            }
            if (current.syncRole != SyncRole.NOT_IN_GROUP) return@synchronized SyncMembershipResult.Ok(current)
            val members = sortedLocked().filter { it.syncRole != SyncRole.NOT_IN_GROUP }
            if (members.size >= MAX_SYNC_TERMINALS) {
                return@synchronized SyncMembershipResult.Rejected(SYNC_FULL_MESSAGE)
            }
            val needMaster = mode == SyncBroadcastMode.MASTER_SLAVE &&
                (asMaster || members.isEmpty() || members.none { it.syncRole == SyncRole.MASTER })
            if (needMaster) {
                members.filter { it.syncRole == SyncRole.MASTER }.forEach { old ->
                    val demoted = old.copy(syncRole = SyncRole.SLAVE)
                    entries[old.deviceId] = demoted
                    events += TerminalPoolEvent.Updated(demoted, "sync_master_demoted")
                }
            }
            val updated = current.copy(syncRole = if (needMaster) SyncRole.MASTER else SyncRole.SLAVE)
            entries[deviceId] = updated
            events += TerminalPoolEvent.Updated(updated, "sync_joined")
            SyncMembershipResult.Ok(updated)
        }
        publish(events)
        return result
    }

    /**
     * FR-25：暂停该终端同步（保留连接、画面、授权与组内位置，不摘除）。
     * - 主从模式下主控不可暂停；
     * - 至少保留 1 台可广播成员（最后一台不可暂停）；
     * - 暂停期间该台可在本机单机操作，不广播。
     */
    fun pauseSync(deviceId: String): Boolean = pauseSyncDetailed(deviceId) is SyncPauseResult.Ok

    fun pauseSyncDetailed(deviceId: String): SyncPauseResult {
        val events = ArrayList<TerminalPoolEvent>()
        val result = synchronized(lock) {
            if (batchActiveFlag) return@synchronized SyncPauseResult.Rejected(BatchSyncMessages.LOCKED)
            if (!syncOn) return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.SYNC_OFF)
            val current = entries[deviceId]
                ?: return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.NOT_IN_GROUP)
            if (current.syncRole == SyncRole.NOT_IN_GROUP) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.NOT_IN_GROUP)
            }
            if (current.syncRole == SyncRole.PAUSED) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.ALREADY_PAUSED)
            }
            if (current.sessionState != TerminalSessionState.ACTIVE || current.security.restricted) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.NOT_CONTROLLABLE)
            }
            if (mode == SyncBroadcastMode.MASTER_SLAVE && current.syncRole == SyncRole.MASTER) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.MASTER_CANNOT_PAUSE)
            }
            val remainingBroadcastable = sortedLocked().count {
                it.deviceId != deviceId && it.syncRole != SyncRole.NOT_IN_GROUP && it.syncRole != SyncRole.PAUSED &&
                    it.sessionState == TerminalSessionState.ACTIVE && !it.security.restricted
            }
            if (remainingBroadcastable < 1) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.LAST_BROADCASTABLE)
            }
            val updated = current.copy(syncRole = SyncRole.PAUSED)
            entries[deviceId] = updated
            events += TerminalPoolEvent.Updated(updated, "sync_paused")
            SyncPauseResult.Ok(updated)
        }
        publish(events)
        return result
    }

    /**
     * FR-27：卡顿自动暂停该台（保留连接、画面、授权与组内位置，可恢复）。
     * - 自动暂停同样不得破坏 FR-25 的主控约束：若滞后终端恰为主控，先从其余可广播成员中自动改选主控，
     *   再暂停原主控，避免暂停主控导致同步中断；
     * - 成功时发出 [TerminalPoolEvent.Notice]（sync_auto_paused）并在消息中给出恢复提示。
     */
    fun autoPauseLagging(deviceId: String): SyncPauseResult {
        val events = ArrayList<TerminalPoolEvent>()
        val result = synchronized(lock) {
            if (batchActiveFlag) return@synchronized SyncPauseResult.Rejected(BatchSyncMessages.LOCKED)
            if (!syncOn) return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.SYNC_OFF)
            val current = entries[deviceId]
                ?: return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.NOT_IN_GROUP)
            if (current.syncRole == SyncRole.NOT_IN_GROUP) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.NOT_IN_GROUP)
            }
            if (current.syncRole == SyncRole.PAUSED) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.ALREADY_PAUSED)
            }
            if (current.sessionState != TerminalSessionState.ACTIVE || current.security.restricted) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.NOT_CONTROLLABLE)
            }
            val promotedMaster = if (mode == SyncBroadcastMode.MASTER_SLAVE && current.syncRole == SyncRole.MASTER) {
                sortedLocked().firstOrNull {
                    it.deviceId != deviceId && it.syncRole != SyncRole.NOT_IN_GROUP &&
                        it.syncRole != SyncRole.PAUSED && it.canBroadcastLocked()
                } ?: return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.MASTER_CANNOT_PAUSE)
            } else {
                null
            }
            val remainingBroadcastable = sortedLocked().count {
                it.deviceId != deviceId && it.syncRole != SyncRole.NOT_IN_GROUP &&
                    it.syncRole != SyncRole.PAUSED && it.canBroadcastLocked()
            }
            if (remainingBroadcastable < 1) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.LAST_BROADCASTABLE)
            }
            var paused = current
            if (promotedMaster != null) {
                val demoted = current.copy(syncRole = SyncRole.SLAVE)
                entries[deviceId] = demoted
                events += TerminalPoolEvent.Updated(demoted, "sync_master_demoted")
                val promoted = promotedMaster.copy(syncRole = SyncRole.MASTER)
                entries[promoted.deviceId] = promoted
                events += TerminalPoolEvent.Updated(promoted, "sync_master_promoted")
                events += TerminalPoolEvent.Notice(
                    promoted.deviceId,
                    "sync_master_auto",
                    "${SyncModeMessages.MASTER_AUTO_PREFIX}${promoted.displayName}",
                )
                paused = demoted
            }
            val updated = paused.copy(syncRole = SyncRole.PAUSED)
            entries[deviceId] = updated
            events += TerminalPoolEvent.Updated(updated, "sync_paused")
            events += TerminalPoolEvent.Notice(
                deviceId,
                "sync_auto_paused",
                "${updated.displayName}${SyncPauseMessages.AUTO_PAUSED_SUFFIX}",
            )
            SyncPauseResult.Ok(updated)
        }
        publish(events)
        return result
    }

    fun resumeSync(deviceId: String): Boolean = resumeSyncDetailed(deviceId) is SyncPauseResult.Ok

    /** FR-25：恢复同步前重新校验该台仍为 ACTIVE，否则提示重新授权。 */
    fun resumeSyncDetailed(deviceId: String): SyncPauseResult {
        val events = ArrayList<TerminalPoolEvent>()
        val result = synchronized(lock) {
            if (batchActiveFlag) return@synchronized SyncPauseResult.Rejected(BatchSyncMessages.LOCKED)
            val current = entries[deviceId]
                ?: return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.NOT_PAUSED)
            if (current.syncRole != SyncRole.PAUSED) {
                val reason = if (current.sessionState != TerminalSessionState.ACTIVE || current.security.restricted) {
                    SyncPauseMessages.RESUME_REQUIRES_CONTROL
                } else {
                    SyncPauseMessages.NOT_PAUSED
                }
                return@synchronized SyncPauseResult.Rejected(reason)
            }
            if (!syncOn) return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.SYNC_OFF)
            if (current.sessionState != TerminalSessionState.ACTIVE || current.security.restricted) {
                return@synchronized SyncPauseResult.Rejected(SyncPauseMessages.RESUME_REQUIRES_CONTROL)
            }
            // 全广播模式没有主控概念：恢复后统一为可广播成员（SLAVE 角色仅在主从模式展示为从控）
            val hasMaster = mode == SyncBroadcastMode.MASTER_SLAVE &&
                entries.values.any { it.syncRole == SyncRole.MASTER }
            val resumedRole = if (mode == SyncBroadcastMode.MASTER_SLAVE && !hasMaster) SyncRole.MASTER else SyncRole.SLAVE
            val resumed = current.copy(syncRole = resumedRole)
            entries[deviceId] = resumed
            events += TerminalPoolEvent.Updated(resumed, "sync_resumed")
            SyncPauseResult.Ok(resumed, resumed = true)
        }
        publish(events)
        return result
    }

    fun leaveSync(deviceId: String): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val ok = synchronized(lock) {
            if (batchActiveFlag) return@synchronized false
            val current = entries[deviceId] ?: return@synchronized false
            if (current.syncRole == SyncRole.NOT_IN_GROUP) return@synchronized false
            val updated = current.copy(syncRole = SyncRole.NOT_IN_GROUP)
            entries[deviceId] = updated
            events += TerminalPoolEvent.Updated(updated, "sync_left")
            events += normalizeSyncLocked()
            true
        }
        publish(events)
        return ok
    }

    /** 指定主控（兼容入口）：返回是否切换成功。 */
    fun setMaster(deviceId: String): Boolean = setMasterDetailed(deviceId) is SyncMasterSwitchResult.Ok

    /**
     * FR-26：主从模式下把从控设为主控。
     * - 全广播模式不提供主控，同步未开启或该台不可广播时拒绝并给出原因；
     * - 切换即时生效、无需确认、不中断同步；进行中的手势由控制器按原目标快照完成，不迁移；
     * - 原主控降为从控，并返回切换后的新主控与提示文案。
     */
    fun setMasterDetailed(deviceId: String): SyncMasterSwitchResult {
        val events = ArrayList<TerminalPoolEvent>()
        val result = synchronized(lock) {
            if (batchActiveFlag) return@synchronized SyncMasterSwitchResult.Rejected(BatchSyncMessages.LOCKED)
            if (!syncOn) return@synchronized SyncMasterSwitchResult.Rejected(SyncMasterMessages.SYNC_OFF)
            if (mode != SyncBroadcastMode.MASTER_SLAVE) {
                return@synchronized SyncMasterSwitchResult.Rejected(SyncMasterMessages.ALL_BROADCAST)
            }
            val current = entries[deviceId]
                ?: return@synchronized SyncMasterSwitchResult.Rejected(SyncMasterMessages.NOT_IN_GROUP)
            if (current.syncRole == SyncRole.NOT_IN_GROUP) {
                return@synchronized SyncMasterSwitchResult.Rejected(SyncMasterMessages.NOT_IN_GROUP)
            }
            if (current.syncRole == SyncRole.PAUSED) {
                return@synchronized SyncMasterSwitchResult.Rejected(SyncMasterMessages.PAUSED)
            }
            if (current.sessionState != TerminalSessionState.ACTIVE || current.security.restricted) {
                return@synchronized SyncMasterSwitchResult.Rejected(SyncMasterMessages.NOT_CONTROLLABLE)
            }
            if (current.syncRole == SyncRole.MASTER) {
                return@synchronized SyncMasterSwitchResult.Rejected(SyncMasterMessages.ALREADY_MASTER)
            }
            var previousMasterId: String? = null
            entries.values.filter { it.syncRole == SyncRole.MASTER }.forEach { old ->
                previousMasterId = old.deviceId
                val demoted = old.copy(syncRole = SyncRole.SLAVE)
                entries[old.deviceId] = demoted
                events += TerminalPoolEvent.Updated(demoted, "sync_master_demoted")
            }
            val promoted = current.copy(syncRole = SyncRole.MASTER)
            entries[deviceId] = promoted
            events += TerminalPoolEvent.Updated(promoted, "sync_master_set")
            val notice = "${SyncMasterMessages.MANUAL_PREFIX}${promoted.displayName}${SyncMasterMessages.MANUAL_SUFFIX}"
            events += TerminalPoolEvent.Notice(deviceId, "sync_master_set", notice)
            SyncMasterSwitchResult.Ok(promoted, previousMasterId, notice)
        }
        publish(events)
        return result
    }

    /**
     * 同步开关（AC-04 / FR-28）：
     * - 开启：至少 2 台已授权成员才可开启；
     * - 显式关闭（停止同步）：只关广播、清空暂停状态，**保留控制授权、同步组勾选与当前模式**，
     *   不发 control_stop、不清空角色；自动失效（成员离线/不足 2 台）仍走 [normalizeSyncLocked] 清空。
     * - 全部停止清组由 [clearSyncAfterStopAll] 负责。
     */
    fun setSyncEnabled(enabled: Boolean): SyncToggleResult {
        val events = ArrayList<TerminalPoolEvent>()
        val result = synchronized(lock) {
            if (batchActiveFlag) return@synchronized SyncToggleResult.Rejected(BatchSyncMessages.LOCKED)
            if (enabled) {
                val members = sortedLocked().filter { it.syncRole != SyncRole.NOT_IN_GROUP }
                if (members.size < 2) {
                    return@synchronized SyncToggleResult.Rejected(SYNC_NEED_TWO_MESSAGE)
                }
                if (members.any { it.sessionState != TerminalSessionState.ACTIVE || it.security.restricted }) {
                    return@synchronized SyncToggleResult.Rejected(UNAUTHORIZED_IN_GROUP_MESSAGE)
                }
                if (syncOn) return@synchronized SyncToggleResult.Ok(true)
                events += normalizeSyncLocked()
                syncOn = true
                events += TerminalPoolEvent.SyncEnabledChanged(true)
                SyncToggleResult.Ok(true)
            } else {
                if (!syncOn) return@synchronized SyncToggleResult.Ok(false)
                syncOn = false
                entries.values.filter { it.syncRole == SyncRole.PAUSED }.forEach { paused ->
                    val resumed = paused.copy(syncRole = SyncRole.SLAVE)
                    entries[paused.deviceId] = resumed
                    events += TerminalPoolEvent.Updated(resumed, "sync_pause_cleared")
                }
                events += TerminalPoolEvent.SyncEnabledChanged(false)
                SyncToggleResult.Ok(false)
            }
        }
        publish(events)
        return result
    }

    /**
     * FR-28 全部停止：清空同步开关、同步组勾选与暂停状态（重新授权后需重新勾选组队）。
     * 返回是否确有同步状态被清理。
     */
    fun clearSyncAfterStopAll(): Boolean {
        val events = ArrayList<TerminalPoolEvent>()
        val changed = synchronized(lock) {
            var had = syncOn || mode != SyncBroadcastMode.MASTER_SLAVE
            val members = sortedLocked().filter { it.syncRole != SyncRole.NOT_IN_GROUP }
            if (members.isNotEmpty()) had = true
            for (member in members) {
                val cleared = member.copy(syncRole = SyncRole.NOT_IN_GROUP)
                entries[member.deviceId] = cleared
                events += TerminalPoolEvent.Updated(cleared, "sync_cleared")
            }
            val wasOn = syncOn
            syncOn = false
            resetModeLocked(events)
            if (wasOn) events += TerminalPoolEvent.SyncEnabledChanged(false)
            had
        }
        publish(events)
        return changed
    }

    /**
     * FR-23：切换同步模式（仅同步开启且组内 ≥2 台可用时）。
     * - 切到全广播：取消主控角色（全广播无主控概念），进行中的手势由调用方保持不迁移；
     * - 切回主从：若当前无可用主控，自动改选排序下首个可用成员并返回提示。
     */
    fun setSyncMode(next: SyncBroadcastMode): SyncModeSwitchResult {
        val events = ArrayList<TerminalPoolEvent>()
        val result = synchronized(lock) {
            if (batchActiveFlag) return@synchronized SyncModeSwitchResult.Rejected(BatchSyncMessages.MODE_LOCKED)
            if (!syncOn) {
                return@synchronized SyncModeSwitchResult.Rejected(SyncModeMessages.MODE_DISABLED_SYNC_OFF)
            }
            val members = sortedLocked().filter { it.syncRole != SyncRole.NOT_IN_GROUP }
            val available = members.filter { it.canBroadcastLocked() }
            if (members.size < 2 || available.size < 2) {
                return@synchronized SyncModeSwitchResult.Rejected(SyncModeMessages.MODE_DISABLED_NEED_TWO)
            }
            if (next == mode) return@synchronized SyncModeSwitchResult.Ok(next)
            var notice: String? = null
            when (next) {
                SyncBroadcastMode.ALL_BROADCAST -> {
                    // 全广播模式没有主控概念：原主控降为普通可广播成员
                    members.filter { it.syncRole == SyncRole.MASTER }.forEach { master ->
                        val demoted = master.copy(syncRole = SyncRole.SLAVE)
                        entries[master.deviceId] = demoted
                        events += TerminalPoolEvent.Updated(demoted, "sync_mode_slave")
                    }
                    mode = next
                    events += TerminalPoolEvent.SyncModeChanged(next)
                }
                SyncBroadcastMode.MASTER_SLAVE -> {
                    val currentMaster = members.firstOrNull {
                        it.syncRole == SyncRole.MASTER && it.canBroadcastLocked()
                    }
                    mode = next
                    if (currentMaster == null) {
                        val candidate = available.first()
                        val promoted = candidate.copy(syncRole = SyncRole.MASTER)
                        entries[candidate.deviceId] = promoted
                        events += TerminalPoolEvent.Updated(promoted, "sync_master_auto")
                        notice = "${SyncModeMessages.MASTER_AUTO_PREFIX}${candidate.displayName}"
                        events += TerminalPoolEvent.Notice(candidate.deviceId, "sync_master_auto", notice)
                    }
                    events += TerminalPoolEvent.SyncModeChanged(next, notice)
                }
            }
            SyncModeSwitchResult.Ok(next, notice)
        }
        publish(events)
        return result
    }

    private fun TerminalEntry.canBroadcastLocked(): Boolean =
        sessionState == TerminalSessionState.ACTIVE && !security.restricted && syncRole != SyncRole.PAUSED

    /** 同步关闭后模式回到默认主从模式（全广播无主控，关闭时不允许残留全广播状态）。 */
    private fun resetModeLocked(events: MutableList<TerminalPoolEvent>) {
        if (mode != SyncBroadcastMode.MASTER_SLAVE) {
            mode = SyncBroadcastMode.MASTER_SLAVE
            events += TerminalPoolEvent.SyncModeChanged(SyncBroadcastMode.MASTER_SLAVE)
        }
    }

    /** 同步组成员（含已暂停成员），按展示顺序。 */
    fun syncMembers(): List<TerminalEntry> = synchronized(lock) {
        sortedLocked().filter { it.syncRole != SyncRole.NOT_IN_GROUP }
    }

    private fun sortedLocked(): List<TerminalEntry> =
        entries.values.sortedWith(compareBy<TerminalEntry> { it.order }.thenBy { it.addedAtMs }.thenBy { it.deviceId })

    private fun nextOrderLocked(): Int = (entries.values.maxOfOrNull { it.order } ?: -1) + 1

    /** 同步组不变式：成员必须 ACTIVE；组内有成员则必须有主控；已开启同步时人数不足 2 自动关闭。 */
    private fun normalizeSyncLocked(): List<TerminalPoolEvent> {
        val out = ArrayList<TerminalPoolEvent>()
        for (e in entries.values.toList()) {
            if (e.syncRole != SyncRole.NOT_IN_GROUP && (e.sessionState != TerminalSessionState.ACTIVE || e.security.restricted)) {
                val left = e.copy(syncRole = SyncRole.NOT_IN_GROUP)
                entries[e.deviceId] = left
                out += TerminalPoolEvent.Updated(left, "sync_removed")
            }
        }
        var members = sortedLocked().filter { it.syncRole != SyncRole.NOT_IN_GROUP }
        var autoMasterNotice: Pair<String, String>? = null
        if (mode == SyncBroadcastMode.MASTER_SLAVE) {
            if (members.isNotEmpty() && members.none { it.syncRole == SyncRole.MASTER }) {
                // FR-25/FR-26：只从可广播成员中改选主控，不能把已暂停成员提升为主控
                val candidate = members.firstOrNull { it.canBroadcastLocked() }
                if (candidate != null) {
                    val promoted = candidate.copy(syncRole = SyncRole.MASTER)
                    entries[candidate.deviceId] = promoted
                    out += TerminalPoolEvent.Updated(promoted, "sync_master_promoted")
                    if (syncOn) {
                        autoMasterNotice = candidate.deviceId to
                            "${SyncModeMessages.MASTER_AUTO_PREFIX}${candidate.displayName}"
                    }
                    members = sortedLocked().filter { it.syncRole != SyncRole.NOT_IN_GROUP }
                }
            }
        } else {
            // 全广播模式无主控概念：任何残留主控角色统一降为普通可广播成员
            members.filter { it.syncRole == SyncRole.MASTER }.forEach { master ->
                val demoted = master.copy(syncRole = SyncRole.SLAVE)
                entries[master.deviceId] = demoted
                out += TerminalPoolEvent.Updated(demoted, "sync_mode_slave")
            }
            if (members.any { it.syncRole == SyncRole.MASTER }) {
                members = sortedLocked().filter { it.syncRole != SyncRole.NOT_IN_GROUP }
            }
        }
        val broadcastable = members.count { it.canBroadcastLocked() }
        if (syncOn && (members.size < 2 || broadcastable == 0)) {
            val reason = if (members.size < 2) SYNC_NEED_TWO_MESSAGE else NO_BROADCASTABLE_MESSAGE
            for (m in members) {
                val left = m.copy(syncRole = SyncRole.NOT_IN_GROUP)
                entries[m.deviceId] = left
                out += TerminalPoolEvent.Updated(left, "sync_disabled")
            }
            syncOn = false
            resetModeLocked(out)
            out += TerminalPoolEvent.SyncDisabled(reason)
            out += TerminalPoolEvent.SyncEnabledChanged(false)
        } else if (autoMasterNotice != null) {
            // FR-26：主控离线/权限失效/移出分组后自动改选，必须给出用户可见提示
            out += TerminalPoolEvent.Notice(
                autoMasterNotice.first,
                "sync_master_auto",
                autoMasterNotice.second,
            )
        }
        return out
    }

    private fun saveLocked() {
        val existingIds = sortedLocked().map { it.deviceId }
        val ordered = (prefs.order + existingIds.filter { it !in prefs.order }).distinct()
        val currentAliases = entries.values.mapNotNull { e ->
            e.alias?.takeIf { it.isNotBlank() }?.let { e.deviceId to it }
        }.toMap()
        // 保留尚未重新加载的已保存终端偏好（重启后逐台加入时不能丢掉其余终端的顺序/别名）
        val pendingAliases = prefs.aliases.filterKeys { it !in entries }
        prefs = TerminalPrefs(
            layout = layoutMode,
            order = ordered,
            aliases = pendingAliases + currentAliases,
            qualityPriority = prefs.qualityPriority,
        )
        prefsStore?.save(prefs)
    }

    private fun publish(events: List<TerminalPoolEvent>) {
        if (events.isEmpty()) return
        val snapshot = listeners.toList()
        for (event in events) {
            for (listener in snapshot) runCatching { listener(event) }
        }
    }

    companion object {
        const val MAX_TERMINALS = 16
        const val MAX_SYNC_TERMINALS = 9
        const val POOL_FULL_MESSAGE = "最多管理 16 台终端，请先移除不用的设备"
        const val SYNC_FULL_MESSAGE = "最多同时同步 9 台终端，可分批同步"
        const val SYNC_NEED_TWO_MESSAGE = "至少选择 2 台已授权终端"
        const val NO_BROADCASTABLE_MESSAGE = "同步组已无可广播成员，已关闭同步"
        const val UNAUTHORIZED_IN_GROUP_MESSAGE = "存在未授权终端，无法开启同步"

        /** 会话/授权态合法迁移表；任何跨过授权步骤（如 READ_ONLY→ACTIVE）的迁移都拒绝。 */
        fun canTransition(from: TerminalSessionState, to: TerminalSessionState): Boolean = when (from) {
            TerminalSessionState.DISCONNECTED -> to == TerminalSessionState.CONNECTING
            TerminalSessionState.CONNECTING ->
                to == TerminalSessionState.READ_ONLY || to == TerminalSessionState.OFFLINE || to == TerminalSessionState.AUTH_INVALID
            TerminalSessionState.READ_ONLY ->
                to == TerminalSessionState.REQUESTING || to == TerminalSessionState.OFFLINE || to == TerminalSessionState.AUTH_INVALID
            TerminalSessionState.REQUESTING ->
                to == TerminalSessionState.ACTIVE || to == TerminalSessionState.READ_ONLY ||
                    to == TerminalSessionState.OFFLINE || to == TerminalSessionState.AUTH_INVALID
            TerminalSessionState.ACTIVE ->
                to == TerminalSessionState.READ_ONLY || to == TerminalSessionState.OFFLINE || to == TerminalSessionState.AUTH_INVALID
            TerminalSessionState.AUTH_INVALID ->
                to == TerminalSessionState.CONNECTING || to == TerminalSessionState.OFFLINE
            TerminalSessionState.OFFLINE -> to == TerminalSessionState.CONNECTING
        }
    }
}