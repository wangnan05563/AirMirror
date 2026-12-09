package io.github.wangnan05563.airmirror.text

import io.github.wangnan05563.airmirror.protocol.ControlAuditLog
import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.TextClipboardCodec
import io.github.wangnan05563.airmirror.protocol.TextClipboardSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T08577 / PRD v1.3 FR-17 / AC-10 发送侧纯逻辑单测。
 *
 * 锁的红线：
 * 1. 两项授权默认关闭，且与控制授权完全解耦——控制已授权不带出文本/剪贴板；
 * 2. 对端没声明对应能力位时入口必须禁用，理由是 `unsupported`，不是「点了再拒绝」；
 * 3. 超长内容在**本地**就拒绝，一帧都不发出去；
 * 4. 会话结束/权限撤销立即清空本地缓存（摘要、限频窗口、已写入剪贴板标记）。
 *
 * 审计回调只收事件类型、计数、长度原因与结果码——正文永远不进审计。
 */
class TextClipboardGateTest {

    private fun session(
        textAuthorized: () -> Boolean = { true },
        clipboardAuthorized: () -> Boolean = { true },
        injectText: (String) -> String = { ControlErrorCode.UNSUPPORTED.wire },
        injectClipboard: (String) -> String = { ControlErrorCode.UNSUPPORTED.wire },
        sent: MutableList<ByteArray> = ArrayList(),
        audits: MutableList<String> = ArrayList(),
        now: () -> Long = { 1_000L },
    ): TextClipboardSession = TextClipboardSession(
        textAuthorized = textAuthorized,
        clipboardAuthorized = clipboardAuthorized,
        send = { payload -> sent += payload; true },
        injectText = injectText,
        injectClipboard = injectClipboard,
        audit = { kind, _, reason, code -> audits += "${kind.wire}|$reason|$code" },
        now = now,
    )

    private fun gate(
        text: () -> Boolean = { true },
        clipboard: () -> Boolean = { true },
        peerText: () -> Boolean = { true },
        peerClipboard: () -> Boolean = { true },
    ) = TextSendGate(text, clipboard, peerText, peerClipboard)

    private fun textFrame(id: String, text: String) =
        TextClipboardCodec.encode(TextClipboardCodec.Frame.TextInput(id, text))

    private fun clipboardFrame(id: String, text: String) =
        TextClipboardCodec.encode(TextClipboardCodec.Frame.ClipboardSet(id, text))

    // ───────────────────────── 授权判定 / 默认关闭 ─────────────────────────

    @Test
    fun `默认关闭 控制已授权也带不出文本与剪贴板`() {
        // 「控制授权已开」在这里不作为入参：门禁只读两项独立授权，默认 false。
        val subject = gate(text = { false }, clipboard = { false })

        assertFalse("文本入口必须默认不可用", subject.canSendText())
        assertFalse("剪贴板入口必须默认不可用", subject.canSendClipboard())
        assertEquals(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire, subject.blockCodeForText())
        assertEquals(ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire, subject.blockCodeForClipboard())
    }

    @Test
    fun `两项授权互相独立 各自开关只影响自己`() {
        val subject = gate(text = { true }, clipboard = { false })
        assertTrue(subject.canSendText())
        assertFalse(subject.canSendClipboard())
        assertEquals("", subject.blockCodeForText())
        assertEquals(ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire, subject.blockCodeForClipboard())
    }

    @Test
    fun `授权实时读取 会话中途关掉立即生效`() {
        var textOn = true
        val subject = gate(text = { textOn })
        assertTrue(subject.canSendText())

        textOn = false
        assertFalse("中途关开关必须当场拒绝", subject.canSendText())
        assertEquals(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire, subject.blockCodeForText())
    }

    @Test
    fun `入站侧中途撤销授权后立即拒绝`() {
        var textOn = true
        val audits = ArrayList<String>()
        val subject = session(textAuthorized = { textOn }, injectText = { "" }, audits = audits)

        subject.onPayload(textFrame("aaaaaaaa11", "hello"))
        assertEquals(1, subject.cachedDigestCount())

        textOn = false
        subject.onPayload(textFrame("aaaaaaaa12", "world"))
        assertTrue(
            "撤销后必须拒绝而不是继续注入：$audits",
            audits.any { it.startsWith("text_rejected") && it.endsWith(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire) },
        )
    }

    // ───────────────────────── 对端不支持 ─────────────────────────

    @Test
    fun `对端没声明能力位时入口禁用并报 unsupported`() {
        val subject = gate(peerText = { false }, peerClipboard = { false })

        assertFalse("对端不支持时不得出现可点击入口", subject.canSendText())
        assertFalse(subject.canSendClipboard())
        assertEquals(ControlErrorCode.UNSUPPORTED.wire, subject.blockCodeForText())
        assertEquals(ControlErrorCode.UNSUPPORTED.wire, subject.blockCodeForClipboard())
    }

    @Test
    fun `未授权优先于对端不支持 未授权不误导成版本问题`() {
        val subject = gate(
            text = { false },
            clipboard = { false },
            peerText = { false },
            peerClipboard = { false },
        )
        assertEquals(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire, subject.blockCodeForText())
        assertEquals(ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire, subject.blockCodeForClipboard())
    }

    @Test
    fun `对端能力位含义是接收 只开一半时另一项仍禁用`() {
        val subject = gate(peerText = { true }, peerClipboard = { false })
        assertTrue(subject.canSendText())
        assertFalse(subject.canSendClipboard())
        assertEquals(ControlErrorCode.UNSUPPORTED.wire, subject.blockCodeForClipboard())
    }

