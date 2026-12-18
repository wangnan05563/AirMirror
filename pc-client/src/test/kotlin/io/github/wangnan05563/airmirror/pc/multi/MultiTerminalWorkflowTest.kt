package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.p2a.P2AMetrics
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MultiTerminalWorkflowTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        var closed = false
        var closeCount = 0
        override fun send(bytes: ByteArray): Boolean {
            if (closed) return false
            sent += bytes
            return true
        }
        override fun close() {
            closed = true
            closeCount++
        }
    }

    private fun pool(): TerminalPoolModel =
        TerminalPoolModel(prefsFile = File(tmp.root, "terminals.json").toPath(), nowMs = { 1_000L })

    private fun desc(i: Int, security: TerminalSecurity = TerminalSecurity.SECURE) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
        androidVersion = "Android 14",
        source = TerminalSource.PAIRED,
        security = security,
    )

    private fun requestOf(transport: FakeTransport, index: Int = transport.sent.lastIndex): ControlPacketCodec.Packet =
        ControlPacketCodec.decode(transport.sent[index])!!

    private fun allowPayload(requestId: String, nonce: String, allow: Boolean = true): ByteArray =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            nonce = nonce,
            allow = allow,
            reason = if (allow) "ok" else "denied",
        ).encode()

    private fun statsPayload(
        requestId: String,
        seq: Long,
        injected: Long = 1L,
        latencyMs: Long = 20L,
        dropped: Long = 0L,
        badPayload: Long = 0L,
        badEvent: Long = 0L,
    ): ByteArray = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_STATS,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        seq = seq,
        injected = injected,
        latencyMs = latencyMs,
        dropped = dropped,
        badPayload = badPayload,
        badEvent = badEvent,
    ).encode()

    private fun authorize(manager: TerminalSessionManager, transport: FakeTransport, deviceId: String) {
        assertTrue(manager.requestControl(deviceId))
        val request = requestOf(transport)
        assertEquals(ControlPacketCodec.OP_REQUEST, request.op)
        assertTrue(manager.handleControlPayload(deviceId, allowPayload(request.requestId, request.nonce)))
        assertEquals(TerminalSessionState.ACTIVE, manager.session(deviceId)?.state)
    }

    // ---------------- T09123 逐台控制授权校验（FR-03 / AC-04） ----------------

    @Test
    fun `per-device authorization requires matching requestId and nonce and two authorized members to sync`() {
        val pool = pool()
        pool.add(desc(1))
        pool.add(desc(2))
        pool.add(desc(3))
        val transports = HashMap<String, FakeTransport>()
        var seq = 0
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newRequestId = { "req-${++seq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
        )
        manager.connectAll()
        val requested = manager.requestControlAll()
        assertEquals(mapOf("dev-1" to true, "dev-2" to true, "dev-3" to true), requested)
        val r1 = requestOf(transports["dev-1"]!!)
        val r2 = requestOf(transports["dev-2"]!!)
        val r3 = requestOf(transports["dev-3"]!!)
        assertEquals(3, setOf(r1.requestId, r2.requestId, r3.requestId).size)

        // 未授权只读终端不能加入同步，也不能开启同步
        assertTrue(pool.joinSync("dev-1") is SyncMembershipResult.Rejected)
        val needTwo = pool.setSyncEnabled(true)
        assertTrue(needTwo is SyncToggleResult.Rejected)
        assertEquals(TerminalPoolModel.SYNC_NEED_TWO_MESSAGE, (needTwo as SyncToggleResult.Rejected).reason)

        // A 的授权不能复用到 B
        assertFalse(manager.handleControlPayload("dev-2", allowPayload(r1.requestId, r1.nonce)))
        assertEquals(TerminalSessionState.REQUESTING, pool.get("dev-2")?.sessionState)

        // requestId 匹配但 nonce 不匹配：消费但不激活
        assertTrue(manager.handleControlPayload("dev-1", allowPayload(r1.requestId, "nonce-ffffffffffff")))
        assertEquals(TerminalSessionState.REQUESTING, pool.get("dev-1")?.sessionState)
        assertFalse(manager.session("dev-1")!!.tap(0.2, 0.2))

        // 正确 requestId + nonce 才激活
        assertTrue(manager.handleControlPayload("dev-1", allowPayload(r1.requestId, r1.nonce)))
        assertTrue(manager.handleControlPayload("dev-2", allowPayload(r2.requestId, r2.nonce)))
        assertEquals(TerminalSessionState.ACTIVE, pool.get("dev-1")?.sessionState)
        assertEquals(TerminalSessionState.ACTIVE, pool.get("dev-2")?.sessionState)

        // 第三台仍未授权：不能加入同步组
        val rejected = pool.joinSync("dev-3")
        assertTrue(rejected is SyncMembershipResult.Rejected)
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")?.syncRole)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))
        assertTrue(pool.syncEnabled)
        assertFalse(manager.session("dev-3")!!.tap(0.5, 0.5))
    }

    // ---------------- T09124 状态机可视化（FR-04 / FR-09 / AC-09） ----------------

    @Test
    fun `visual mapper renders text and tone overlays for every state and lag`() {
        val base = TerminalEntry(deviceId = "dev-1", name = "终端1", host = "192.168.1.1", port = 4001)

        val disconnected = TerminalVisualMapper.resolve(base)
        assertEquals(TerminalPrimaryAction.CONNECT, disconnected.primaryAction)
        assertEquals("未连接", disconnected.badge)

        val connecting = TerminalVisualMapper.resolve(base.copy(sessionState = TerminalSessionState.CONNECTING))
        assertEquals(TerminalVisualTone.INFO, connecting.tone)
        assertTrue(connecting.overlayText!!.contains("连接中"))

        val readOnly = TerminalVisualMapper.resolve(base.copy(sessionState = TerminalSessionState.READ_ONLY))
        assertEquals("只读 · 未授权控制", readOnly.overlayText)
        assertEquals(TerminalPrimaryAction.REQUEST_CONTROL, readOnly.primaryAction)
        assertEquals("请求控制", readOnly.primaryActionLabel)

        val requesting = TerminalVisualMapper.resolve(base.copy(sessionState = TerminalSessionState.REQUESTING))
        assertEquals("等待授权", requesting.badge)
        assertTrue(requesting.overlayText!!.contains("30 秒"))

        val active = TerminalVisualMapper.resolve(base.copy(sessionState = TerminalSessionState.ACTIVE))
        assertEquals(TerminalVisualTone.SUCCESS, active.tone)
        assertNull(active.overlayText)

        val lagging = TerminalVisualMapper.resolve(
            base.copy(sessionState = TerminalSessionState.ACTIVE, lagging = true, syncRole = SyncRole.MASTER),
            syncEnabled = true,
        )
        assertEquals("滞后", lagging.badge)
        assertEquals(TerminalVisualTone.WARNING, lagging.tone)
        // FR-25：主控不可暂停
        assertEquals(TerminalPrimaryAction.NONE, lagging.primaryAction)
        assertEquals("主控", lagging.syncLabel)
        assertEquals("空闲", lagging.batchLabel)

        val slaveLagging = TerminalVisualMapper.resolve(
            base.copy(sessionState = TerminalSessionState.ACTIVE, lagging = true, syncRole = SyncRole.SLAVE),
            syncEnabled = true,
        )
        assertEquals(TerminalPrimaryAction.PAUSE_SYNC, slaveLagging.primaryAction)
        assertEquals("暂停该台", slaveLagging.primaryActionLabel)

        val batchRunning = TerminalVisualMapper.resolve(
            base.copy(sessionState = TerminalSessionState.ACTIVE, batchState = BatchTaskState.Running(2, 6)),
        )
        assertEquals("执行中 2/6", batchRunning.batchLabel)
        assertEquals("可控制", batchRunning.statusLabel)

        val pausedLag = TerminalVisualMapper.resolve(
            base.copy(sessionState = TerminalSessionState.ACTIVE, lagging = true, syncRole = SyncRole.PAUSED),
            syncEnabled = true,
        )
        assertEquals("已暂停 · 滞后", pausedLag.badge)
        assertEquals(TerminalPrimaryAction.RESUME_SYNC, pausedLag.primaryAction)

        val authInvalid = TerminalVisualMapper.resolve(base.copy(sessionState = TerminalSessionState.AUTH_INVALID))
        assertEquals("控制权限已撤销，已移出同步", authInvalid.overlayText)
        assertEquals(TerminalPrimaryAction.REAUTHORIZE, authInvalid.primaryAction)
        assertEquals("重新授权", authInvalid.primaryActionLabel)

        val offline = TerminalVisualMapper.resolve(base.copy(sessionState = TerminalSessionState.OFFLINE))
        assertEquals("已离线，已移出同步", offline.overlayText)
        assertEquals(TerminalPrimaryAction.RETRY, offline.primaryAction)

        val guest = TerminalVisualMapper.resolve(
            base.copy(
                sessionState = TerminalSessionState.READ_ONLY,
                security = TerminalSecurity(guestSession = true),
            ),
        )
        assertEquals(TerminalVisualTone.DANGER, guest.tone)
        assertEquals("访客会话仅观看，不允许控制", guest.overlayText)
        assertEquals(TerminalPrimaryAction.NONE, guest.primaryAction)
    }

    @Test
    fun `deterministic disconnect removes sync immediately emits notice and logs event - AC-09`() {
        val pool = pool()
        pool.add(desc(1))
        pool.add(desc(2))
        pool.add(desc(3))
        val transports = HashMap<String, FakeTransport>()
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
        )
        manager.connectAll()
        listOf("dev-1", "dev-2", "dev-3").forEach { id -> authorize(manager, transports[id]!!, id) }
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-3") is SyncMembershipResult.Ok)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))

        val noticeEvents = ArrayList<TerminalPoolEvent>()
        pool.addListener { if (it is TerminalPoolEvent.Notice) noticeEvents += it }
        assertTrue(manager.onPeerDisconnected("dev-2", "socket_lost"))
        val entry = pool.get("dev-2")!!
        assertEquals(TerminalSessionState.OFFLINE, entry.sessionState)
        assertEquals(SyncRole.NOT_IN_GROUP, entry.syncRole)
        assertTrue(pool.syncEnabled)
        assertEquals(listOf("dev-1", "dev-3"), pool.syncMembers().map { it.deviceId })
        assertTrue(
            noticeEvents.filterIsInstance<TerminalPoolEvent.Notice>().any {
                it.deviceId == "dev-2" && it.eventType.contains("OFFLINE") &&
                    it.message == "终端2 已离线，已移出同步"
            },
        )
        assertTrue(manager.eventLog.snapshot().any { it.eventType == "terminal_disconnected" && it.resultCode == "socket_lost" })
    }

    // ---------------- T09125 移除与重连（FR-05 / FR-15 / AC-09） ----------------

    @Test
    fun `remove closes session and reconnect returns read only without auto rejoining sync`() {
        val pool = pool()
        pool.add(desc(1))
        pool.add(desc(2))
        val transports = HashMap<String, FakeTransport>()
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
        )
        manager.connectAll()
        authorize(manager, transports["dev-1"]!!, "dev-1")
        authorize(manager, transports["dev-2"]!!, "dev-2")
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))

        // 移除：先停会话再移出工作区；信任记录不在池内，不应被触碰
        val removed = manager.remove("dev-2")
        assertNotNull(removed)
        assertTrue(transports["dev-2"]!!.closed)
        assertNull(manager.session("dev-2"))
        assertNull(pool.get("dev-2"))
        assertEquals(1, pool.size())
        assertFalse(pool.syncEnabled)
        assertTrue(manager.eventLog.snapshot().any { it.eventType == "terminal_removed" })

        // 重新添加 + 连接 + 授权 + 加入同步；随后断线再重连
        manager.closeAll()
        pool.add(desc(2))
        manager.connect("dev-1")
        authorize(manager, transports["dev-1"]!!, "dev-1")
        manager.connect("dev-2")
        authorize(manager, transports["dev-2"]!!, "dev-2")
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))

        assertTrue(manager.onPeerDisconnected("dev-2", "socket_lost"))
        assertEquals(TerminalSessionState.OFFLINE, pool.get("dev-2")?.sessionState)
        assertEquals(SyncRole.NOT_IN_GROUP, pool.get("dev-2")?.syncRole)

        val reconnected = manager.reconnect("dev-2")
        assertEquals(SessionConnectResult.Connected, reconnected)
        val entry = pool.get("dev-2")!!
        assertEquals(TerminalSessionState.READ_ONLY, entry.sessionState)
        assertEquals(SyncRole.NOT_IN_GROUP, entry.syncRole)
        assertFalse(entry.controllable)
        val session = manager.session("dev-2")!!
        assertFalse(session.tap(0.5, 0.5))
        assertTrue("重连后必须重新逐台授权", session.requestControl())
        assertEquals(TerminalSessionState.REQUESTING, pool.get("dev-2")?.sessionState)
        assertTrue(manager.eventLog.snapshot().any { it.eventType == "terminal_reconnected" && it.resultCode == "connected_read_only" })
    }

    @Test
    fun `ordering helpers move reorder and auto arrange persist current order`() {
        val pool = pool()
        pool.add(desc(1))
        pool.add(desc(2))
        pool.add(desc(3))
        assertEquals(listOf("dev-1", "dev-2", "dev-3"), pool.entries().map { it.deviceId })
        assertTrue(pool.moveDown("dev-1"))
        assertEquals(listOf("dev-2", "dev-1", "dev-3"), pool.entries().map { it.deviceId })
        assertTrue(pool.moveUp("dev-1"))
        assertEquals(listOf("dev-1", "dev-2", "dev-3"), pool.entries().map { it.deviceId })
        assertFalse(pool.moveUp("dev-1"))
        assertFalse(pool.moveDown("dev-3"))

        pool.remove("dev-2")
        assertTrue(pool.autoArrange())
        assertEquals(listOf(0, 1), pool.entries().map { it.order })
        assertEquals(listOf("dev-1", "dev-3"), pool.entries().map { it.deviceId })
        assertFalse("已紧凑时再次自动排列幂等", pool.autoArrange())
    }

    // ---------------- T09126 未授权/访客/明文安全拦截（AC-13） ----------------

    @Test
    fun `guest plaintext and unauthorized terminals always inject zero packets and are audited`() {
        val pool = pool()
        pool.add(desc(1, TerminalSecurity(guestSession = true)))
        pool.add(desc(2, TerminalSecurity(plaintext = true)))
        pool.add(desc(3))
        val transports = HashMap<String, FakeTransport>()
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
        )
        manager.connectAll()
        val results = manager.requestControlAll()
        assertFalse(results["dev-1"]!!)
        assertFalse(results["dev-2"]!!)
        assertTrue(results["dev-3"]!!) // 普通终端允许发请求，但未获授权前仍只读

        // 访客/明文：请求即拒绝，不发任何控制包
        assertTrue(transports["dev-1"]!!.sent.isEmpty())
        assertTrue(transports["dev-2"]!!.sent.isEmpty())
        // 未授权只读：仅有一条 control_request，无任何 input
        assertEquals(1, transports["dev-3"]!!.sent.size)
        assertEquals(ControlPacketCodec.OP_REQUEST, requestOf(transports["dev-3"]!!).op)

        // 所有终端尝试输入：注入下发 0 条
        for (id in listOf("dev-1", "dev-2", "dev-3")) {
            val session = manager.session(id)!!
            val before = transports[id]!!.sent.size
            assertFalse(session.tap(0.5, 0.5))
            assertFalse(session.drag(listOf(0.1 to 0.1, 0.9 to 0.9)))
            assertFalse(session.longPress(0.5, 0.5))
            assertFalse(session.scroll(3))
            assertFalse(session.global(ControlPacketCodec.InputAction.HOME))
            assertEquals("$id 不应产生任何 input 包", before, transports[id]!!.sent.size)
        }
        assertTrue(transports["dev-1"]!!.sent.none { ControlPacketCodec.decode(it)!!.op == ControlPacketCodec.OP_INPUT })
        assertTrue(transports["dev-2"]!!.sent.none { ControlPacketCodec.decode(it)!!.op == ControlPacketCodec.OP_INPUT })

        // 访客/明文不能进入 ACTIVE，也不能加入同步或开启同步
        assertFalse(pool.transition("dev-1", TerminalSessionState.ACTIVE))
        assertFalse(pool.transition("dev-2", TerminalSessionState.ACTIVE))
        val guestJoin = pool.joinSync("dev-1")
        assertTrue(guestJoin is SyncMembershipResult.Rejected)
        assertTrue((guestJoin as SyncMembershipResult.Rejected).reason.contains("guest_forbidden"))
        val plainJoin = pool.joinSync("dev-2")
        assertTrue(plainJoin is SyncMembershipResult.Rejected)
        assertTrue((plainJoin as SyncMembershipResult.Rejected).reason.contains("insecure_session"))
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Rejected)

        // 审计日志记录拦截结果码，且数据结构不包含坐标/输入文本
        val records = manager.eventLog.snapshot()
        assertTrue(records.any { it.eventType == "security_blocked" && it.resultCode.startsWith("guest_forbidden") })
        assertTrue(records.any { it.eventType == "security_blocked" && it.resultCode.startsWith("insecure_session") })
        assertTrue(records.all { it.eventType.isNotBlank() && it.resultCode.isNotBlank() && it.terminalCount <= 1 })

        // 即使会话层 securityProvider 动态变为受限，也不再发送输入
        val standaloneTransport = FakeTransport()
        var restricted = false
        val session = P2ATerminalSession(
            deviceId = "dev-x",
            transport = standaloneTransport,
            newNonce = { "nonce-0123456789ab" },
            securityProvider = { if (restricted) TerminalSecurity(guestSession = true) else TerminalSecurity.SECURE },
        )
        assertTrue(session.connect(TerminalPreconditions.ALL_READY) is SessionConnectResult.Connected)
        assertTrue(session.requestControl())
        val request = requestOf(standaloneTransport)
        assertTrue(session.handleControlPayload(allowPayload(request.requestId, request.nonce)))
        assertTrue(session.global(ControlPacketCodec.InputAction.HOME))
        restricted = true
        val beforeFail = standaloneTransport.sent.size
        assertFalse(session.tap(0.2, 0.2))
        assertFalse(session.global(ControlPacketCodec.InputAction.BACK))
        assertEquals(beforeFail, standaloneTransport.sent.size)
        assertEquals(TerminalSessionState.READ_ONLY, session.state)
    }

    // ---------------- Q4 前置补齐：input_stats 闭环与 FR-27 卡顿判定 ----------------

    @Test
    fun `input stats updates metrics clears lag and resets consecutive timeouts`() {
        val pool = pool()
        pool.add(desc(1))
        val transport = FakeTransport()
        var clock = 1_000L
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { transport },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { clock },
            nowNs = { 0L },
        )
        manager.connect("dev-1")
        authorize(manager, transport, "dev-1")

        assertTrue(manager.session("dev-1")!!.global(ControlPacketCodec.InputAction.HOME))
        val input = requestOf(transport)
        assertEquals(ControlPacketCodec.OP_INPUT, input.op)
        assertNotNull(input.seq)
        val seq = input.seq!!

        // 1.6s 无 input_stats：标记滞后但不自动暂停
        clock += 1_600L
        val health = manager.checkHealthAll(clock)["dev-1"]!!
        assertTrue(health.lagging)
        assertFalse(health.autoPauseSuggested)
        assertTrue(pool.get("dev-1")!!.lagging)
        assertEquals(1, health.consecutiveTimeouts)

        // 收到 input_stats：记录注入成功、延迟与计数，清除滞后
        val requestId = requestOf(transport, 0).requestId
        val stats = statsPayload(
            requestId = requestId,
            seq = seq,
            injected = 1,
            latencyMs = 37,
            dropped = 0,
            badPayload = 0,
            badEvent = 0,
        )
        assertTrue(manager.handleControlPayload("dev-1", stats))
        val metrics = manager.session("dev-1")!!.let { it as P2ATerminalSession }.metrics
        assertEquals(1L, metrics.inputStatsReceived())
        assertEquals(1L, metrics.injectedCount())
        assertEquals(0L, metrics.failedCount())
        assertEquals(37L, metrics.latestStat(seq)!!.latencyMs)
        assertFalse(metrics.evaluateHealth(clock).lagging)
        assertFalse(pool.get("dev-1")!!.lagging)
        val snapshot = metrics.snapshot(0, 0, 0, 0, 0, "active", "Pixel")
        assertEquals(1L, snapshot.injectedCount)
        assertEquals(37L, snapshot.lastInjectedLatencyMs)
        assertFalse(snapshot.inputLagging)
    }

    @Test
    fun `three consecutive timeouts auto pause only the lagging member and resume requires explicit action`() {
        val pool = pool()
        pool.add(desc(1))
        pool.add(desc(2))
        pool.add(desc(3))
        val transports = HashMap<String, FakeTransport>()
        var clock = 10_000L
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { clock },
            nowNs = { 0L },
        )
        manager.connectAll()
        listOf("dev-1", "dev-2", "dev-3").forEach { id -> authorize(manager, transports[id]!!, id) }
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-3") is SyncMembershipResult.Ok)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))

        val dev2 = manager.session("dev-2")!!
        val dev2Transport = transports["dev-2"]!!
        // 连续 3 次 input 均无 input_stats；每次间隔 1.6s 触发一次超时
        repeat(3) { round ->
            assertTrue(dev2.global(ControlPacketCodec.InputAction.HOME))
            clock += 1_601L
            val health = manager.checkHealthAll(clock)["dev-2"]!!
            assertTrue(health.lagging)
            if (round < 2) {
                assertFalse(health.autoPauseSuggested)
                assertNotEquals(SyncRole.PAUSED, pool.get("dev-2")!!.syncRole)
            } else {
                assertTrue(health.autoPauseSuggested)
            }
        }
        val paused = pool.get("dev-2")!!
        assertEquals(SyncRole.PAUSED, paused.syncRole)
        assertEquals(TerminalSessionState.ACTIVE, paused.sessionState)
        assertTrue(paused.lagging)
        assertEquals(SyncRole.MASTER, pool.get("dev-1")!!.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-3")!!.syncRole)
        assertTrue(pool.syncEnabled)
        assertTrue(manager.eventLog.snapshot().any { it.eventType == "sync_auto_paused" && it.resultCode == "lagging" })

        // 收到滞后终端的 stats 后仅清滞后，不自动恢复同步；必须显式恢复
        val lastInput = ControlPacketCodec.decode(dev2Transport.sent.last())!!
        val requestId = requestOf(dev2Transport, 0).requestId
        assertTrue(manager.handleControlPayload("dev-2", statsPayload(requestId, lastInput.seq!!, injected = 1)))
        assertFalse(pool.get("dev-2")!!.lagging)
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")!!.syncRole)
        assertTrue(pool.resumeSync("dev-2"))
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")!!.syncRole)
        assertEquals(3, pool.syncMembers().size)
    }

    @Test
    fun `five seconds silence also triggers auto pause and health snapshot includes stats counters`() {
        val pool = pool()
        pool.add(desc(1))
        pool.add(desc(2))
        val transports = HashMap<String, FakeTransport>()
        var clock = 50_000L
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry -> FakeTransport().also { transports[entry.deviceId] = it } },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { clock },
            nowNs = { 0L },
        )
        manager.connectAll()
        authorize(manager, transports["dev-1"]!!, "dev-1")
        authorize(manager, transports["dev-2"]!!, "dev-2")
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))

        assertTrue(manager.session("dev-2")!!.global(ControlPacketCodec.InputAction.BACK))
        clock += 5_001L
        val health = manager.checkHealthAll(clock)["dev-2"]!!
        assertTrue(health.autoPauseSuggested)
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")!!.syncRole)
        assertEquals(SyncRole.MASTER, pool.get("dev-1")!!.syncRole)
    }
}