package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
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
import java.util.concurrent.atomic.AtomicInteger
import javax.swing.SwingUtilities

/** FR-19 / AC-11：批量签到逐台进度面板与「取消剩余」交互专项测试。 */
class BatchCheckinProgressTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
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

    private class Fixture(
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
            transports.getValue(deviceId).sent
                .mapNotNull { runCatching { ControlPacketCodec.decode(it) }.getOrNull() }
                .filter { it.op == ControlPacketCodec.OP_INPUT }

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
            assertEquals(2, tapPackets.size)
            tapPackets.map { it.seq!! }.forEach { sendStat(deviceId, it) }
        }
    }

    private fun fixture(deviceCount: Int, tag: String): Fixture {
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "progress-$tag.json").toPath(), nowMs = { 1_000L })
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

    @Test
    fun `progress presenter computes per-device rows, progress percent and cancel states - FR19`() {
        val items = listOf(
            BatchCheckinItem("dev-1", "终端1", 2),
            BatchCheckinItem("dev-2", "终端2", 2, BatchItemStatus.RUNNING, currentStep = 1),
            BatchCheckinItem(
                "dev-3", "终端3", 2, BatchItemStatus.FAILED, currentStep = 1, failedStep = 1,
                errorCode = BatchCheckinRunner.ERROR_INJECTION_FAILED,
                message = "步骤 1 注入失败（injection_failed，seq=2 injected=0）",
            ),
            BatchCheckinItem(
                "dev-4", "终端4", 2, BatchItemStatus.UNAUTHORIZED,
                errorCode = BatchCheckinRunner.ERROR_UNAUTHORIZED, message = "终端未授权",
            ),
            BatchCheckinItem("dev-5", "终端5", 2, BatchItemStatus.SUCCESS, currentStep = 2),
            BatchCheckinItem(
                "dev-6", "终端6", 2, BatchItemStatus.TIMEOUT, currentStep = 1, failedStep = 1,
                errorCode = BatchCheckinRunner.ERROR_TIMEOUT,
                message = "步骤 1 超时（timeout，未收到有效 input_stats）",
            ),
        )
        val initial = BatchCheckinProgressPresenter.present(
            BatchCheckinSnapshot(running = true, items = items, startedAtMs = 1_000L, finishedAtMs = null),
        )
        assertEquals("正在批量签到", initial.title)
        assertEquals("4 / 6", initial.countText)
        assertEquals("已完成 4 / 6 台", initial.footerText)
        assertEquals("正在按 2 步序列逐台执行。", initial.message)
        assertEquals(66, initial.progressPercent)
        assertTrue(initial.cancelEnabled)
        assertEquals("取消剩余", initial.cancelText)
        assertEquals(listOf("dev-1", "dev-2", "dev-3", "dev-4", "dev-5", "dev-6"), initial.rows.map { it.deviceId })
        assertEquals("等待中", initial.rows[0].statusText)
        assertEquals("执行中 1/2 步", initial.rows[1].statusText)
        assertTrue(initial.rows[2].statusText.startsWith("失败："))
        assertTrue(initial.rows[2].statusText.contains("injected=0"))
        assertEquals("未授权：终端未授权", initial.rows[3].statusText)
        assertEquals("已执行（注入成功）", initial.rows[4].statusText)
        assertTrue(initial.rows[5].statusText.startsWith("超时："))

        val cancellingItems = items.map { item ->
            when (item.deviceId) {
                "dev-1" -> item.copy(
                    status = BatchItemStatus.CANCELLED,
                    errorCode = BatchCheckinRunner.ERROR_CANCELLED,
                    message = BatchCheckinRunner.CANCEL_REASON,
                )
                "dev-2" -> item.copy(
                    status = BatchItemStatus.CANCELLED,
                    currentStep = 1,
                    errorCode = BatchCheckinRunner.ERROR_CANCELLED,
                    message = "用户取消剩余（已完成当前步骤）",
                )
                else -> item
            }
        }
        val cancelling = BatchCheckinProgressPresenter.present(
            BatchCheckinSnapshot(
                running = true,
                items = cancellingItems,
                startedAtMs = 1_000L,
                finishedAtMs = null,
                cancelRequested = true,
            ),
        )
        assertEquals("正在批量签到", cancelling.title)
        assertEquals("6 / 6", cancelling.countText)
        assertEquals("已完成 6 / 6 台", cancelling.footerText)
        assertEquals("正在取消剩余……", cancelling.message)
        assertEquals(100, cancelling.progressPercent)
        assertFalse(cancelling.cancelEnabled)
        assertEquals("正在取消剩余…", cancelling.cancelText)
        assertEquals("已取消：用户取消剩余", cancelling.rows[0].statusText)
        assertTrue(cancelling.rows[1].statusText.contains("已完成当前步骤"))

        val finished = BatchCheckinProgressPresenter.present(
            BatchCheckinSnapshot(
                running = false,
                items = cancellingItems,
                startedAtMs = 1_000L,
                finishedAtMs = 2_500L,
                cancelRequested = true,
            ),
        )
        assertEquals("批量签到进度", finished.title)
        assertEquals("批量签到已结束。", finished.message)
        assertFalse(finished.cancelEnabled)
        assertEquals("取消剩余", finished.cancelText)
    }

    @Test
    fun `progress dialog renders per-device statuses, progress bar and cancel state - FR19`() {
        assumeFalse("进度面板测试需要图形环境", GraphicsEnvironment.isHeadless())
        val f = fixture(1, "dialog")
        val cancelCalls = AtomicInteger()
        var dialog: BatchCheckinProgressDialog? = null
        val items = listOf(
            BatchCheckinItem("dev-1", "终端1", 2),
            BatchCheckinItem("dev-2", "终端2", 2, BatchItemStatus.RUNNING, currentStep = 1),
            BatchCheckinItem(
                "dev-3", "终端3", 2, BatchItemStatus.FAILED, currentStep = 1, failedStep = 1,
                errorCode = BatchCheckinRunner.ERROR_INJECTION_FAILED,
                message = "步骤 1 注入失败（injection_failed，seq=2 injected=0）",
            ),
            BatchCheckinItem(
                "dev-4", "终端4", 2, BatchItemStatus.UNAUTHORIZED,
                errorCode = BatchCheckinRunner.ERROR_UNAUTHORIZED, message = "终端未授权",
            ),
            BatchCheckinItem("dev-5", "终端5", 2, BatchItemStatus.SUCCESS, currentStep = 2),
            BatchCheckinItem(
                "dev-6", "终端6", 2, BatchItemStatus.TIMEOUT, currentStep = 1, failedStep = 1,
                errorCode = BatchCheckinRunner.ERROR_TIMEOUT,
                message = "步骤 1 超时（timeout，未收到有效 input_stats）",
            ),
        )
        val initial = BatchCheckinSnapshot(
            running = true,
            items = items,
            startedAtMs = 1_000L,
            finishedAtMs = null,
            cancelRequested = false,
        )
        try {
            SwingUtilities.invokeAndWait {
                dialog = BatchCheckinProgressDialog(null, f.pool, onCancelRemaining = { cancelCalls.incrementAndGet() })
                dialog!!.render(initial)
            }
            SwingUtilities.invokeAndWait {
                val d = dialog!!
                assertEquals("正在批量签到", d.titleLabel.text)
                assertEquals("4 / 6", d.countLabel.text)
                assertEquals("已完成 4 / 6 台", d.footerLabel.text)
                assertEquals(66, d.progressBar.value)
                assertEquals("正在按 2 步序列逐台执行。", d.messageLabel.text)
                assertTrue(d.cancelRemainingButton.isEnabled)
                assertEquals("取消剩余", d.cancelRemainingButton.text)
                assertEquals(6, d.rowsContainer.componentCount)
                assertEquals("等待中", d.statusText("dev-1"))
                assertEquals("执行中 1/2 步", d.statusText("dev-2"))
                assertEquals("batch-progress-status-dev-2", d.rowStatusLabels["dev-2"]?.name)
                assertTrue(d.statusText("dev-3")!!.startsWith("失败："))
                assertTrue(d.statusText("dev-3")!!.contains("injected=0"))
                assertEquals("未授权：终端未授权", d.statusText("dev-4"))
                assertEquals("已执行（注入成功）", d.statusText("dev-5"))
                assertTrue(d.statusText("dev-6")!!.startsWith("超时："))

                // 点击「取消剩余」：按钮立即禁用并变为取消中，回调只触发一次
                d.cancelRemainingButton.doClick()
                assertEquals(1, cancelCalls.get())
                assertEquals(1, d.cancelRequestClicks)
                assertFalse(d.cancelRemainingButton.isEnabled)
                assertEquals("正在取消剩余…", d.cancelRemainingButton.text)
                assertFalse("重复请求取消不得重复回调", d.requestCancelRemaining())
                assertEquals(1, cancelCalls.get())
            }

            // 等待中的终端立即已取消；在途终端在步骤完成后标已取消并带原因
            val cancelling = initial.copy(
                cancelRequested = true,
                items = items.map { item ->
                    when (item.deviceId) {
                        "dev-1" -> item.copy(
                            status = BatchItemStatus.CANCELLED,
                            errorCode = BatchCheckinRunner.ERROR_CANCELLED,
                            message = BatchCheckinRunner.CANCEL_REASON,
                        )
                        "dev-2" -> item.copy(
                            status = BatchItemStatus.CANCELLED,
                            currentStep = 1,
                            errorCode = BatchCheckinRunner.ERROR_CANCELLED,
                            message = "用户取消剩余（已完成当前步骤）",
                        )
                        else -> item
                    }
                },
            )
            SwingUtilities.invokeAndWait {
                val d = dialog!!
                d.render(cancelling)
                assertEquals("正在取消剩余……", d.messageLabel.text)
                assertEquals("6 / 6", d.countLabel.text)
                assertEquals("已完成 6 / 6 台", d.footerLabel.text)
                assertEquals(100, d.progressBar.value)
                assertFalse(d.cancelRemainingButton.isEnabled)
                assertEquals("正在取消剩余…", d.cancelRemainingButton.text)
                assertTrue(d.statusText("dev-1")!!.startsWith("已取消：用户取消剩余"))
                assertTrue(d.statusText("dev-2")!!.contains("已完成当前步骤"))
                assertFalse("取消中重复点击不触发回调", d.requestCancelRemaining())
                assertEquals(1, cancelCalls.get())
            }

            val finished = cancelling.copy(running = false, finishedAtMs = 2_500L)
            SwingUtilities.invokeAndWait {
                val d = dialog!!
                d.render(finished)
                assertEquals("批量签到进度", d.titleLabel.text)
                assertEquals("批量签到已结束。", d.messageLabel.text)
                assertEquals("6 / 6", d.countLabel.text)
                assertEquals(100, d.progressBar.value)
                assertFalse(d.cancelRemainingButton.isEnabled)
                assertEquals("取消剩余", d.cancelRemainingButton.text)
                assertFalse(d.requestCancelRemaining())
                assertNotNull(d.rowStatusLabels["dev-1"])
            }
        } finally {
            SwingUtilities.invokeAndWait { dialog?.dispose() }
        }
    }

    @Test
    fun `workspace opens progress dialog on batch start and cancel button cancels remaining - FR19`() {
        assumeFalse("进度面板测试需要图形环境", GraphicsEnvironment.isHeadless())
        val f = fixture(3, "workspace")
        val view = MultiTerminalWorkspaceView(pool = f.pool, sessionManager = f.manager)
        var confirm: BatchCheckinConfirmDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                confirm = view.buildBatchCheckinDialog()
                // 默认勾选仅包含同步组内终端；本用例未加入同步组，手动勾选全部已授权目标。
                confirm!!.targetChecks.values.forEach { check -> if (!check.isSelected) check.doClick() }
                confirm!!.start()
            }
            val progress = view.lastBatchProgressDialog
            assertNotNull("确认开始签到后应打开逐台进度面板", progress)
            assertEquals(listOf("dev-1", "dev-2", "dev-3"), view.lastBatchStartTargets)
            assertEquals(2, f.inputPackets("dev-1").size)
            assertTrue(f.inputPackets("dev-2").isEmpty())

            SwingUtilities.invokeAndWait {
                val d = progress!!
                assertTrue(d.isVisible)
                assertEquals("正在批量签到", d.titleLabel.text)
                assertEquals("0 / 3", d.countLabel.text)
                assertEquals("已完成 0 / 3 台", d.footerLabel.text)
                assertEquals(0, d.progressBar.value)
                assertEquals("执行中 1/2 步", d.statusText("dev-1"))
                assertEquals("等待中", d.statusText("dev-2"))
                assertEquals("等待中", d.statusText("dev-3"))
                assertTrue(d.cancelRemainingButton.isEnabled)
                d.cancelRemainingButton.doClick()
            }

            // 点击取消剩余后：未开始终端立即标已取消，当前终端保留执行中直到当前步骤收口
            SwingUtilities.invokeAndWait {
                val d = progress!!
                assertEquals("正在取消剩余……", d.messageLabel.text)
                assertFalse(d.cancelRemainingButton.isEnabled)
                assertEquals("正在取消剩余…", d.cancelRemainingButton.text)
                assertEquals("执行中 1/2 步", d.statusText("dev-1"))
                assertEquals("已取消：用户取消剩余", d.statusText("dev-2"))
                assertEquals("已取消：用户取消剩余", d.statusText("dev-3"))
                assertEquals("2 / 3", d.countLabel.text)
                assertEquals("已完成 2 / 3 台", d.footerLabel.text)
                assertEquals(66, d.progressBar.value)
            }
            val runner = view.batchRunner!!
            assertTrue(runner.snapshot().cancelRequested)
            assertTrue(runner.isRunning)
            assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-2")?.batchState)
            assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-3")?.batchState)

            // 当前步骤 1 完成后停止，不重发步骤 2；剩余终端零注入
            f.ackLastTap("dev-1")
            view.runBatchTick(System.currentTimeMillis() + 100L)
            SwingUtilities.invokeAndWait { }
            assertFalse(runner.isRunning)
            assertEquals(2, f.inputPackets("dev-1").size)
            assertTrue(f.inputPackets("dev-2").isEmpty())
            assertTrue(f.inputPackets("dev-3").isEmpty())
            assertEquals(BatchTaskState.Cancelled, f.pool.get("dev-1")?.batchState)
            SwingUtilities.invokeAndWait {
                val d = progress!!
                assertEquals("批量签到进度", d.titleLabel.text)
                assertEquals("3 / 3", d.countLabel.text)
                assertEquals("已完成 3 / 3 台", d.footerLabel.text)
                assertEquals(100, d.progressBar.value)
                assertTrue(d.statusText("dev-1")!!.contains("已完成当前步骤"))
                assertTrue(d.statusText("dev-1")!!.startsWith("已取消："))
                assertEquals("已取消：用户取消剩余", d.statusText("dev-2"))
                assertFalse(d.cancelRemainingButton.isEnabled)
            }
        } finally {
            SwingUtilities.invokeAndWait {
                view.lastBatchProgressDialog?.dispose()
                view.lastBatchResultDialog?.dispose()
                confirm?.dispose()
            }
            view.removeAll()
        }
    }
}