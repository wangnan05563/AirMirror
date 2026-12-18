package io.github.wangnan05563.airmirror.pc.multi

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.GraphicsEnvironment
import java.io.File
import javax.swing.SwingUtilities

/** FR-17 / AC-11：批量签到入口与确认面板专项测试。 */
class BatchCheckinConfirmTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun desc(i: Int) = TerminalDescriptor(
        deviceId = "dev-$i",
        name = "终端$i",
        host = "192.168.1.$i",
        port = 4000 + i,
        androidVersion = "Android 14",
        source = TerminalSource.PAIRED,
    )

    private fun activate(pool: TerminalPoolModel, id: String) {
        assertTrue(pool.transition(id, TerminalSessionState.CONNECTING))
        assertTrue(pool.transition(id, TerminalSessionState.READ_ONLY))
        assertTrue(pool.transition(id, TerminalSessionState.REQUESTING))
        assertTrue(pool.transition(id, TerminalSessionState.ACTIVE))
    }

    /** 4 台：dev-1/2/3 ACTIVE，dev-4 只读未授权；同步组 dev-1（主控）/dev-2（暂停）；dev-3 组外。 */
    private fun fixture(key: String): TerminalPoolModel {
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "$key-terminals.json").toPath(), nowMs = { 1_000L })
        (1..4).forEach { pool.add(desc(it)) }
        activate(pool, "dev-1")
        activate(pool, "dev-2")
        activate(pool, "dev-3")
        assertTrue(pool.transition("dev-4", TerminalSessionState.CONNECTING))
        assertTrue(pool.transition("dev-4", TerminalSessionState.READ_ONLY))
        assertTrue(pool.joinSync("dev-1", asMaster = true) is SyncMembershipResult.Ok)
        assertTrue(pool.joinSync("dev-2") is SyncMembershipResult.Ok)
        assertEquals(SyncToggleResult.Ok(true), pool.setSyncEnabled(true))
        assertTrue(pool.pauseSync("dev-2"))
        assertEquals(SyncRole.PAUSED, pool.get("dev-2")?.syncRole)
        return pool
    }

    @Test
    fun `toolbar batch button opens confirm panel with default active sync members steps and eta - FR17`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = fixture("batch-open")
        var view: MultiTerminalWorkspaceView? = null
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool = pool)
            view!!.setSize(1200, 760)
            view!!.doLayout()
        }
        val v = view!!
        try {
            assertEquals("批量签到", v.batchCheckinButton.text)
            assertTrue(SwingUtilities.isDescendingFrom(v.batchCheckinButton, v))
            SwingUtilities.invokeAndWait { v.batchCheckinButton.doClick() }
            val dialog = v.lastBatchCheckinDialog
            assertNotNull(dialog)
            val d = dialog!!
            assertTrue(d.isVisible)

            // 全部终端列出；默认勾选同步组内 ACTIVE（含暂停成员），组外 ACTIVE 不默认勾选，只读不可选
            assertEquals(listOf("dev-1", "dev-2", "dev-3", "dev-4"), d.targetChecks.keys.toList())
            assertTrue(d.targetChecks.getValue("dev-1").isSelected)
            assertTrue(d.targetChecks.getValue("dev-2").isSelected)
            assertFalse(d.targetChecks.getValue("dev-3").isSelected)
            assertFalse(d.targetChecks.getValue("dev-4").isSelected)
            assertTrue(d.targetChecks.getValue("dev-3").isEnabled)
            assertFalse(d.targetChecks.getValue("dev-4").isEnabled)
            assertTrue(d.targetChecks.getValue("dev-4").toolTipText!!.contains("未授权"))
            assertEquals(listOf("dev-1", "dev-2"), d.selectedTargetIds)

            // 内置序列摘要：2 步；预计耗时 = 步骤数 × 单步间隔 × 目标台数
            assertEquals("默认签到（打开签到页 → 点击签到），共 2 步", d.sequenceLabel.text)
            assertEquals(2, BatchCheckinBuiltIn.STEPS.size)
            assertEquals(2_000L, BatchCheckinBuiltIn.estimateDurationMs(2))
            assertEquals("已选 2 台", d.selectedCountLabel.text)
            assertEquals("预计耗时约 2 秒（2 步 × 500 ms × 2 台）", d.etaLabel.text)
            assertTrue(d.sequenceLabel.text.contains("2 步"))
            assertNotNull(d.titleLabel.text)
            assertEquals("开始签到", d.startButton.text)
            assertEquals("取消", d.cancelButton.text)
            assertTrue(d.startButton.isEnabled)
            d.dispose()
        } finally {
            SwingUtilities.invokeAndWait { v.lastBatchCheckinDialog?.dispose(); v.removeAll() }
        }
    }

    @Test
    fun `confirm panel targets can be added or removed and eta updates with selected count - FR17`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = fixture("batch-select")
        var view: MultiTerminalWorkspaceView? = null
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(pool = pool)
            view!!.setSize(1200, 760)
            view!!.doLayout()
        }
        val v = view!!
        try {
            SwingUtilities.invokeAndWait { v.batchCheckinButton.doClick() }
            val d = v.lastBatchCheckinDialog!!
            assertTrue(d.startButton.isEnabled)

            // 取消勾选默认目标 dev-1 / dev-2 → 0 台时禁用开始并更新 ETA
            SwingUtilities.invokeAndWait { d.targetChecks.getValue("dev-1").doClick() }
            assertEquals(listOf("dev-2"), d.selectedTargetIds)
            assertEquals("已选 1 台", d.selectedCountLabel.text)
            assertEquals("预计耗时约 1 秒（2 步 × 500 ms × 1 台）", d.etaLabel.text)
            SwingUtilities.invokeAndWait { d.targetChecks.getValue("dev-2").doClick() }
            assertTrue(d.selectedTargetIds.isEmpty())
            assertFalse(d.startButton.isEnabled)
            assertEquals("已选 0 台", d.selectedCountLabel.text)
            assertEquals("预计耗时约 0 秒（2 步 × 500 ms × 0 台）", d.etaLabel.text)

            // 增选组外已授权 dev-3 与重新勾选 dev-1，按设备池顺序输出
            SwingUtilities.invokeAndWait { d.targetChecks.getValue("dev-3").doClick() }
            SwingUtilities.invokeAndWait { d.targetChecks.getValue("dev-1").doClick() }
            assertTrue(d.startButton.isEnabled)
            assertEquals(listOf("dev-1", "dev-3"), d.selectedTargetIds)
            assertEquals("已选 2 台", d.selectedCountLabel.text)
            assertEquals("预计耗时约 2 秒（2 步 × 500 ms × 2 台）", d.etaLabel.text)
            d.dispose()
        } finally {
            SwingUtilities.invokeAndWait { v.lastBatchCheckinDialog?.dispose(); v.removeAll() }
        }
    }

    @Test
    fun `start submits selected targets while cancel closes without execution - FR17`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val pool = fixture("batch-actions")
        val started = ArrayList<List<String>>()
        var view: MultiTerminalWorkspaceView? = null
        SwingUtilities.invokeAndWait {
            view = MultiTerminalWorkspaceView(
                pool = pool,
                onBatchStart = { ids -> started += ids },
            )
            view!!.setSize(1200, 760)
            view!!.doLayout()
        }
        val v = view!!
        try {
            // 取消：关闭面板、不产生开始目标与回调
            SwingUtilities.invokeAndWait { v.batchCheckinButton.doClick() }
            val first = v.lastBatchCheckinDialog!!
            SwingUtilities.invokeAndWait { first.cancelButton.doClick() }
            assertTrue(first.cancelled)
            assertFalse(first.isVisible)
            assertNull(first.startedTargetIds)
            assertTrue(started.isEmpty())
            assertNull(v.lastBatchStartTargets)

            // 再次打开默认目标恢复；调整后点击开始签到
            SwingUtilities.invokeAndWait { v.batchCheckinButton.doClick() }
            val second = v.lastBatchCheckinDialog!!
            assertTrue(second !== first)
            assertEquals(listOf("dev-1", "dev-2"), second.selectedTargetIds)
            SwingUtilities.invokeAndWait { second.targetChecks.getValue("dev-2").doClick() }
            SwingUtilities.invokeAndWait { second.targetChecks.getValue("dev-3").doClick() }
            SwingUtilities.invokeAndWait { second.startButton.doClick() }
            assertEquals(listOf(listOf("dev-1", "dev-3")), started)
            assertEquals(listOf("dev-1", "dev-3"), v.lastBatchStartTargets)
            assertEquals(listOf("dev-1", "dev-3"), second.startedTargetIds)
            assertFalse(second.isVisible)
            assertFalse(second.cancelled)
        } finally {
            SwingUtilities.invokeAndWait { v.lastBatchCheckinDialog?.dispose(); v.removeAll() }
        }
    }
}