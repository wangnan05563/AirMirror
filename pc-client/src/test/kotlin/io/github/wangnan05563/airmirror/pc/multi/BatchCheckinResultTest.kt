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
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities

/** FR-20 / AC-11 / AC-12：批量签到结果汇总、逐台明细、失败项一键重试与事件日志。 */
class BatchCheckinResultTest {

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
        val pool = TerminalPoolModel(prefsFile = File(tmp.root, "result-$tag.json").toPath(), nowMs = { 1_000L })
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

    private fun sampleMixedSnapshot(): BatchCheckinSnapshot = BatchCheckinSnapshot(
        running = false,
        startedAtMs = 1_000L,
        finishedAtMs = 3_500L,
        cancelRequested = true,
        items = listOf(
            BatchCheckinItem("dev-1", "终端1", 2, BatchItemStatus.SUCCESS, currentStep = 2),
            BatchCheckinItem(
                "dev-2",
                "终端2",
                2,
                BatchItemStatus.FAILED,
                currentStep = 1,
                failedStep = 1,
                errorCode = BatchCheckinRunner.ERROR_INJECTION_FAILED,
                message = "步骤 1 注入失败（injection_failed，seq=2 injected=0）",
            ),
            BatchCheckinItem(
                "dev-3",
                "终端3",
                2,
                BatchItemStatus.TIMEOUT,
                currentStep = 2,
                failedStep = 2,
                errorCode = BatchCheckinRunner.ERROR_TIMEOUT,
                message = "步骤 2 超时（timeout，未收到有效 input_stats）",
            ),
            BatchCheckinItem(
                "dev-4",
                "终端4",
                2,
                BatchItemStatus.UNAUTHORIZED,
                errorCode = BatchCheckinRunner.ERROR_UNAUTHORIZED,
                message = "终端未授权或已失去控制权限（只读（未授权））",
            ),
            BatchCheckinItem(
                "dev-5",
                "终端5",
                2,
                BatchItemStatus.CANCELLED,
                errorCode = BatchCheckinRunner.ERROR_CANCELLED,
                message = BatchCheckinRunner.CANCEL_REASON,
            ),
            BatchCheckinItem("dev-6", "终端6", 2, BatchItemStatus.SUCCESS, currentStep = 2),
        ),
    )

    @Test
    fun `result presenter summarizes counts, details and retryable targets - FR20`() {
        val snapshot = sampleMixedSnapshot()
        val view = BatchCheckinResultPresenter.present(snapshot)
        assertEquals("签到完成", view.title)
        assertEquals(2, view.summary.success)
        assertEquals(2, view.summary.failed) // FAILED + TIMEOUT 统一计入「失败」
        assertEquals(1, view.summary.unauthorized)
        assertEquals(1, view.summary.cancelled)
        assertEquals(6, view.summary.total)
        assertEquals(3, view.summary.retryableCount)
        assertEquals("成功 2 台，失败 2 台，未授权 1 台，已取消 1 台。", view.summaryText)
        assertEquals("PARTIAL", view.resultCode)
        assertEquals(listOf("dev-2", "dev-3", "dev-4"), view.retryableIds)
        assertTrue(view.showRetry)
        assertEquals("重试失败项（3）", view.retryButtonText)
        assertTrue(view.descriptionText.contains("MVP「成功」表示协议层两步注入均成功"))
        assertTrue(view.descriptionText.contains("保留已完成终端"))

        val rows = view.rows.associateBy { it.deviceId }
        assertEquals("已执行（注入成功）", rows.getValue("dev-1").statusText)
        assertEquals("已完成 2/2 步", rows.getValue("dev-1").detailText)
        assertFalse(rows.getValue("dev-1").retryable)
        assertTrue(rows.getValue("dev-2").statusText.startsWith("失败："))
        assertEquals("失败步骤：第 1 步；错误码：injection_failed", rows.getValue("dev-2").detailText)
        assertTrue(rows.getValue("dev-2").retryable)
        assertTrue(rows.getValue("dev-3").statusText.startsWith("超时："))
        assertEquals("失败步骤：第 2 步；错误码：timeout", rows.getValue("dev-3").detailText)
        assertTrue(rows.getValue("dev-3").retryable)
        assertEquals("未授权：终端未授权或已失去控制权限（只读（未授权））", rows.getValue("dev-4").statusText)
        assertEquals("错误码：unauthorized", rows.getValue("dev-4").detailText)
        assertTrue(rows.getValue("dev-4").retryable)
        assertEquals("已取消：用户取消剩余", rows.getValue("dev-5").statusText)
        assertEquals("错误码：user_cancelled", rows.getValue("dev-5").detailText)
        assertFalse(rows.getValue("dev-5").retryable)
        assertEquals(listOf("dev-2", "dev-3", "dev-4"), BatchCheckinResultPresenter.retryableDeviceIds(snapshot))
    }

