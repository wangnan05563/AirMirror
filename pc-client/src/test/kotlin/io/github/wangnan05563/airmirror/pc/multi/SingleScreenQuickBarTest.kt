package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

class SingleScreenQuickBarTest {

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        var closed = false
        override fun send(bytes: ByteArray): Boolean {
            if (closed) return false
            sent += bytes
            return true
        }
        override fun close() {
            closed = true
        }
    }

    private class Fixture(
        val pool: TerminalPoolModel,
        val manager: TerminalSessionManager,
        val transports: Map<String, FakeTransport>,
        val layout: WorkspaceLayoutController,
    )

    private fun desc(i: Int) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
        androidVersion = "Android 14",
        source = TerminalSource.PAIRED,
        security = TerminalSecurity.SECURE,
    )

    private fun packet(transport: FakeTransport, index: Int = transport.sent.lastIndex): ControlPacketCodec.Packet =
        ControlPacketCodec.decode(transport.sent[index])!!

    private fun allowPayload(requestId: String, nonce: String): ByteArray =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            nonce = nonce,
            allow = true,
            reason = "ok",
        ).encode()

    private fun fixture(count: Int = 4, groupCount: Int = 3): Fixture {
        val pool = TerminalPoolModel(prefsFile = null, nowMs = { 1_000L })
        repeat(count) { pool.add(desc(it + 1)) }
        val transports = LinkedHashMap<String, FakeTransport>()
        var seq = 0
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newRequestId = { "req-${++seq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
        )
        manager.connectAll()
        for (i in 1..count) {
            val id = "dev-$i"
            assertTrue(manager.requestControl(id))
            val request = packet(transports[id]!!)
            assertEquals(ControlPacketCodec.OP_REQUEST, request.op)
            assertTrue(manager.handleControlPayload(id, allowPayload(request.requestId, request.nonce)))
            assertEquals(TerminalSessionState.ACTIVE, manager.session(id)?.state)
        }
        pool.setLayout(LayoutMode.SINGLE_TAB)
        val layout = WorkspaceLayoutController(pool)
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        for (i in 2..groupCount) {
            assertTrue(pool.joinSync("dev-$i") is SyncMembershipResult.Ok)
        }
        val enabled = pool.setSyncEnabled(true)
        assertTrue(enabled is SyncToggleResult.Ok)
        assertTrue((enabled as SyncToggleResult.Ok).enabled)
        return Fixture(pool, manager, transports, layout)
    }

    private fun onEdt(block: () -> Unit) {
        if (SwingUtilities.isEventDispatchThread()) block() else SwingUtilities.invokeAndWait(block)
    }

    @Test
    fun `quick action bar exposes back home recents and cycles auto hd flow - FR-12`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = TerminalPoolModel(prefsFile = null)
        repeat(2) { pool.add(desc(it + 1)) }
        val controller = WorkspaceLayoutController(pool)
        assertTrue(controller.setLayout(LayoutMode.SINGLE_TAB))
        val received = ArrayList<ControlPacketCodec.InputAction>()
        lateinit var view: SingleScreenTabView
        onEdt {
            view = SingleScreenTabView(pool, controller, onQuickAction = { received += it })
            view.refresh()
            assertEquals("single-tab-quick-actions", view.quickActionBar.name)
            assertEquals(
                listOf("返回 Back", "主页 Home", "最近任务 Recents", "画质：自动"),
                view.quickActionBar.components.filterIsInstance<javax.swing.JButton>().map { it.text },
            )
            assertEquals("single-tab-back", view.backButton.name)
            assertEquals("single-tab-home", view.homeButton.name)
            assertEquals("single-tab-recents", view.recentsButton.name)
            assertEquals("single-tab-quality", view.qualityButton.name)
            assertTrue(view.backButton.isEnabled && view.homeButton.isEnabled && view.recentsButton.isEnabled)

            // 未注入同步控制器时，快捷导航点击交给宿主回调（单机发送入口由上层接线）。
            view.backButton.doClick()
            view.homeButton.doClick()
            view.recentsButton.doClick()
            assertEquals(
                listOf(
                    ControlPacketCodec.InputAction.BACK,
                    ControlPacketCodec.InputAction.HOME,
                    ControlPacketCodec.InputAction.RECENTS,
                ),
                received,
            )

            // 画质按钮按 Demo 顺序循环，并同步到单屏画质计划。
            assertEquals(SingleScreenQuality.AUTO, view.currentQuality)
            view.qualityButton.doClick()
            assertEquals(SingleScreenQuality.HD, view.currentQuality)
            assertEquals("画质：高清 1080p", view.qualityButton.text)
            assertEquals(1920, controller.qualityPlan(focusedId = "dev-1")["dev-1"]?.width)
            view.qualityButton.doClick()
            assertEquals(SingleScreenQuality.FLOW, view.currentQuality)
            assertEquals("画质：流畅 480p", view.qualityButton.text)
            assertEquals(854, controller.qualityPlan(focusedId = "dev-1")["dev-1"]?.width)
            view.qualityButton.doClick()
            assertEquals(SingleScreenQuality.AUTO, view.currentQuality)
            assertEquals("画质：自动", view.qualityButton.text)
            assertEquals(1920, controller.qualityPlan(focusedId = "dev-1")["dev-1"]?.width)

            // Tab 切换刷新后快捷条保留当前画质与按钮结构。
            view.qualityButton.doClick()
            assertTrue(controller.selectTab("dev-2"))
            view.refresh()
            assertEquals("画质：高清 1080p", view.qualityButton.text)
            assertEquals(4, view.quickActionBar.components.size)
        }
    }

    @Test
    fun `quick nav broadcasts back home recents to sync group members like gestures - FR-12 FR-11`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val f = fixture()
        assertTrue(f.layout.selectTab("dev-1"))
        val sync = TabSyncController(f.pool, f.manager, layoutController = f.layout)
        lateinit var view: SingleScreenTabView
        onEdt {
            view = SingleScreenTabView(f.pool, f.layout, syncController = sync)
            view.refresh()
            var previous = f.transports.mapValues { it.value.sent.size }

            for (action in listOf(
                ControlPacketCodec.InputAction.BACK,
                ControlPacketCodec.InputAction.HOME,
                ControlPacketCodec.InputAction.RECENTS,
            )) {
                val result = view.performQuickNav(action)!!
                assertEquals(SyncDispatchOutcome.LOCAL_AND_BROADCAST, result.outcome)
                assertEquals("dev-1", result.sourceId)
                assertEquals(SyncRole.MASTER, result.sourceRole)
                assertEquals(listOf("dev-2", "dev-3"), result.broadcastTargets)
                assertEquals(listOf("dev-2", "dev-3"), result.delivered)
                assertTrue(result.localExecuted)
                assertFalse(view.syncNoticeLabel.isVisible)

                val current = f.transports.mapValues { it.value.sent.size }
                val sourceDelta = current.getValue("dev-1") - previous.getValue("dev-1")
                assertTrue("navigation must emit a packet", sourceDelta > 0)
                assertEquals(sourceDelta, current.getValue("dev-2") - previous.getValue("dev-2"))
                assertEquals(sourceDelta, current.getValue("dev-3") - previous.getValue("dev-3"))
                assertEquals(previous.getValue("dev-4"), current.getValue("dev-4"))
                for (id in listOf("dev-1", "dev-2", "dev-3")) {
                    val last = packet(f.transports[id]!!)
                    assertEquals(ControlPacketCodec.OP_INPUT, last.op)
                    assertEquals(ControlPacketCodec.InputKind.GLOBAL, last.kind)
                    assertEquals(action, last.action)
                }
                previous = current
            }
        }
    }

    @Test
    fun `quick nav blocks slave and keeps paused or not-in-group tabs local only - FR-12 FR-11`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val f = fixture()
        val sync = TabSyncController(f.pool, f.manager, layoutController = f.layout)
        lateinit var view: SingleScreenTabView
        onEdt {
            view = SingleScreenTabView(f.pool, f.layout, syncController = sync)
            view.refresh()

            // 主从模式下从控 Tab 发起导航：提示且本机/其它终端均不发送。
            assertTrue(f.layout.selectTab("dev-2"))
            view.refresh()
            val blockedBefore = f.transports.mapValues { it.value.sent.size }
            val blocked = view.performQuickNav(ControlPacketCodec.InputAction.HOME)!!
            assertEquals(SyncDispatchOutcome.BLOCKED_SLAVE, blocked.outcome)
            assertFalse(blocked.localExecuted)
            assertEquals(TabSyncController.SLAVE_BLOCKED_MESSAGE, blocked.notice)
            assertTrue(view.syncNoticeLabel.isVisible)
            assertEquals(TabSyncController.SLAVE_BLOCKED_MESSAGE, view.syncNoticeLabel.text)
            for ((id, transport) in f.transports) {
                assertEquals("$id must not receive blocked nav", blockedBefore[id], transport.sent.size)
            }

            // 暂停同步的 Tab：仅本机执行、不广播并提示。
            assertTrue(f.pool.pauseSync("dev-3"))
            assertTrue(f.layout.selectTab("dev-3"))
            view.refresh()
            val pausedBefore = f.transports.mapValues { it.value.sent.size }
            val paused = view.performQuickNav(ControlPacketCodec.InputAction.RECENTS)!!
            assertEquals(SyncDispatchOutcome.LOCAL_ONLY, paused.outcome)
            assertTrue(paused.localExecuted)
            assertTrue(paused.broadcastTargets.isEmpty())
            assertTrue(paused.delivered.isEmpty())
            assertEquals(TabSyncController.PAUSED_LOCAL_ONLY_MESSAGE, paused.notice)
            assertTrue(view.syncNoticeLabel.isVisible)
            val pausedAfter = f.transports.mapValues { it.value.sent.size }
            assertTrue(pausedAfter.getValue("dev-3") > pausedBefore.getValue("dev-3"))
            for (id in listOf("dev-1", "dev-2", "dev-4")) {
                assertEquals(pausedBefore.getValue(id), pausedAfter.getValue(id))
            }
            val pausedPacket = packet(f.transports["dev-3"]!!)
            assertEquals(ControlPacketCodec.InputKind.GLOBAL, pausedPacket.kind)
            assertEquals(ControlPacketCodec.InputAction.RECENTS, pausedPacket.action)

            // 未入组 Tab：仅本机执行、不广播并提示。
            assertTrue(f.layout.selectTab("dev-4"))
            view.refresh()
            val localBefore = f.transports.mapValues { it.value.sent.size }
            val local = view.performQuickNav(ControlPacketCodec.InputAction.BACK)!!
            assertEquals(SyncDispatchOutcome.LOCAL_ONLY, local.outcome)
            assertTrue(local.localExecuted)
            assertTrue(local.broadcastTargets.isEmpty())
            assertEquals(TabSyncController.NOT_IN_GROUP_LOCAL_ONLY_MESSAGE, local.notice)
            assertTrue(view.syncNoticeLabel.isVisible)
            val localAfter = f.transports.mapValues { it.value.sent.size }
            assertTrue(localAfter.getValue("dev-4") > localBefore.getValue("dev-4"))
            for (id in listOf("dev-1", "dev-2", "dev-3")) {
                assertEquals(localBefore.getValue(id), localAfter.getValue(id))
            }
            val localPacket = packet(f.transports["dev-4"]!!)
            assertEquals(ControlPacketCodec.InputKind.GLOBAL, localPacket.kind)
            assertEquals(ControlPacketCodec.InputAction.BACK, localPacket.action)
        }
    }

    @Test
    fun `single screen quality mode applies only to focused tab and respects capability`() {
        val pool = TerminalPoolModel(prefsFile = null)
        repeat(2) { pool.add(desc(it + 1)) }
        for (i in 1..2) {
            pool.transition("dev-$i", TerminalSessionState.CONNECTING)
            pool.transition("dev-$i", TerminalSessionState.READ_ONLY)
            pool.transition("dev-$i", TerminalSessionState.REQUESTING)
            pool.transition("dev-$i", TerminalSessionState.ACTIVE)
        }
        val controller = WorkspaceLayoutController(pool)
        assertTrue(controller.setLayout(LayoutMode.SINGLE_TAB))
        assertTrue(pool.select("dev-1"))

        // 自动：沿用默认聚焦档位 1080p30；高清显式 1080p30；流畅 480p30；非聚焦 Tab 仍暂停解码。
        assertEquals(StreamQuality(1920, 1080, 30), controller.qualityPlan()["dev-1"])
        assertFalse(controller.qualityPlan()["dev-2"]!!.decodeEnabled)
        assertEquals(SingleScreenQuality.HD, controller.cycleSingleScreenQuality())
        assertEquals(StreamQuality(1920, 1080, 30), controller.qualityPlan()["dev-1"])
        assertEquals(SingleScreenQuality.FLOW, controller.cycleSingleScreenQuality())
        assertEquals(StreamQuality(854, 480, 30), controller.qualityPlan()["dev-1"])
        assertFalse(controller.qualityPlan()["dev-2"]!!.decodeEnabled)
        assertEquals(SingleScreenQuality.AUTO, controller.cycleSingleScreenQuality())

        // 不支持 1080p 的终端：高清回落 720p30。
        assertTrue(controller.setSingleScreenQuality(SingleScreenQuality.HD))
        assertFalse(controller.setSingleScreenQuality(SingleScreenQuality.HD))
        assertEquals(
            StreamQuality(1280, 720, 30),
            controller.qualityPlan(capabilityFor = { TerminalCapability(supports1080p = false) })["dev-1"],
        )

        // 切回网格后单屏档位不污染全局画质策略。
        assertTrue(controller.setSingleScreenQuality(SingleScreenQuality.FLOW))
        assertTrue(controller.setLayout(LayoutMode.GRID_2X2))
        val grid = controller.qualityPlan()
        assertEquals(StreamQuality(1920, 1080, 30), grid["dev-1"])
        assertEquals(StreamQuality(854, 480, 15), grid["dev-2"])
    }
}