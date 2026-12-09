package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.ControlAuditLog
import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine
import io.github.wangnan05563.airmirror.protocol.TextClipboardCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T08577 / FR-17：PC 作为被控端的文本与剪贴板接线。
 *
 * 覆盖：未授权不注入、开关关闭后立即拒绝、close 后缓存与已写剪贴板清空、
 * 审计与回执都不带正文。
 */
class PcTextClipboardSessionTest {

    private class RecordingBackend : PcInputInjector.Backend {
        val typed = mutableListOf<String>()
        val clipboardWrites = mutableListOf<String>()
        val fallbackAllowed = mutableListOf<Boolean>()
        var failText = false

        override fun move(x: Int, y: Int) = Unit

        override fun press(button: PcInputInjector.Button) = Unit

        override fun release(button: PcInputInjector.Button) = Unit

        override fun wheel(notches: Int) = Unit

        override fun typeText(text: String, allowClipboardFallback: Boolean): String {
            typed += text
            fallbackAllowed += allowClipboardFallback
            return if (failText) ControlErrorCode.INJECTION_FAILED.wire else ""
        }

        override fun setClipboard(text: String): String {
            clipboardWrites += text
            return ""
        }
    }

    private val backend = RecordingBackend()
    private val sent = mutableListOf<ByteArray>()
    private val audits = mutableListOf<String>()
    private var textAllowed = false
    private var clipboardAllowed = false

    private fun newSession() = PcTextClipboardSession(
        textAuthorized = { textAllowed },
        clipboardAuthorized = { clipboardAllowed },
        send = { sent += it; true },
        injector = PcInputInjector(ControlSessionStateMachine(), backend),
        audit = { kind, count, reason, code -> audits += "${kind.wire}|$count|$reason|$code" },
    )

    private fun textFrame(id: String, text: String) =
        TextClipboardCodec.encode(TextClipboardCodec.Frame.TextInput(id, text))

    private fun clipboardFrame(id: String, text: String) =
        TextClipboardCodec.encode(TextClipboardCodec.Frame.ClipboardSet(id, text))

    private fun lastResult(): TextClipboardCodec.Frame.Result {
        val decoded = TextClipboardCodec.decode(sent.last())
        assertTrue(decoded is TextClipboardCodec.Decoded.Ok)
        return (decoded as TextClipboardCodec.Decoded.Ok).frame as TextClipboardCodec.Frame.Result
    }

    @Test
    fun `default off switches never inject`() {
        val session = newSession()
        session.onPayload(textFrame("req-00000001", "hello"))
        assertEquals(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire, lastResult().code)
        session.onPayload(clipboardFrame("req-00000002", "clip"))
        assertEquals(ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire, lastResult().code)

        assertTrue(backend.typed.isEmpty())
        assertTrue(backend.clipboardWrites.isEmpty())
        assertTrue(audits.any { it.startsWith("text_rejected") })
        assertTrue(audits.any { it.startsWith("clipboard_rejected") })
    }

    @Test
    fun `control authorization never implies text or clipboard`() {
        // 控制状态机处于 ACTIVE 也不该放行：文本/剪贴板授权是两个独立开关。
        val machine = ControlSessionStateMachine()
        val requestId = "req-0000000000000003"
        machine.request(
            io.github.wangnan05563.airmirror.protocol.ControlPacketCodec.Direction.A2P,
            requestId,
            "nonce-00000000000003",
        )
        machine.grant(requestId)
        machine.activate(requestId)

        val session = PcTextClipboardSession(
            textAuthorized = { textAllowed },
            clipboardAuthorized = { clipboardAllowed },
            send = { sent += it; true },
            injector = PcInputInjector(machine, backend),
        )
        session.onPayload(textFrame("req-00000004", "hello"))

        assertTrue(backend.typed.isEmpty())
        assertEquals(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire, lastResult().code)
    }