    @Test
    fun `result summary handles all-success, all-cancelled and failure-only rounds - FR20`() {
        fun snapshot(vararg items: BatchCheckinItem) = BatchCheckinSnapshot(
            running = false,
            items = items.toList(),
            startedAtMs = 1_000L,
            finishedAtMs = 2_000L,
        )
        val ok = BatchCheckinResultPresenter.present(
            snapshot(
                BatchCheckinItem("a", "A", 2, BatchItemStatus.SUCCESS, currentStep = 2),
                BatchCheckinItem("b", "B", 2, BatchItemStatus.SUCCESS, currentStep = 2),
            ),
        )
        assertEquals("成功 2 台，失败 0 台，未授权 0 台。", ok.summaryText)
        assertEquals("OK", ok.resultCode)
        assertFalse(ok.showRetry)
        assertTrue(ok.retryableIds.isEmpty())

        val cancelled = BatchCheckinResultPresenter.present(
            snapshot(
                BatchCheckinItem(
                    "a", "A", 2, BatchItemStatus.CANCELLED,
                    errorCode = BatchCheckinRunner.ERROR_CANCELLED, message = BatchCheckinRunner.CANCEL_REASON,
                ),
                BatchCheckinItem(
                    "b", "B", 2, BatchItemStatus.CANCELLED,
                    errorCode = BatchCheckinRunner.ERROR_CANCELLED, message = BatchCheckinRunner.CANCEL_REASON,
                ),
            ),
        )
        assertEquals("成功 0 台，失败 0 台，未授权 0 台，已取消 2 台。", cancelled.summaryText)
        assertEquals("CANCELLED", cancelled.resultCode)
        assertFalse(cancelled.showRetry)

        val unauthorized = BatchCheckinResultPresenter.present(
            snapshot(
                BatchCheckinItem(
                    "a", "A", 2, BatchItemStatus.UNAUTHORIZED,
                    errorCode = BatchCheckinRunner.ERROR_UNAUTHORIZED, message = "终端未授权",
                ),
            ),
        )
        assertEquals("成功 0 台，失败 0 台，未授权 1 台。", unauthorized.summaryText)
        assertEquals("FAILED", unauthorized.resultCode)
        assertTrue(unauthorized.showRetry)
        assertEquals(listOf("a"), unauthorized.retryableIds)
        assertEquals("重试失败项（1）", unauthorized.retryButtonText)

        val partialCancel = BatchCheckinResultPresenter.present(
            snapshot(
                BatchCheckinItem("a", "A", 2, BatchItemStatus.SUCCESS, currentStep = 2),
                BatchCheckinItem(
                    "b", "B", 2, BatchItemStatus.CANCELLED,
                    errorCode = BatchCheckinRunner.ERROR_CANCELLED, message = BatchCheckinRunner.CANCEL_REASON,
                ),
            ),
        )
        assertEquals("PARTIAL", partialCancel.resultCode)

        val timeoutOnly = BatchCheckinResultPresenter.present(
            snapshot(
                BatchCheckinItem(
                    "a", "A", 2, BatchItemStatus.TIMEOUT, currentStep = 1, failedStep = 1,
                    errorCode = BatchCheckinRunner.ERROR_TIMEOUT,
                ),
            ),
        )
        assertEquals(1, timeoutOnly.summary.failed)
        assertEquals("FAILED", timeoutOnly.resultCode)
        assertEquals(listOf("a"), timeoutOnly.retryableIds)
        assertEquals("失败步骤：第 1 步；错误码：timeout", timeoutOnly.rows.single().detailText)
    }

