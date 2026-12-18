package io.github.wangnan05563.airmirror.pc.multi

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QualityPolicyTest {

    private fun poolWith(count: Int): TerminalPoolModel {
        val pool = TerminalPoolModel(prefsFile = null)
        for (i in 1..count) {
            pool.add(
                TerminalDescriptor(
                    deviceId = "dev-$i",
                    name = "终端$i",
                    host = "192.168.1.$i",
                    port = 4000 + i,
                ),
            )
        }
        return pool
    }

    private fun activate(pool: TerminalPoolModel, deviceId: String) {
        pool.transition(deviceId, TerminalSessionState.CONNECTING)
        pool.transition(deviceId, TerminalSessionState.READ_ONLY)
        pool.transition(deviceId, TerminalSessionState.REQUESTING)
        pool.transition(deviceId, TerminalSessionState.ACTIVE)
    }

    @Test
    fun `quality profiles follow FR-08 tiers and capabilities`() {
        // 主控 / 聚焦瓦片：画质优先且能力允许 -> 1080p30；否则 720p30
        assertEquals(StreamQuality(1920, 1080, 30), QualityPolicy.resolve(TileQualityRole.FOCUSED))
        assertEquals(StreamQuality(1920, 1080, 30), QualityPolicy.resolve(TileQualityRole.MASTER))
        assertEquals(
            StreamQuality(1280, 720, 30),
            QualityPolicy.resolve(TileQualityRole.FOCUSED, capability = TerminalCapability(supports1080p = false)),
        )
        assertEquals(
            StreamQuality(1280, 720, 30),
            QualityPolicy.resolve(TileQualityRole.MASTER, config = QualityProfileConfig(priority = QualityPriority.FLOW)),
        )
        // 能力上限帧率夹住
        assertEquals(
            12,
            QualityPolicy.resolve(TileQualityRole.MASTER, capability = TerminalCapability(maxFps = 12)).fps,
        )

        // 网格从控预览：画质优先 480p15；流畅优先 360p10（均 ≥10fps）
        assertEquals(StreamQuality(854, 480, 15), QualityPolicy.resolve(TileQualityRole.SLAVE))
        assertEquals(
            StreamQuality(640, 360, 10),
            QualityPolicy.resolve(TileQualityRole.SLAVE, config = QualityProfileConfig(priority = QualityPriority.FLOW)),
        )
        assertTrue(QualityPolicy.resolve(TileQualityRole.SLAVE).fps >= 10)
        assertTrue(QualityPolicy.resolve(TileQualityRole.SLAVE).label == "854x480@15fps")

        // 不可见页：默认暂停解码；可切换为最低帧率
        val paused = QualityPolicy.resolve(TileQualityRole.HIDDEN)
        assertFalse(paused.decodeEnabled)
        assertEquals("已暂停解码", paused.label)
        assertEquals(0, paused.fps)
        val lowest = QualityPolicy.resolve(
            TileQualityRole.HIDDEN,
            config = QualityProfileConfig(hiddenDecodeMode = HiddenDecodeMode.LOWEST_FPS),
        )
        assertTrue(lowest.decodeEnabled)
        assertEquals(StreamQuality(640, 360, 5), lowest)
    }

    @Test
    fun `quality plan assigns roles for 3x3 9 terminals and drops decode on layout switch - AC-14`() {
        val entries = (1..9).map { i ->
            TerminalEntry(
                deviceId = "dev-$i",
                name = "终端$i",
                host = "192.168.1.$i",
                port = 4000 + i,
                sessionState = TerminalSessionState.ACTIVE,
                syncRole = when (i) {
                    1 -> SyncRole.MASTER
                    in 2..9 -> SyncRole.SLAVE
                    else -> SyncRole.NOT_IN_GROUP
                },
            )
        }
        val visibleAll = entries.map { it.deviceId }.toSet()

        // 3×3 同屏 9 台：主控 1080p30（≥20fps），8 台从控 480p15（≥10fps），全部解码
        val grid3 = QualityPolicy.assign(
            entries = entries,
            layout = LayoutMode.GRID_3X3,
            visibleIds = visibleAll,
            focusedId = null,
            syncEnabled = true,
        )
        assertEquals(StreamQuality(1920, 1080, 30), grid3["dev-1"])
        assertEquals(9, grid3.values.count { it.decodeEnabled })
        assertTrue(grid3["dev-1"]!!.fps >= 20)
        (2..9).forEach { i ->
            assertEquals(StreamQuality(854, 480, 15), grid3["dev-$i"])
            assertTrue(grid3["dev-$i"]!!.fps >= 10)
        }

        // 单屏 Tab 聚焦 dev-2：仅聚焦 Tab 解码，其余 8 台暂停解码 -> 资源占用回落
        val single = QualityPolicy.assign(
            entries = entries,
            layout = LayoutMode.SINGLE_TAB,
            visibleIds = visibleAll, // 单屏 Tab 下 Tab 栏仍可见全部设备
            focusedId = "dev-2",
            syncEnabled = true,
        )
        assertEquals(1, single.values.count { it.decodeEnabled })
        assertEquals(StreamQuality(1920, 1080, 30), single["dev-2"])
        (entries.filter { it.deviceId != "dev-2" }).forEach { entry ->
            assertFalse("${entry.deviceId} 应暂停解码", single[entry.deviceId]!!.decodeEnabled)
            assertEquals("已暂停解码", single[entry.deviceId]!!.label)
        }

        // 2×2 第一页 4 台可见：隐藏页 5 台暂停解码
        val grid2 = QualityPolicy.assign(
            entries = entries,
            layout = LayoutMode.GRID_2X2,
            visibleIds = setOf("dev-1", "dev-2", "dev-3", "dev-4"),
            focusedId = "dev-3",
            syncEnabled = true,
        )
        assertEquals(4, grid2.values.count { it.decodeEnabled })
        assertEquals(TileQualityRole.FOCUSED, QualityPolicy.resolveRole(entries[2], LayoutMode.GRID_2X2, setOf("dev-1", "dev-2", "dev-3", "dev-4"), "dev-3", true))
        assertEquals(TileQualityRole.MASTER, QualityPolicy.resolveRole(entries[0], LayoutMode.GRID_2X2, setOf("dev-1", "dev-2", "dev-3", "dev-4"), "dev-3", true))
        assertEquals(TileQualityRole.HIDDEN, QualityPolicy.resolveRole(entries[4], LayoutMode.GRID_2X2, setOf("dev-1", "dev-2", "dev-3", "dev-4"), "dev-3", true))
        (5..9).forEach { i -> assertFalse(grid2["dev-$i"]!!.decodeEnabled) }

        // 不可见模式设为最低帧率时，隐藏终端继续低帧解码
        val lowFps = QualityPolicy.assign(
            entries = entries,
            layout = LayoutMode.GRID_2X2,
            visibleIds = setOf("dev-1", "dev-2", "dev-3", "dev-4"),
            focusedId = "dev-3",
            syncEnabled = true,
            config = QualityProfileConfig(hiddenDecodeMode = HiddenDecodeMode.LOWEST_FPS),
        )
        assertEquals(StreamQuality(640, 360, 5), lowFps["dev-9"])
        assertTrue(lowFps.values.all { it.decodeEnabled })
    }

    @Test
    fun `controller quality plan integrates selected tab preference and narrow window`() {
        val pool = poolWith(9)
        (1..9).forEach { activate(pool, "dev-$it") }
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2", asMaster = false) is SyncMembershipResult.Ok)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))

        val controller = WorkspaceLayoutController(pool)
        pool.setLayout(LayoutMode.GRID_3X3)
        configureSelection(pool, "dev-2")
        controller.sync()
        // 3×3：主控/聚焦 1080p30，其余从控 480p15
        val plan3 = controller.qualityPlan()
        assertEquals(9, plan3.values.count { it.decodeEnabled })
        assertEquals(StreamQuality(1920, 1080, 30), plan3["dev-1"])
        assertEquals(StreamQuality(1920, 1080, 30), plan3["dev-2"])
        assertEquals(StreamQuality(854, 480, 15), plan3["dev-3"])

        // 切单屏 Tab：只有选中的 dev-2 解码，其余暂停
        assertTrue(controller.setLayout(LayoutMode.SINGLE_TAB))
        val singlePlan = controller.qualityPlan()
        assertEquals(1, singlePlan.values.count { it.decodeEnabled })
        assertEquals(StreamQuality(1920, 1080, 30), singlePlan["dev-2"])
        assertFalse(singlePlan["dev-1"]!!.decodeEnabled)

        // 切回 2×2：本页 4 台解码；流畅优先降低档位
        assertTrue(controller.setLayout(LayoutMode.GRID_2X2))
        assertEquals(4, controller.qualityPlan().values.count { it.decodeEnabled })
        assertTrue(pool.setQualityPriority(QualityPriority.FLOW))
        val flowPlan = controller.qualityPlan()
        assertEquals(StreamQuality(1280, 720, 30), flowPlan["dev-1"])
        assertEquals(StreamQuality(1280, 720, 30), flowPlan["dev-2"])
        assertEquals(StreamQuality(640, 360, 10), flowPlan["dev-3"])

        // 窄窗口 3×3 临时降 2×2：可见/解码数量由 9 降为 4
        val narrowController = WorkspaceLayoutController(pool, windowWidth = { 800 })
        pool.setLayout(LayoutMode.GRID_3X3)
        assertEquals(LayoutMode.GRID_2X2, narrowController.effectiveLayout)
        assertEquals(4, narrowController.qualityPlan().values.count { it.decodeEnabled })
    }

    @Test
    fun `quality priority persists in terminals prefs and survives layout saves`() {
        val file = Files.createTempFile("airmirror-quality-", ".json")
        try {
            Files.deleteIfExists(file)
            val pool = TerminalPoolModel(prefsFile = file)
            assertEquals(QualityPriority.QUALITY, pool.qualityPriority)
            val events = ArrayList<TerminalPoolEvent>()
            pool.addListener { events += it }

            assertTrue(pool.setQualityPriority(QualityPriority.FLOW))
            assertFalse(pool.setQualityPriority(QualityPriority.FLOW))
            assertEquals(QualityPriority.FLOW, pool.qualityPriority)
            assertTrue(events.any { it is TerminalPoolEvent.QualityPriorityChanged && it.priority == QualityPriority.FLOW })
            assertEquals(1, events.count { it is TerminalPoolEvent.QualityPriorityChanged })

            // 布局保存不应丢失画质偏好
            pool.setLayout(LayoutMode.GRID_3X3)
            assertEquals(QualityPriority.FLOW, TerminalPoolModel(prefsFile = file).qualityPriority)

            // 旧版 terminals.json（无 qualityPriority 字段）回退默认画质优先
            Files.writeString(file, "{\"version\":1,\"layout\":\"GRID_2X2\",\"entries\":[]}\n", Charsets.UTF_8)
            val legacy = TerminalPoolModel(prefsFile = file)
            assertEquals(QualityPriority.QUALITY, legacy.qualityPriority)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    private fun configureSelection(pool: TerminalPoolModel, deviceId: String) {
        pool.select(deviceId)
    }
}