    @Test
    fun `authorized text is typed and result carries length only`() {
        textAllowed = true
        val session = newSession()
        session.onPayload(textFrame("req-00000005", "你好"))

        assertEquals(listOf("你好"), backend.typed)
        val result = lastResult()
        assertTrue(result.ok)
        assertEquals("", result.code)
        assertEquals("你好".toByteArray(Charsets.UTF_8).size, result.length)
        assertFalse(sent.any { String(it, Charsets.ISO_8859_1).contains("你好") })
    }

    @Test
    fun `switch turned off mid session rejects the very next frame`() {
        textAllowed = true
        val session = newSession()
        session.onPayload(textFrame("req-00000006", "first"))
        assertEquals(listOf("first"), backend.typed)

        textAllowed = false
        session.onPayload(textFrame("req-00000007", "second"))

        assertEquals(listOf("first"), backend.typed)
        assertEquals(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire, lastResult().code)
    }

    @Test
    fun `revoke clears written clipboard immediately`() {
        clipboardAllowed = true
        val session = newSession()
        session.onPayload(clipboardFrame("req-00000008", "clip"))
        assertEquals(listOf("clip"), backend.clipboardWrites)

        session.revoke()

        assertEquals(listOf("clip", ""), backend.clipboardWrites)
        assertEquals(0, session.cachedDigestCount())
    }

    @Test
    fun `close clears cache and wipes clipboard`() {
        textAllowed = true
        clipboardAllowed = true
        val session = newSession()
        session.onPayload(textFrame("req-00000009", "keep"))
        session.onPayload(clipboardFrame("req-00000010", "clip"))
        assertEquals(2, session.cachedDigestCount())

        session.close()

        assertEquals(0, session.cachedDigestCount())
        assertEquals("", backend.clipboardWrites.last())
        assertTrue(audits.any { it.startsWith("clipboard_cleared") })
        session.onPayload(textFrame("req-00000011", "again"))
        assertEquals(ControlErrorCode.SESSION_ENDED.wire, lastResult().code)
    }

    @Test
    fun `injection failure is reported without touching clipboard`() {
        textAllowed = true
        backend.failText = true
        val session = newSession()
        session.onPayload(textFrame("req-00000012", "boom"))

        assertEquals(ControlErrorCode.INJECTION_FAILED.wire, lastResult().code)
        assertTrue(backend.clipboardWrites.isEmpty())
    }

    @Test
    fun `audit and replies never carry content`() {
        textAllowed = true
        clipboardAllowed = true
        val session = newSession()
        session.onPayload(textFrame("req-00000013", "SECRET-PAYLOAD"))
        session.onPayload(clipboardFrame("req-00000014", "SECRET-CLIP"))

        assertTrue(audits.isNotEmpty())
        assertTrue(audits.all { !it.contains("SECRET") && !it.contains("PAYLOAD") && !it.contains("CLIP") })
        assertTrue(audits.any { it.startsWith("text_accepted") && it.contains("len14") })
        assertTrue(audits.all { it.split('|').size == 4 })
        assertTrue(sent.all { !String(it, Charsets.ISO_8859_1).contains("SECRET") })
    }

    @Test
    fun `unknown frame is ignored without injection or reply`() {
        textAllowed = true
        val session = newSession()
        val before = sent.size
        session.onPayload("v=1\nop=text_unknown\nid=req-00000015\n\n".toByteArray(Charsets.US_ASCII))

        assertEquals(before, sent.size)
        assertTrue(backend.typed.isEmpty())
    }

    @Test
    fun `text injection never borrows clipboard authorization`() {
        textAllowed = true
        clipboardAllowed = false
        val session = newSession()
        session.onPayload(textFrame("req-00000017", "hello"))

        assertEquals(listOf(false), backend.fallbackAllowed)
        assertTrue(backend.clipboardWrites.isEmpty())
    }

    @Test
    fun `audit kinds stay within the protocol vocabulary`() {
        textAllowed = true
        val session = newSession()
        session.onPayload(textFrame("req-00000016", "hi"))
        assertTrue(audits.all { line -> ControlAuditLog.Kind.entries.any { it.wire == line.substringBefore('|') } })
    }
}