    @Test
    fun `result logs minimal batch audit fields without device addresses or names - AC12`() {
        val snapshot = sampleMixedSnapshot()
        val summary = BatchCheckinResultPresenter.summarize(snapshot)
        val log = EventLogModel(capacity = 10, nowMs = { 5_000L })
        val record = log.record(
            eventType = MultiTerminalWorkspaceView.EVENT_BATCH_CHECKIN,
            resultCode = summary.resultCode(),
            terminalCount = snapshot.items.size,
            durationMs = (snapshot.finishedAtMs ?: snapshot.startedAtMs) - snapshot.startedAtMs,
        )
        assertEquals(5_000L, record.atMs)
        assertEquals("batch_checkin", record.eventType)
        assertEquals("PARTIAL", record.resultCode)
        assertEquals(6, record.terminalCount)
        assertEquals(2_500L, record.durationMs)
        // 事件模型仅暴露时间/事件/结果码/台数/耗时五个字段，不携带名称、地址、坐标或输入文本。
        assertEquals(5, TerminalEventRecord::class.java.declaredFields.size)
        val rendered = record.toString()
        assertTrue(rendered.contains("batch_checkin"))
        assertTrue(rendered.contains("PARTIAL"))
        assertFalse(rendered.contains("终端"))
        assertFalse(rendered.contains("192.168"))
    }

