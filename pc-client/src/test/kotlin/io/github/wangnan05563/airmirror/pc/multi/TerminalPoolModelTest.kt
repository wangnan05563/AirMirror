package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.MdnsDiscovery
import io.github.wangnan05563.airmirror.pc.PairedDeviceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TerminalPoolModelTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun prefsFile(): File = File(tmp.root, "terminals.json")

    private fun pool(file: File = prefsFile(), now: () -> Long = { 1_000L }): TerminalPoolModel =
        TerminalPoolModel(prefsFile = file.toPath(), nowMs = now)

    private fun desc(i: Int, host: String = "192.168.1.$i", port: Int = 4000 + i) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = host,
        port = port,
        androidVersion = "Android ${10 + i}",
        source = TerminalSource.PAIRED,
    )

    private fun makeActive(pool: TerminalPoolModel, vararg ids: String) {
        for (id in ids) {
            assertTrue(pool.transition(id, TerminalSessionState.CONNECTING))
            assertTrue(pool.transition(id, TerminalSessionState.READ_ONLY))
            assertTrue(pool.transition(id, TerminalSessionState.REQUESTING))
            assertTrue(pool.transition(id, TerminalSessionState.ACTIVE))
        }
    }

    @Test
    fun `six terminals can join pool and display independent states - AC-01`() {
        val pool = pool()
        val added = (1..6).map { pool.add(desc(it)) }
        assertTrue(added.all { it is AddTerminalResult.Added })
        val entries = pool.entries()
        assertEquals(6, entries.size)
        assertTrue(entries.all { it.displayName.isNotBlank() && it.address.startsWith("192.168.1.") })
        assertTrue(entries.all { it.androidVersion?.startsWith("Android ") == true })
        assertTrue(entries.all { it.sessionState == TerminalSessionState.DISCONNECTED })

        // 5 台正常连上进入只读；1 台连接失败离线——其余 5 台状态不受影响
        for (i in 1..5) {
            assertTrue(pool.transition("dev-$i", TerminalSessionState.CONNECTING))
            assertTrue(pool.transition("dev-$i", TerminalSessionState.READ_ONLY))
        }
        assertTrue(pool.transition("dev-6", TerminalSessionState.CONNECTING))
        assertTrue(pool.transition("dev-6", TerminalSessionState.OFFLINE, "connect timeout"))

        assertEquals(6, pool.size())
        assertEquals(5, pool.entries().count { it.sessionState == TerminalSessionState.READ_ONLY })
        assertEquals(TerminalSessionState.OFFLINE, pool.get("dev-6")?.sessionState)
        assertEquals("connect timeout", pool.get("dev-6")?.lastMessage)
        assertEquals(6, pool.entries().count { it.displayName.isNotBlank() && it.address.isNotBlank() })
    }

    @Test
    fun `pool accepts at most sixteen terminals and rejects the seventeenth`() {
        val pool = pool()
        for (i in 1..16) assertTrue(pool.add(desc(i)) is AddTerminalResult.Added)
        assertEquals(TerminalPoolModel.MAX_TERMINALS, pool.size())

        val rejected = pool.add(desc(17))
        assertTrue(rejected is AddTerminalResult.Rejected)
        assertEquals(TerminalPoolModel.POOL_FULL_MESSAGE, (rejected as AddTerminalResult.Rejected).reason)
        assertEquals(16, pool.size())

        // 池满时重复添加已有设备仍按已存在处理
        val duplicate = pool.add(desc(3))
        assertTrue(duplicate is AddTerminalResult.AlreadyExists)
        assertEquals(16, pool.size())
    }

    @Test
    fun `duplicate device is matched by device id or host and port`() {
        val pool = pool()
        assertTrue(pool.add(TerminalDescriptor(deviceId = "a", name = "A", host = "10.0.0.1", port = 5555)) is AddTerminalResult.Added)
        val sameId = pool.add(TerminalDescriptor(deviceId = "a", name = "A2", host = "10.0.0.9", port = 5555))
        assertTrue(sameId is AddTerminalResult.AlreadyExists)
        val sameAddress = pool.add(TerminalDescriptor(deviceId = "b", name = "B", host = "10.0.0.1", port = 5555))
        assertTrue(sameAddress is AddTerminalResult.AlreadyExists)

        val blankId = pool.add(TerminalDescriptor(deviceId = "", name = "", host = "10.0.0.2", port = 5555))
        assertTrue(blankId is AddTerminalResult.Added)
        assertEquals("10.0.0.2:5555", (blankId as AddTerminalResult.Added).entry.deviceId)
        assertEquals("10.0.0.2", blankId.entry.displayName)

        val dup = pool.add(TerminalDescriptor(deviceId = "other", name = "Other", host = "10.0.0.2", port = 5555))
        assertTrue(dup is AddTerminalResult.AlreadyExists)
        assertEquals(2, pool.size())
    }

    @Test
    fun `preconditions reject before entering pool and name the missing item`() {
        val pool = pool()
        val bad = TerminalPreconditions(
            apiLevel = 23,
            mediaProjectionReady = true,
            accessibilityServiceReady = false,
            foregroundServiceReady = true,
            secureSessionReady = false,
        )
        val rejected = pool.add(desc(1), bad)
        assertTrue(rejected is AddTerminalResult.Rejected)
        val reason = (rejected as AddTerminalResult.Rejected).reason
        assertTrue(reason.contains("API 24+"))
        assertTrue(reason.contains("AccessibilityService"))
        assertTrue(reason.contains("安全会话"))
        assertFalse(reason.contains("MediaProjection"))
        assertFalse(reason.contains("前台服务"))
        assertEquals(0, pool.size())

        assertTrue(pool.add(desc(1), TerminalPreconditions.ALL_READY) is AddTerminalResult.Added)
        assertEquals(1, pool.size())
    }

    @Test
    fun `invalid state transitions are rejected and only requesting can reach active`() {
        val pool = pool()
        pool.add(desc(1))
        assertFalse("未连接不能直接只读", pool.transition("dev-1", TerminalSessionState.READ_ONLY))
        assertTrue(pool.transition("dev-1", TerminalSessionState.CONNECTING))
        assertTrue(pool.transition("dev-1", TerminalSessionState.READ_ONLY))
        assertFalse("未授权不能直接 ACTIVE", pool.transition("dev-1", TerminalSessionState.ACTIVE))
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-1")?.sessionState)

        assertTrue(pool.transition("dev-1", TerminalSessionState.REQUESTING))
        assertTrue(pool.transition("dev-1", TerminalSessionState.ACTIVE))
        assertTrue(pool.get("dev-1")!!.controllable)
        assertFalse("同状态重复迁移不产生事件", pool.transition("dev-1", TerminalSessionState.ACTIVE))
        assertFalse(pool.transition("missing", TerminalSessionState.CONNECTING))
    }

    @Test
    fun `sync group only accepts active terminals and caps at nine`() {
        val pool = pool()
        for (i in 1..11) pool.add(desc(i))
        makeActive(pool, *(1..11).map { "dev-$it" }.toTypedArray())

        // 只读终端不可加入
        pool.add(desc(12))
        assertTrue(pool.transition("dev-12", TerminalSessionState.CONNECTING))
        assertTrue(pool.transition("dev-12", TerminalSessionState.READ_ONLY))
        val readOnlyJoin = pool.joinSync("dev-12")
        assertTrue(readOnlyJoin is SyncMembershipResult.Rejected)
        assertTrue((readOnlyJoin as SyncMembershipResult.Rejected).reason.contains("仅已授权"))

        for (i in 1..9) {
            val result = pool.joinSync("dev-$i")
            assertTrue(result is SyncMembershipResult.Ok)
        }
        assertEquals(1, pool.syncMembers().count { it.syncRole == SyncRole.MASTER })
        assertEquals(9, pool.syncMembers().size)

        val tenth = pool.joinSync("dev-10")
        assertTrue(tenth is SyncMembershipResult.Rejected)
        assertEquals(TerminalPoolModel.SYNC_FULL_MESSAGE, (tenth as SyncMembershipResult.Rejected).reason)
        assertEquals(9, pool.syncMembers().size)

        // 已是成员重复加入幂等，不占新名额
        assertTrue(pool.joinSync("dev-1") is SyncMembershipResult.Ok)
        assertEquals(9, pool.syncMembers().size)
    }

    @Test
    fun `sync switch requires two authorized members and stop sync preserves group while clearing pauses`() {
        val pool = pool()
        pool.add(desc(1))
        pool.add(desc(2))
        makeActive(pool, "dev-1", "dev-2")

        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        val one = pool.setSyncEnabled(true)
        assertTrue(one is SyncToggleResult.Rejected)
        assertEquals(TerminalPoolModel.SYNC_NEED_TWO_MESSAGE, (one as SyncToggleResult.Rejected).reason)
        assertFalse(pool.syncEnabled)

        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")?.syncRole)
        val on = pool.setSyncEnabled(true)
        assertEquals(SyncToggleResult.Ok(true), on)
        assertTrue(pool.syncEnabled)
        assertTrue(pool.pauseSync("dev-2"))
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")?.syncRole)

        // FR-28：停止同步只关广播并清暂停，保留组勾选与角色（不再清空为 NOT_IN_GROUP）
        val off = pool.setSyncEnabled(false)
        assertEquals(SyncToggleResult.Ok(false), off)
        assertFalse(pool.syncEnabled)
        assertEquals(listOf("dev-1", "dev-2"), pool.syncMembers().map { it.deviceId })
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")?.syncRole)
        assertEquals(SyncBroadcastMode.MASTER_SLAVE, pool.syncMode)
        // 关闭状态下再次关闭幂等，不产生副作用
        assertEquals(SyncToggleResult.Ok(false), pool.setSyncEnabled(false))
        assertEquals(2, pool.syncMembers().size)
    }

    @Test
    fun `leaving active removes from sync and promotes or disables group`() {
        val pool = pool()
        for (i in 1..3) pool.add(desc(i))
        makeActive(pool, "dev-1", "dev-2", "dev-3")
        pool.joinSync("dev-1", asMaster = true)
        pool.joinSync("dev-2")
        pool.joinSync("dev-3")
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)

        // FR-25：主控不可暂停；从控停/恢复保留组内位置
        val masterPause = pool.pauseSyncDetailed("dev-1")
        assertTrue(masterPause is SyncPauseResult.Rejected)
        assertEquals(SyncPauseMessages.MASTER_CANNOT_PAUSE, (masterPause as SyncPauseResult.Rejected).reason)
        assertFalse(pool.pauseSync("dev-1"))
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)

        assertTrue(pool.pauseSync("dev-2"))
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")?.syncRole)
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
        assertEquals(3, pool.syncMembers().size)
        assertTrue(pool.syncEnabled)
        assertTrue(pool.resumeSync("dev-2"))
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")?.syncRole)

        // 指定主控：原主控降级
        assertTrue(pool.setMaster("dev-3"))
        assertEquals(SyncRole.MASTER, pool.get("dev-3")?.syncRole)
        assertEquals(SyncRole.SLAVE, pool.get("dev-2")?.syncRole)

        // 暂停 dev-2 后主控 dev-3 掉线：自动改选可广播的 dev-1，不提升已暂停成员
        assertTrue(pool.pauseSync("dev-2"))
        assertTrue(pool.transition("dev-3", TerminalSessionState.OFFLINE))
        assertEquals(SyncRole.NOT_IN_GROUP, pool.get("dev-3")?.syncRole)
        assertEquals(SyncRole.MASTER, pool.get("dev-1")?.syncRole)
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")?.syncRole)
        assertEquals(2, pool.syncMembers().size)
        assertTrue(pool.syncEnabled)

        // 组内只剩 1 台：自动关闭同步并清空角色
        val events = ArrayList<TerminalPoolEvent>()
        pool.addListener { events += it }
        assertTrue(pool.transition("dev-1", TerminalSessionState.AUTH_INVALID, "accessibility revoked"))
        assertFalse(pool.syncEnabled)
        assertTrue(pool.entries().all { it.syncRole == SyncRole.NOT_IN_GROUP })
        assertTrue(events.any { it is TerminalPoolEvent.SyncDisabled && it.reason == TerminalPoolModel.SYNC_NEED_TWO_MESSAGE })
    }

    @Test
    fun `reconnect returns to read only and never rejoins sync group`() {
        val pool = pool()
        pool.add(desc(1))
        pool.add(desc(2))
        makeActive(pool, "dev-1", "dev-2")
        pool.joinSync("dev-1", asMaster = true)
        pool.joinSync("dev-2")
        assertTrue(pool.setSyncEnabled(true) is SyncToggleResult.Ok)

        assertTrue(pool.transition("dev-2", TerminalSessionState.OFFLINE, "socket lost"))
        assertFalse(pool.syncEnabled)
        assertTrue(pool.transition("dev-2", TerminalSessionState.CONNECTING))
        assertTrue(pool.transition("dev-2", TerminalSessionState.READ_ONLY, "reconnected"))
        val entry = pool.get("dev-2")!!
        assertEquals(TerminalSessionState.READ_ONLY, entry.sessionState)
        assertEquals(SyncRole.NOT_IN_GROUP, entry.syncRole)
        assertFalse(entry.controllable)
    }

    @Test
    fun `pool preferences round trip without persisting session state`() {
        val file = prefsFile()
        val first = pool(file)
        first.add(desc(1))
        first.add(desc(2))
        assertTrue(first.rename("dev-1", "客厅机"))
        assertTrue(first.setLayout(LayoutMode.GRID_3X3))
        assertTrue(first.reorder(listOf("dev-2", "dev-1")))
        assertEquals(listOf("dev-2", "dev-1"), first.entries().map { it.deviceId })
        assertTrue(first.transition("dev-1", TerminalSessionState.CONNECTING))

        val second = pool(file)
        assertEquals(LayoutMode.GRID_3X3, second.layout)
        second.add(desc(1))
        second.add(desc(2))
        val entries = second.entries()
        assertEquals(listOf("dev-2", "dev-1"), entries.map { it.deviceId })
        assertEquals("客厅机", second.get("dev-1")?.displayName)
        assertEquals(TerminalSessionState.DISCONNECTED, second.get("dev-1")?.sessionState)
        assertFalse(second.syncEnabled)
        assertTrue(second.syncMembers().isEmpty())
    }

    @Test
    fun `descriptors adapt from paired store and mdns discovery without new protocol`() {
        val pool = pool()
        val paired = PairedDeviceStore.Device("paired-1", "P1", "192.168.1.10", 41523, 123L)
        val mdns = MdnsDiscovery.Device("M1", "192.168.1.11", 41525, "fp-1", 456L)
        assertTrue(pool.addFromPaired(paired) is AddTerminalResult.Added)
        assertTrue(pool.addFromMdns(mdns) is AddTerminalResult.Added)
        val p = pool.get("paired-1")!!
        assertEquals(TerminalSource.PAIRED, p.source)
        assertEquals("192.168.1.10:41523", p.address)
        assertEquals(123L, p.lastSeenAtMs)
        val m = pool.get("fp-1")!!
        assertEquals(TerminalSource.MDNS, m.source)
        assertEquals("192.168.1.11:41525", m.address)
        assertEquals(456L, m.lastSeenAtMs)

        // 同一指纹换端口仍是同一台终端
        val sameFingerprint = MdnsDiscovery.Device("M1-again", "192.168.1.12", 41527, "fp-1", 789L)
        assertTrue(pool.addFromMdns(sameFingerprint) is AddTerminalResult.AlreadyExists)
        assertEquals(2, pool.size())
    }

    @Test
    fun `remove and device info update emit events and preserve other entries`() {
        val pool = pool()
        val events = ArrayList<TerminalPoolEvent>()
        pool.addListener { events += it }
        pool.add(desc(1))
        pool.add(desc(2))
        assertTrue(pool.select("dev-2"))
        assertTrue(pool.setLayout(LayoutMode.GRID_3X3))
        assertTrue(pool.updateDeviceInfo("dev-2", "Android 14"))
        assertEquals("Android 14", pool.get("dev-2")?.androidVersion)
        assertTrue(pool.setBatchState("dev-2", BatchTaskState.Running(1, 6)))
        assertEquals("执行中 1/6", pool.get("dev-2")?.batchState?.label)

        val removed = pool.remove("dev-2")
        assertNotNull(removed)
        assertEquals(1, pool.size())
        assertEquals("dev-1", pool.selectedDeviceId)
        assertTrue(events.any { it is TerminalPoolEvent.Added })
        assertTrue(events.any { it is TerminalPoolEvent.Updated && it.reason == "device_info" })
        assertTrue(events.any { it is TerminalPoolEvent.SelectionChanged })
        assertTrue(events.any { it is TerminalPoolEvent.Removed && it.entry.deviceId == "dev-2" })
        assertTrue(events.any { it is TerminalPoolEvent.LayoutChanged })
    }

    @Test
    fun `select rejects unknown terminal and layout change persists`() {
        val pool = pool()
        pool.add(desc(1))
        assertFalse(pool.select("missing"))
        assertTrue(pool.select("dev-1"))
        assertEquals("dev-1", pool.selectedDeviceId)
        assertTrue(pool.setLayout(LayoutMode.SINGLE_TAB))
        assertFalse(pool.setLayout(LayoutMode.SINGLE_TAB))
        assertEquals(LayoutMode.SINGLE_TAB, pool.layout)
    }
}