    // ───────────────────────── 超长本地拒绝，不发送 ─────────────────────────

    @Test
    fun `超长文本在本地拒绝 一帧都不发出`() {
        val sent = ArrayList<ByteArray>()
        val audits = ArrayList<String>()
        val subject = session(sent = sent, audits = audits)
        val tooLong = "字".repeat(TextClipboardCodec.MAX_TEXT_BYTES / 3 + 1)

        val code = subject.sendText("aaaaaaaa11", tooLong)

        assertEquals(ControlErrorCode.TEXT_TOO_LONG.wire, code)
        assertTrue("超长必须本地拦截，不能发出去", sent.isEmpty())
        assertTrue("本地拒绝发生在协议层之前，不写审计", audits.isEmpty())
    }

    @Test
    fun `超长剪贴板在本地拒绝 一帧都不发出`() {
        val sent = ArrayList<ByteArray>()
        val subject = session(sent = sent)
        val tooLong = "x".repeat(TextClipboardCodec.MAX_TEXT_BYTES + 1)

        val code = subject.sendClipboard("aaaaaaaa11", tooLong)

        assertEquals(ControlErrorCode.CLIPBOARD_TOO_LONG.wire, code)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `长度恰好等于上限可以发出`() {
        val sent = ArrayList<ByteArray>()
        val subject = session(sent = sent)
        val exact = "x".repeat(TextClipboardCodec.MAX_TEXT_BYTES)

        assertEquals("", subject.sendText("aaaaaaaa11", exact))
        assertEquals(1, sent.size)
    }

    @Test
    fun `sendClear 发出清空帧`() {
        val sent = ArrayList<ByteArray>()
        val subject = session(sent = sent)

        assertEquals("", subject.sendClear("aaaaaaaa11"))
        assertEquals(1, sent.size)
        val decoded = TextClipboardCodec.decode(sent.single())
        assertTrue(decoded is TextClipboardCodec.Decoded.Ok)
        assertTrue((decoded as TextClipboardCodec.Decoded.Ok).frame is TextClipboardCodec.Frame.Clear)
    }

    // ───────────────────────── close / revoke 清缓存 ─────────────────────────

    @Test
    fun `close 立即清空会话缓存并回收已写入的剪贴板`() {
        val audits = ArrayList<String>()
        val subject = session(injectText = { "" }, injectClipboard = { "" }, audits = audits)

        subject.onPayload(textFrame("aaaaaaaa11", "hello"))
        subject.onPayload(clipboardFrame("aaaaaaaa12", "world"))
        assertEquals("注入成功应留下两条摘要", 2, subject.cachedDigestCount())

        subject.close()

        assertEquals("close 后不得残留任何摘要", 0, subject.cachedDigestCount())
        assertTrue(
            "close 必须回收已写入的剪贴板并审计：$audits",
            audits.any { it.startsWith(ControlAuditLog.Kind.CLIPBOARD_CLEARED.wire) },
        )
    }

    @Test
    fun `close 之后入站请求一律按会话已结束拒绝`() {
        val audits = ArrayList<String>()
        val subject = session(injectText = { "" }, audits = audits)
        subject.close()

        subject.onPayload(textFrame("aaaaaaaa11", "hello"))

        assertEquals(0, subject.cachedDigestCount())
        assertTrue(
            "关闭后不能再注入：$audits",
            audits.any { it.startsWith("text_rejected") && it.endsWith(ControlErrorCode.SESSION_ENDED.wire) },
        )
    }

    @Test
    fun `revoke 清空缓存但不结束会话`() {
        val subject = session(injectText = { "" })

        subject.onPayload(textFrame("aaaaaaaa11", "hello"))
        assertEquals(1, subject.cachedDigestCount())

        subject.revoke()
        assertEquals("撤销授权必须当场清缓存", 0, subject.cachedDigestCount())

        // revoke 不置 closed：后续入站仍按实时授权判定，同内容也不再被判重复。
        subject.onPayload(textFrame("aaaaaaaa11", "hello"))
        assertEquals(1, subject.cachedDigestCount())
    }

    // ───────────────────────── 审计只写元数据 ─────────────────────────

    @Test
    fun `审计只带事件类型与结果码 不带正文`() {
        val audits = ArrayList<String>()
        val subject = session(injectText = { "" }, injectClipboard = { "" }, audits = audits)
        val secret = "绝不能进日志的正文内容"

        subject.onPayload(textFrame("aaaaaaaa11", secret))
        subject.onPayload(clipboardFrame("aaaaaaaa12", secret))

        assertTrue("入站应留下审计记录", audits.isNotEmpty())
        audits.forEach { assertFalse("审计不得带正文：$it", it.contains(secret)) }
        assertTrue(
            "长度只以 len<N> 形式记录：$audits",
            audits.all { it.substringAfter('|').substringBefore('|').let { r -> r.isEmpty() || r.startsWith("len") } },
        )
    }

    @Test
    fun `审计事件类型落在 ControlAuditLog 的文本与剪贴板族`() {
        val kinds = listOf(
            ControlAuditLog.Kind.TEXT_ACCEPTED,
            ControlAuditLog.Kind.TEXT_REJECTED,
            ControlAuditLog.Kind.CLIPBOARD_ACCEPTED,
            ControlAuditLog.Kind.CLIPBOARD_REJECTED,
            ControlAuditLog.Kind.CLIPBOARD_CLEARED,
        )
        assertEquals(5, kinds.map { it.wire }.toSet().size)
    }
}