    @Test
    fun `result dialog shows summary, toggles details and requests retry once - FR20`() {
        assumeFalse("结果弹窗测试需要图形环境", GraphicsEnvironment.isHeadless())
        val f = fixture(1, "dialog")
        val snapshot = sampleMixedSnapshot()
        val retriedIds = AtomicReference<List<String>>(emptyList())
        var dialog: BatchCheckinResultDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                dialog = BatchCheckinResultDialog(null, f.pool, snapshot) { retriedIds.set(it) }
            }
            SwingUtilities.invokeAndWait {
                val d = dialog!!
                assertEquals("签到完成", d.title)
                assertEquals("签到完成", d.titleLabel.text)
                assertEquals("成功 2 台，失败 2 台，未授权 1 台，已取消 1 台。", d.summaryLabel.text)
                assertEquals(6, d.rowsContainer.componentCount)
                assertEquals("batch-result-status-dev-2", d.rowStatusLabels["dev-2"]?.name)
                assertEquals("成功 2 台，失败 2 台，未授权 1 台，已取消 1 台。", d.lastViewState?.summaryText)
                assertEquals("失败步骤：第 1 步；错误码：injection_failed", d.detailText("dev-2"))
                assertEquals("错误码：unauthorized", d.detailText("dev-4"))
                assertTrue(d.retryButton.isVisible)
                assertTrue(d.retryButton.isEnabled)
                assertEquals("重试失败项（3）", d.retryButton.text)
                assertTrue(d.detailsExpanded)
                assertTrue(d.detailScroll.isVisible)

                assertFalse(d.toggleDetails())
                assertFalse(d.detailScroll.isVisible)
                assertEquals("展开明细", d.detailToggleButton.text)
                assertTrue(d.toggleDetails())
                assertTrue(d.detailScroll.isVisible)
                assertEquals("收起明细", d.detailToggleButton.text)

                d.retryButton.doClick()
                assertEquals(1, d.retryClicks)
                assertEquals(listOf("dev-2", "dev-3", "dev-4"), retriedIds.get())
                assertEquals(listOf("dev-2", "dev-3", "dev-4"), d.lastRetryRequestedIds)
                assertFalse(d.retryButton.isEnabled)
                assertEquals("正在重试…", d.retryButton.text)
                assertFalse("重复点击重试不得重复触发回调", d.requestRetry())
                assertEquals(1, d.retryClicks)
            }
        } finally {
            SwingUtilities.invokeAndWait { dialog?.dispose() }
        }

        val okDialog = AtomicReference<BatchCheckinResultDialog>()
        try {
            SwingUtilities.invokeAndWait {
                okDialog.set(
                    BatchCheckinResultDialog(
                        null,
                        f.pool,
                        BatchCheckinSnapshot(
                            running = false,
                            items = listOf(BatchCheckinItem("dev-1", "终端1", 2, BatchItemStatus.SUCCESS, currentStep = 2)),
                            startedAtMs = 1_000L,
                            finishedAtMs = 1_500L,
                        ),
                    ),
                )
            }
            SwingUtilities.invokeAndWait {
                val d = okDialog.get()
                assertEquals("成功 1 台，失败 0 台，未授权 0 台。", d.summaryLabel.text)
                assertFalse(d.retryButton.isVisible)
                assertFalse(d.requestRetry())
                d.closeButton.doClick()
            }
        } finally {
            SwingUtilities.invokeAndWait { okDialog.get()?.dispose() }
        }
    }

    @Test
    fun `workspace shows result dialog, logs summary and retries only failed terminal - FR20 AC11 AC12`() {
        assumeFalse("结果弹窗集成测试需要图形环境", GraphicsEnvironment.isHeadless())
        val f = fixture(2, "workspace")
        val view = MultiTerminalWorkspaceView(pool = f.pool, sessionManager = f.manager)
        var confirm: BatchCheckinConfirmDialog? = null
        val firstResult = AtomicReference<BatchCheckinResultDialog>()
        val retryResult = AtomicReference<BatchCheckinResultDialog>()
        try {
            val startMs = System.currentTimeMillis()
            SwingUtilities.invokeAndWait {
                confirm = view.buildBatchCheckinDialog()
                confirm!!.targetChecks.values.forEach { check -> if (!check.isSelected) check.doClick() }
                confirm!!.start()
            }
            val progress = view.lastBatchProgressDialog
            assertNotNull("确认开始后先打开进度面板", progress)
            assertEquals(listOf("dev-1", "dev-2"), view.lastBatchStartTargets)
            assertEquals(2, f.inputPackets("dev-1").size)
            assertTrue(f.inputPackets("dev-2").isEmpty())

            // dev-1 两步成功
            f.ackLastTap("dev-1")
            view.runBatchTick(startMs + 100L)
            view.runBatchTick(startMs + 700L) // 间隔 500ms 后发送步骤 2
            assertEquals(4, f.inputPackets("dev-1").size)
            f.ackLastTap("dev-1")
            view.runBatchTick(startMs + 800L) // dev-1 成功并切到 dev-2 步骤 1
            assertEquals(2, f.inputPackets("dev-2").size)

            // dev-2 步骤 1 注入失败
            val rejectedSeq = f.inputPackets("dev-2").first().seq!!
            f.sendStat("dev-2", rejectedSeq, injected = 0L)
            view.runBatchTick(startMs + 900L)
            SwingUtilities.invokeAndWait { }
            assertFalse(view.batchRunner!!.isRunning)
            assertEquals(BatchTaskState.Success, f.pool.get("dev-1")?.batchState)
            assertEquals(BatchTaskState.Failed("injection_failed"), f.pool.get("dev-2")?.batchState)
            // FR-27：注入失败（injected=0）按确定性失效摘除，该台需重新授权后才能再次受控。
            assertEquals(TerminalSessionState.AUTH_INVALID, f.pool.get("dev-2")?.sessionState)

            SwingUtilities.invokeAndWait {
                val result = view.lastBatchResultDialog
                assertNotNull("批量签到结束后应打开结果弹窗", result)
                firstResult.set(result!!)
                assertTrue(result.isVisible)
                assertFalse("进度面板在结果弹窗打开后收起", progress!!.isVisible)
                assertEquals("签到完成", result.titleLabel.text)
                assertEquals("成功 1 台，失败 1 台，未授权 0 台。", result.summaryLabel.text)
                assertEquals("已执行（注入成功）", result.statusText("dev-1"))
                assertTrue(result.statusText("dev-2")!!.startsWith("失败："))
                assertEquals("失败步骤：第 1 步；错误码：injection_failed", result.detailText("dev-2"))
                assertTrue(result.retryButton.isVisible)
                assertTrue(result.retryButton.isEnabled)
                assertEquals("重试失败项（1）", result.retryButton.text)
            }
            val firstLog = f.manager.eventLog.snapshot().last { it.eventType == MultiTerminalWorkspaceView.EVENT_BATCH_CHECKIN }
            assertEquals("PARTIAL", firstLog.resultCode)
            assertEquals(2, firstLog.terminalCount)
            assertTrue(firstLog.durationMs >= 0L)

            // 重试前重新授权 dev-2（FR-27 权限失效后必须先恢复 ACTIVE，重试才可执行完整序列）
            assertTrue(f.manager.reconnect("dev-2") is SessionConnectResult.Connected)
            f.authorize("dev-2")
            val dev1InputsBeforeRetry = f.inputPackets("dev-1").size
            assertEquals("首轮 dev-1 两步签到应恰好收到 4 条输入包（2 次点击）", 4, dev1InputsBeforeRetry)
            // 点击重试：只重跑失败终端 dev-2，保留已完成 dev-1，不重发其步骤
            SwingUtilities.invokeAndWait { firstResult.get().retryButton.doClick() }
            assertEquals(listOf("dev-2"), view.lastBatchRetryTargets)
            assertEquals(listOf("dev-1", "dev-2"), view.lastBatchStartTargets)
            val retryProgress = view.lastBatchProgressDialog
            assertNotNull(retryProgress)
            assertTrue(retryProgress!!.isVisible)
            assertEquals("正在批量签到", retryProgress.titleLabel.text)
            assertEquals(dev1InputsBeforeRetry, f.inputPackets("dev-1").size)
            assertEquals(4, f.inputPackets("dev-2").size)

            val retryMs = System.currentTimeMillis()
            f.ackLastTap("dev-2")
            view.runBatchTick(retryMs + 100L)
            view.runBatchTick(retryMs + 700L)
            assertEquals(6, f.inputPackets("dev-2").size)
            f.ackLastTap("dev-2")
            view.runBatchTick(retryMs + 800L)
            SwingUtilities.invokeAndWait { }

            assertEquals(dev1InputsBeforeRetry, f.inputPackets("dev-1").size)
            assertFalse(view.batchRunner!!.isRunning)
            assertEquals(BatchTaskState.Success, f.pool.get("dev-1")?.batchState)
            assertEquals(BatchTaskState.Success, f.pool.get("dev-2")?.batchState)
            SwingUtilities.invokeAndWait {
                val result = view.lastBatchResultDialog
                assertNotNull(result)
                retryResult.set(result!!)
                assertTrue(result.isVisible)
                assertEquals("成功 1 台，失败 0 台，未授权 0 台。", result.summaryLabel.text)
                assertEquals("已执行（注入成功）", result.statusText("dev-2"))
                assertFalse(result.retryButton.isVisible)
            }
            val retryLog = f.manager.eventLog.snapshot().last { it.eventType == MultiTerminalWorkspaceView.EVENT_BATCH_CHECKIN }
            assertEquals("OK", retryLog.resultCode)
            assertEquals(1, retryLog.terminalCount)
            assertTrue(retryLog.durationMs >= 0L)
            assertEquals(2, f.manager.eventLog.snapshot().count { it.eventType == MultiTerminalWorkspaceView.EVENT_BATCH_CHECKIN })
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