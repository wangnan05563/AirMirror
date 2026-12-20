package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.Handshake
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import javax.swing.JMenuItem
import javax.swing.SwingUtilities

/** FR-21 / AC-11：批量任务执行期间暂停手势广播、锁定同步配置，结束后按启动状态恢复或保持关闭。 */
class BatchSyncExclusionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        override val peerCapabilities: Int = Handshake.Capability.MULTI_SYNC_V1
        override fun send(bytes: ByteArray): Boolean {
            sent += bytes
            return true
        }
        override fun close() = Unit
    }

    private fun desc(i: Int) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
        androidVersion = "Android 14",
        source = TerminalSource.PAIRED,
    )

    private data class Fixture(
        val pool: TerminalPoolModel,
        val manager: TerminalSessionManager,
        val transports: Map<String, FakeTransport>,
        val requestIds: MutableMap<String, String>,
    ) {
        fun authorize(deviceId: String) {
            assertTrue(manager.requestControl(deviceId))
            val sent = transports.getValue(deviceId).sent
            val request = ControlPacketCodec.decode(sent.last())!!
            requestIds[deviceId] = request.requestId
            val allow = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_RESULT,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = request.requestId,
                nonce = "nonce-0123456789ab",
                allow = true,
                reason = "ok",
            ).encode()
            assertTrue(manager.handleControlPayload(deviceId, allow))
            assertEquals(TerminalSessionState.ACTIVE, pool.get(deviceId)?.sessionState)
        }

        fun inputPackets(deviceId: String): List<ControlPacketCodec.Packet> =
            packets(deviceId).filter { it.op == ControlPacketCodec.OP_INPUT }

        fun syncStatePackets(deviceId: String): List<ControlPacketCodec.Packet> =
            packets(deviceId).filter { it.op == ControlPacketCodec.OP_SYNC_STATE }

        private fun packets(deviceId: String): List<ControlPacketCodec.Packet> =
            transports.getValue(deviceId).sent
                .mapNotNull { runCatching { ControlPacketCodec.decode(it) }.getOrNull() }

        fun sendStat(deviceId: String, seq: Long, injected: Long = 1L) {
            val payload = ControlPacketCodec.Packet(
                op = ControlPacketCodec.OP_STATS,
                direction = ControlPacketCodec.Direction.P2A,
                requestId = requestIds.getValue(deviceId),
                seq = seq,
                injected = injected,
                latencyMs = 5L,
            ).encode()
            assertTrue(manager.handleControlPayload(deviceId, payload))
        }

        fun ackLastTap(deviceId: String) {
            val tapPackets = inputPackets(deviceId).takeLast(2)
            assertEquals("一次点击应产生 DOWN+UP 两个 INPUT 包", 2, tapPackets.size)
            tapPackets.map { it.seq!! }.forEach { sendStat(deviceId, it) }
        }

        fun enableSync(deviceCount: Int) {
            for (i in 1..deviceCount) {
                val result = pool.joinSync("dev-$i", asMaster = i == 1)
                assertTrue(result is SyncMembershipResult.Ok)
            }
            val toggled = pool.setSyncEnabled(true)
            assertTrue(toggled is SyncToggleResult.Ok && toggled.enabled)
        }
    }

    private fun fixture(deviceCount: Int, tag: String): Fixture {
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "batch-sync-$tag.json").toPath(), nowMs = { 1_000L })
        val transports = LinkedHashMap<String, FakeTransport>()
        for (i in 1..deviceCount) {
            assertTrue(pool.add(desc(i)) is AddTerminalResult.Added)
            transports["dev-$i"] = FakeTransport()
        }
        var requestCounter = 0
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> transports.getValue(entry.deviceId) },
            newRequestId = { "req-${++requestCounter}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowNs = { 0L },
            nowMs = { 1_000L },
        )
        assertTrue(manager.connectAll().values.all { it is SessionConnectResult.Connected })
        val f = Fixture(pool, manager, transports, LinkedHashMap())
        for (i in 1..deviceCount) f.authorize("dev-$i")
        return f
    }

    private fun sample(x: Double, y: Double, atMs: Long) = PointerSample(x, y, x * 100, y * 100, atMs)

    @Test
    fun `batch task pauses enabled sync, locks all sync config and resumes after finish - FR21`() {
        val f = fixture(3, "enabled-pure")
        f.enableSync(3)
        val events = ArrayList<TerminalPoolEvent>()
        f.pool.addListener { events += it }

        val pausedSync = f.pool.beginBatchTask()
        assertTrue("启动时同步开启应返回 true", pausedSync)
        assertTrue(f.pool.batchTaskActive)
        assertTrue(f.pool.syncEnabled)
        assertTrue(f.pool.syncPausedForBatch)
        assertFalse(f.pool.syncBroadcastActive)
        assertTrue(events.filterIsInstance<TerminalPoolEvent.BatchSyncLockChanged>().any { it.active && it.pausedSync })

        val toggle = SyncUiFormatter.toggleState(f.pool)
        assertFalse("批量期间同步开关禁用", toggle.canToggle)
        assertTrue("同步开关保持开启", toggle.enabled)
        assertEquals(SyncUiFormatter.SYNC_ON_SUFFIX, toggle.stateLabel)
        assertTrue(toggle.tooltip!!.contains("同步配置已锁定"))
        assertEquals(BatchSyncMessages.PAUSED_STATUS, SyncUiFormatter.statusText(f.pool, f.pool.syncMode))
        val selector = SyncUiFormatter.modeSelector(f.pool)
        assertFalse(selector.enabled)
        assertEquals(BatchSyncMessages.MODE_LOCKED, selector.tooltip)
        assertTrue(SyncUiFormatter.rows(f.pool).all { !it.checkEnabled && it.disabledReason == BatchSyncMessages.LOCKED })
        assertEquals(BatchSyncMessages.LOCKED, SyncUiFormatter.setMasterBlockReason(f.pool, "dev-2"))
        assertEquals(BatchSyncMessages.LOCKED, SyncUiFormatter.pauseBlockReason(f.pool, "dev-2"))
        assertEquals(BatchSyncMessages.LOCKED, SyncUiFormatter.resumeBlockReason(f.pool, "dev-2"))

        val modeBefore = f.pool.syncMode
        val disable = f.pool.setSyncEnabled(false)
        assertTrue(disable is SyncToggleResult.Rejected && disable.reason == BatchSyncMessages.LOCKED)
        assertTrue(f.pool.syncEnabled)
        val enable = f.pool.setSyncEnabled(true)
        assertTrue(enable is SyncToggleResult.Rejected && enable.reason == BatchSyncMessages.LOCKED)
        val modeSwitch = f.pool.setSyncMode(SyncBroadcastMode.ALL_BROADCAST)
        assertTrue(modeSwitch is SyncModeSwitchResult.Rejected && modeSwitch.reason == BatchSyncMessages.MODE_LOCKED)
        assertEquals(modeBefore, f.pool.syncMode)
        val join = f.pool.joinSync("dev-3")
        assertTrue(join is SyncMembershipResult.Rejected && join.reason == BatchSyncMessages.LOCKED)
        assertFalse(f.pool.leaveSync("dev-2"))
        assertEquals(SyncRole.SLAVE, f.pool.get("dev-2")?.syncRole)
        val pause = f.pool.pauseSyncDetailed("dev-2")
        assertTrue(pause is SyncPauseResult.Rejected && pause.reason == BatchSyncMessages.LOCKED)
        assertEquals(SyncRole.SLAVE, f.pool.get("dev-2")?.syncRole)
        val resume = f.pool.resumeSyncDetailed("dev-2")
        assertTrue(resume is SyncPauseResult.Rejected && resume.reason == BatchSyncMessages.LOCKED)
        val autoPause = f.pool.autoPauseLagging("dev-2")
        assertTrue(autoPause is SyncPauseResult.Rejected && autoPause.reason == BatchSyncMessages.LOCKED)
        assertEquals(SyncRole.SLAVE, f.pool.get("dev-2")?.syncRole)
        val master = f.pool.setMasterDetailed("dev-2")
        assertTrue(master is SyncMasterSwitchResult.Rejected && master.reason == BatchSyncMessages.LOCKED)
        assertEquals(SyncRole.MASTER, f.pool.get("dev-1")?.syncRole)

        assertTrue("同步开关仍开启时结束应恢复广播", f.pool.endBatchTask())
        assertFalse(f.pool.batchTaskActive)
        assertTrue(f.pool.syncEnabled)
        assertFalse(f.pool.syncPausedForBatch)
        assertTrue(f.pool.syncBroadcastActive)
        assertTrue(SyncUiFormatter.toggleState(f.pool).canToggle)
        assertTrue(SyncUiFormatter.statusText(f.pool, f.pool.syncMode).startsWith("同步中"))
        assertTrue(f.pool.joinSync("dev-3") is SyncMembershipResult.Ok)
        assertTrue(events.filterIsInstance<TerminalPoolEvent.BatchSyncLockChanged>().any { !it.active && it.pausedSync })
    }

    @Test
    fun `batch task keeps sync off when it started off and never auto-enables - FR21`() {
        val f = fixture(2, "off-pure")
        // 同步组已勾选但同步开关本就关闭：批量任务期间锁定配置，结束后必须保持关闭。
        assertTrue(f.pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(f.pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertFalse(f.pool.syncEnabled)

        val pausedSync = f.pool.beginBatchTask()
        assertFalse(pausedSync)
        assertTrue(f.pool.batchTaskActive)
        assertFalse(f.pool.syncEnabled)
        assertFalse(f.pool.syncPausedForBatch)
        assertFalse(f.pool.syncBroadcastActive)
        val toggle = SyncUiFormatter.toggleState(f.pool)
        assertFalse(toggle.canToggle)
        assertFalse(toggle.enabled)
        assertEquals(SyncUiFormatter.SYNC_OFF_SUFFIX, toggle.stateLabel)
        assertTrue(toggle.tooltip!!.contains("同步配置已锁定"))
        assertFalse(SyncUiFormatter.statusText(f.pool, f.pool.syncMode).contains("同步中"))
        assertTrue(f.pool.setSyncEnabled(true) is SyncToggleResult.Rejected)

        assertFalse("启动时同步关闭，结束不得自动开启同步", f.pool.endBatchTask())
        assertFalse(f.pool.batchTaskActive)
        assertFalse(f.pool.syncEnabled)
        assertFalse(f.pool.syncPausedForBatch)
        assertFalse(f.pool.syncBroadcastActive)
        assertFalse(SyncUiFormatter.statusText(f.pool, f.pool.syncMode).contains("已恢复"))
    }

    @Test
    fun `grid and tab gestures are blocked during batch and broadcast again after finish - FR21`() {
        val f = fixture(3, "gestures")
        f.enableSync(3)
        val notices = ArrayList<String>()
        val gestures = BroadcastGestureController(f.pool, f.manager, onNotice = { notices += it })
        val tabSync = TabSyncController(f.pool, f.manager, onNotice = { notices += it })
        try {
            // 前置：批量外可广播
            assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, gestures.pointerDown("dev-1", sample(0.2, 0.2, 1_000L)).outcome)
            gestures.cancelActive()
            val countBefore = listOf("dev-1", "dev-2", "dev-3").associateWith { f.inputPackets(it).size }

            assertTrue(f.pool.beginBatchTask())
            // 立即收口后的任何网格手势/滚轮/导航键均不发送
            val blockedDown = gestures.pointerDown("dev-1", sample(0.5, 0.5, 2_000L))
            assertEquals(BroadcastOutcome.IGNORED_BUSY, blockedDown.outcome)
            assertFalse(blockedDown.localExecuted)
            assertTrue(blockedDown.broadcastTargets.isEmpty())
            assertTrue(blockedDown.delivered.isEmpty())
            assertEquals(BatchSyncMessages.GESTURE_BLOCKED, blockedDown.notice)
            val blockedScroll = gestures.scroll("dev-1", 120, 2_100L)
            assertEquals(BroadcastOutcome.IGNORED_BUSY, blockedScroll.outcome)
            assertFalse(blockedScroll.localExecuted)
            val blockedGlobal = gestures.global("dev-1", ControlPacketCodec.InputAction.HOME, 2_200L)
            assertEquals(BroadcastOutcome.IGNORED_BUSY, blockedGlobal.outcome)
            assertFalse(blockedGlobal.localExecuted)

            // 单屏 Tab 路由同样全部拦截（本机与广播目标均不发送）
            val tabTap = tabSync.tap(0.3, 0.3, 10L)
            assertEquals(SyncDispatchOutcome.BLOCKED_BATCH, tabTap.outcome)
            assertFalse(tabTap.localExecuted)
            assertTrue(tabTap.delivered.isEmpty())
            assertEquals(BatchSyncMessages.GESTURE_BLOCKED, tabTap.notice)
            val tabDrag = tabSync.drag(listOf(0.1 to 0.1, 0.2 to 0.2), 11L)
            assertEquals(SyncDispatchOutcome.BLOCKED_BATCH, tabDrag.outcome)
            val tabLong = tabSync.longPress(0.4, 0.4, 12L)
            assertEquals(SyncDispatchOutcome.BLOCKED_BATCH, tabLong.outcome)
            val tabScroll = tabSync.scroll(2, 13L)
            assertEquals(SyncDispatchOutcome.BLOCKED_BATCH, tabScroll.outcome)
            val tabGlobal = tabSync.global(ControlPacketCodec.InputAction.BACK, 14L)
            assertEquals(SyncDispatchOutcome.BLOCKED_BATCH, tabGlobal.outcome)
            for (id in listOf("dev-1", "dev-2", "dev-3")) {
                assertEquals("批量任务期间不得发送任何手势 INPUT 包：$id", countBefore.getValue(id), f.inputPackets(id).size)
            }
            assertTrue(notices.count { it == BatchSyncMessages.GESTURE_BLOCKED } >= 2)

            // 暂停期间对端 sync_state 为 active=0（同步开关仍保持开启）
            f.manager.notifySyncState()
            assertEquals(false, f.syncStatePackets("dev-1").last().syncActive)
            assertTrue(f.pool.syncEnabled)

            // 结束后恢复广播，手势重新下发
            assertTrue(f.pool.endBatchTask())
            val afterDown = gestures.pointerDown("dev-1", sample(0.6, 0.6, 3_000L))
            assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, afterDown.outcome)
            assertTrue(afterDown.broadcastTargets.isNotEmpty())
            gestures.cancelActive()
            val afterTap = tabSync.tap(0.3, 0.3, 20L)
            assertEquals(SyncDispatchOutcome.LOCAL_AND_BROADCAST, afterTap.outcome)
            f.manager.notifySyncState()
            assertEquals(true, f.syncStatePackets("dev-1").last().syncActive)
        } finally {
            gestures.dispose()
        }
    }

    private fun finishBatch(view: MultiTerminalWorkspaceView, f: Fixture, devices: List<String>, startMs: Long) {
        var now = startMs + 100L
        for (dev in devices) {
            f.ackLastTap(dev)
            view.runBatchTick(now)
            now += 600L
            view.runBatchTick(now)
            f.ackLastTap(dev)
            now += 100L
            view.runBatchTick(now)
            now += 100L
        }
        SwingUtilities.invokeAndWait { }
        assertFalse(view.batchRunner!!.isRunning)
    }

    @Test
    fun `workspace locks sync controls and gestures during batch and restores sync after finish - FR21`() {
        assumeFalse("批量同步排斥集成测试需要图形环境", GraphicsEnvironment.isHeadless())
        val f = fixture(3, "workspace-on")
        f.enableSync(3)
        val notices = ArrayList<String>()
        val gestures = BroadcastGestureController(f.pool, f.manager, onNotice = { notices += it })
        val view = MultiTerminalWorkspaceView(
            pool = f.pool,
            sessionManager = f.manager,
            gestureController = gestures,
            onSyncNotice = { notices += it },
        )
        var confirm: BatchCheckinConfirmDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                assertEquals("同步中 · 共 3 台 · 主控：终端1 · 主从模式", view.syncStatusLabel.text)
                assertTrue(view.syncStatusBar.isVisible)
                assertTrue(view.syncToggleButton.isEnabled)
                confirm = view.buildBatchCheckinDialog()
                confirm!!.targetChecks.values.forEach { check -> if (!check.isSelected) check.doClick() }
                confirm!!.start()
            }
            val startMs = System.currentTimeMillis()
            assertTrue(f.pool.batchTaskActive)
            assertTrue(f.pool.syncEnabled)
            assertTrue(f.pool.syncPausedForBatch)
            assertEquals(true, view.lastBatchSyncPausedAtStart)
            assertNotNull(view.lastBatchProgressDialog)
            assertEquals(listOf("dev-1", "dev-2", "dev-3"), view.lastBatchStartTargets)

            SwingUtilities.invokeAndWait {
                assertTrue(view.syncStatusBar.isVisible)
                assertEquals(BatchSyncMessages.PAUSED_STATUS, view.syncStatusLabel.text)
                assertTrue(view.syncToggleButton.isSelected)
                assertFalse(view.syncToggleButton.isEnabled)
                assertTrue(view.syncToggleButton.toolTipText.contains("同步配置已锁定"))
                assertEquals(SyncUiFormatter.SYNC_ON_SUFFIX, view.syncStateLabel.text)
                assertTrue(view.syncModeButtons.values.all { !it.isEnabled })
                assertTrue(view.syncModeButtons.values.all { it.toolTipText == BatchSyncMessages.MODE_LOCKED })
                assertFalse(view.stopSyncButton.isEnabled)
                assertTrue(view.stopSyncButton.toolTipText.contains("同步配置已锁定"))
                assertFalse(view.batchCheckinButton.isEnabled)
                assertTrue(view.syncGroupPanel.rowsModel.all { !it.checkEnabled && it.disabledReason == BatchSyncMessages.LOCKED })
                assertTrue(view.syncGroupPanel.checkBoxes.values.all { !it.isEnabled })
                assertTrue(view.syncGroupPanel.checkBoxes.values.all { it.toolTipText.contains("同步配置已锁定") })
                assertTrue(view.syncGroupPanel.pauseButtons.values.all { !it.isEnabled })
                assertTrue(view.syncGroupPanel.pauseButtons.values.all { it.toolTipText.contains("同步配置已锁定") })

                // 直接调用 UI 操作也必须被拒绝并提示
                assertFalse(view.stopSyncFromUi())
                assertTrue(f.pool.syncEnabled)
                assertTrue(view.lastSyncNotice!!.contains("同步配置已锁定"))
                val pause = view.pauseSyncFromUi("dev-2")
                assertTrue(pause is SyncPauseResult.Rejected && pause.reason == BatchSyncMessages.LOCKED)
                assertEquals(SyncRole.SLAVE, f.pool.get("dev-2")?.syncRole)
                val resume = view.resumeSyncFromUi("dev-2")
                assertTrue(resume is SyncPauseResult.Rejected && resume.reason == BatchSyncMessages.LOCKED)
                val master = view.setMasterFromUi("dev-2")
                assertTrue(master is SyncMasterSwitchResult.Rejected && master.reason == BatchSyncMessages.LOCKED)
                assertEquals(SyncRole.MASTER, f.pool.get("dev-1")?.syncRole)

                val menu = view.buildTileMenu("dev-2")!!
                val items = menu.components.filterIsInstance<JMenuItem>()
                val setMasterItem = items.first { it.name == "tile-menu-set-master-dev-2" }
                assertFalse(setMasterItem.isEnabled)
                assertTrue(setMasterItem.toolTipText.contains("同步配置已锁定"))
                val pauseItem = items.first { it.name == "tile-menu-pause-dev-2" }
                assertFalse(pauseItem.isEnabled)
                assertTrue(pauseItem.toolTipText.contains("同步配置已锁定"))
            }

            val inputsBeforeGesture = listOf("dev-1", "dev-2", "dev-3").associateWith { f.inputPackets(it).size }
            val gesture = gestures.pointerDown("dev-1", sample(0.5, 0.5, 4_000L))
            assertEquals(BroadcastOutcome.IGNORED_BUSY, gesture.outcome)
            assertFalse(gesture.localExecuted)
            assertTrue(gesture.broadcastTargets.isEmpty())
            assertEquals(BatchSyncMessages.GESTURE_BLOCKED, gesture.notice)
            for (id in listOf("dev-1", "dev-2", "dev-3")) {
                assertEquals("批量任务中手势不得产生 INPUT：$id", inputsBeforeGesture.getValue(id), f.inputPackets(id).size)
            }
            assertEquals(false, f.syncStatePackets("dev-2").last().syncActive)

            finishBatch(view, f, listOf("dev-1", "dev-2", "dev-3"), startMs)

            assertFalse(f.pool.batchTaskActive)
            assertTrue(f.pool.syncEnabled)
            assertTrue(f.pool.syncBroadcastActive)
            assertEquals(true, view.lastBatchSyncResumed)
            assertEquals(BatchSyncMessages.RESUMED_NOTICE, view.lastSyncNotice)
            assertTrue("结束后必须提示同步广播已恢复", notices.contains(BatchSyncMessages.RESUMED_NOTICE))
            assertNotNull(view.lastBatchResultDialog)
            SwingUtilities.invokeAndWait {
                assertTrue(view.syncStatusBar.isVisible)
                assertTrue(view.syncStatusLabel.text.startsWith("同步中"))
                assertTrue(view.syncToggleButton.isEnabled)
                assertTrue(view.syncToggleButton.isSelected)
                assertTrue(view.syncModeButtons.values.any { it.isEnabled })
                assertTrue(view.stopSyncButton.isEnabled)
                assertTrue(view.batchCheckinButton.isEnabled)
                assertTrue(view.syncGroupPanel.rowsModel.all { it.checkEnabled })
                assertTrue(view.syncGroupPanel.checkBoxes.values.all { it.isEnabled })
                assertEquals(BatchSyncMessages.RESUMED_NOTICE, view.syncGroupPanel.noticeLabel.text)
            }
            assertEquals(true, f.syncStatePackets("dev-2").last().syncActive)
            val resumedGesture = gestures.pointerDown("dev-1", sample(0.5, 0.5, 5_000L))
            assertEquals(BroadcastOutcome.ACCEPTED_BROADCAST, resumedGesture.outcome)
            gestures.cancelActive()
            assertTrue(view.lastBatchProgressDialog?.isVisible != true)
        } finally {
            SwingUtilities.invokeAndWait {
                view.lastBatchProgressDialog?.dispose()
                view.lastBatchResultDialog?.dispose()
                confirm?.dispose()
            }
            gestures.dispose()
            view.removeAll()
        }
    }

    @Test
    fun `workspace keeps sync off after batch when sync was off at start and never claims restored - FR21`() {
        assumeFalse("批量同步关闭保持集成测试需要图形环境", GraphicsEnvironment.isHeadless())
        // 两台 ACTIVE 终端已入同步组但同步开关关闭；本次仅选 dev-1 批量签到
        val f = fixture(2, "workspace-off")
        assertTrue(f.pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(f.pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        val notices = ArrayList<String>()
        val gestures = BroadcastGestureController(f.pool, f.manager, onNotice = { notices += it })
        val view = MultiTerminalWorkspaceView(
            pool = f.pool,
            sessionManager = f.manager,
            gestureController = gestures,
            onSyncNotice = { notices += it },
        )
        var confirm: BatchCheckinConfirmDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                confirm = view.buildBatchCheckinDialog()
                confirm!!.targetChecks.forEach { (deviceId, check) ->
                    val shouldSelect = deviceId == "dev-1"
                    if (check.isSelected != shouldSelect) check.doClick()
                }
                confirm!!.start()
            }
            val startMs = System.currentTimeMillis()
            assertEquals(listOf("dev-1"), view.lastBatchStartTargets)
            assertTrue(f.pool.batchTaskActive)
            assertFalse(f.pool.syncEnabled)
            assertEquals(false, view.lastBatchSyncPausedAtStart)
            SwingUtilities.invokeAndWait {
                assertFalse("启动时同步关闭则状态条不显示", view.syncStatusBar.isVisible)
                assertFalse(view.syncToggleButton.isSelected)
                assertFalse(view.syncToggleButton.isEnabled)
                assertTrue(view.syncToggleButton.toolTipText.contains("同步配置已锁定"))
                assertFalse(view.stopSyncButton.isEnabled)
                assertFalse(view.batchCheckinButton.isEnabled)
            }
            finishBatch(view, f, listOf("dev-1"), startMs)
            assertFalse(f.pool.batchTaskActive)
            assertFalse("批量结束后不得自动开启同步", f.pool.syncEnabled)
            assertFalse(f.pool.syncPausedForBatch)
            assertEquals(false, view.lastBatchSyncResumed)
            assertEquals(BatchSyncMessages.KEPT_OFF_NOTICE, view.lastSyncNotice)
            assertFalse(view.lastSyncNotice!!.contains("已恢复"))
            assertFalse(notices.any { it.contains("已恢复") })
            assertTrue(notices.contains(BatchSyncMessages.KEPT_OFF_NOTICE))
            SwingUtilities.invokeAndWait {
                assertFalse(view.syncStatusBar.isVisible)
                assertFalse(view.syncToggleButton.isSelected)
                assertTrue("批量结束后解除锁定，2 台可用终端满足同步开启前置", view.syncToggleButton.isEnabled)
                assertEquals("开启同步操作", view.syncToggleButton.toolTipText)
                assertTrue(view.stopSyncButton.isEnabled)
                assertTrue(view.batchCheckinButton.isEnabled)
                assertEquals(BatchSyncMessages.KEPT_OFF_NOTICE, view.syncGroupPanel.noticeLabel.text)
            }
        } finally {
            SwingUtilities.invokeAndWait {
                view.lastBatchProgressDialog?.dispose()
                view.lastBatchResultDialog?.dispose()
                confirm?.dispose()
            }
            gestures.dispose()
            view.removeAll()
        }
    }
}