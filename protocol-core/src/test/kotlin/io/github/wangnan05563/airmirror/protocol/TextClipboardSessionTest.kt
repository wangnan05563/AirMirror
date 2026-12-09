package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextClipboardSessionTest {

    private var clock = 1_000L
    private val sent = mutableListOf<ByteArray>()
    private val injectedText = mutableListOf<String>()
    private val injectedClipboard = mutableListOf<String>()
    private val audits = mutableListOf<String>()
    private var textAllowed = false
    private var clipboardAllowed = false
    private var injectFailure = ""

    private fun newSession(
        maxTextBytes: Int = TextClipboardCodec.MAX_TEXT_BYTES,
        maxPerWindow: Int = TextClipboardSession.DEFAULT_MAX_PER_WINDOW,
        dedupeWindowMs: Long = TextClipboardSession.DEFAULT_DEDUPE_WINDOW_MS,
    ) = TextClipboardSession(
        textAuthorized = { textAllowed },
        clipboardAuthorized = { clipboardAllowed },
        send = { sent += it; true },
        injectText = { injectedText += it; injectFailure },
        injectClipboard = { injectedClipboard += it; injectFailure },
        audit = { kind, count, reason, code -> audits += "${kind.wire}|$count|$reason|$code" },
        now = { clock },
        maxTextBytes = maxTextBytes,
        maxPerWindow = maxPerWindow,
        dedupeWindowMs = dedupeWindowMs,
    )

    private fun textFrame(id: String, text: String) =
        TextClipboardCodec.encode(TextClipboardCodec.Frame.TextInput(id, text))

    private fun clipboardFrame(id: String, text: String) =
        TextClipboardCodec.encode(TextClipboardCodec.Frame.ClipboardSet(id, text))

    private fun lastResult(): TextClipboardCodec.Frame.Result {
        val frame = TextClipboardCodec.decode(sent.last())
        assertTrue(frame is TextClipboardCodec.Decoded.Ok)
        return (frame as TextClipboardCodec.Decoded.Ok).frame as TextClipboardCodec.Frame.Result
    }

    @Test
    fun unauthorizedTextAndClipboardAreRejectedWithoutInjection() {
        val session = newSession()
        session.onPayload(textFrame("req-00000001", "hello"))
        assertEquals(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire, lastResult().code)
        session.onPayload(clipboardFrame("req-00000002", "clip"))
        assertEquals(ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire, lastResult().code)

        assertTrue(injectedText.isEmpty())
        assertTrue(injectedClipboard.isEmpty())
        assertTrue(audits.any { it.startsWith("text_rejected") })
        assertTrue(audits.any { it.startsWith("clipboard_rejected") })
    }

    @Test
    fun controlAuthorizationDoesNotImplyTextOrClipboard() {
        // 控制位与文本/剪贴板位在握手层互不隐含：这里只开文本，剪贴板仍必须被拒。
        textAllowed = true
        val session = newSession()
        session.onPayload(clipboardFrame("req-00000004", "clip"))
        assertTrue(injectedClipboard.isEmpty())
        assertEquals(ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire, lastResult().code)
    }

    @Test
    fun authorizedTextIsInjectedAndResultCarriesLengthOnly() {
        textAllowed = true
        val session = newSession()
        session.onPayload(textFrame("req-00000005", "你好"))

        assertEquals(listOf("你好"), injectedText)
        val result = lastResult()
        assertTrue(result.ok)
        assertEquals("", result.code)
        assertEquals("你好".toByteArray(Charsets.UTF_8).size, result.length)
        assertFalse(sent.any { String(it, Charsets.ISO_8859_1).contains("你好") })
    }

    @Test
    fun oversizeContentIsRejectedBeforeInjection() {
        textAllowed = true
        clipboardAllowed = true
        val session = newSession(maxTextBytes = 8)
        session.onPayload(textFrame("req-00000006", "123456789"))
        assertTrue(injectedText.isEmpty())
        assertEquals(ControlErrorCode.TEXT_TOO_LONG.wire, lastResult().code)

        session.onPayload(clipboardFrame("req-00000007", "123456789"))
        assertTrue(injectedClipboard.isEmpty())
        assertEquals(ControlErrorCode.CLIPBOARD_TOO_LONG.wire, lastResult().code)
    }

    @Test
    fun rateLimitRejectsBurstBeyondWindow() {
        textAllowed = true
        val session = newSession(maxPerWindow = 2)
        session.onPayload(textFrame("req-00000008", "one"))
        session.onPayload(textFrame("req-00000009", "two"))
        session.onPayload(textFrame("req-00000010", "three"))

        assertEquals(listOf("one", "two"), injectedText)
        assertEquals(ControlErrorCode.RATE_LIMITED.wire, lastResult().code)

        clock += TextClipboardSession.DEFAULT_WINDOW_MS + 1
        session.onPayload(textFrame("req-00000011", "four"))
        assertEquals(listOf("one", "two", "four"), injectedText)
    }

    @Test
    fun duplicateContentIsIgnoredWithinDedupeWindow() {
        textAllowed = true
        val session = newSession(dedupeWindowMs = 2_000L)
        session.onPayload(textFrame("req-00000012", "same"))
        session.onPayload(textFrame("req-00000013", "same"))
        assertEquals(listOf("same"), injectedText)
        assertEquals(ControlErrorCode.DUPLICATE_CONTENT.wire, lastResult().code)

        clock += 2_001L
        session.onPayload(textFrame("req-00000014", "same"))
        assertEquals(listOf("same", "same"), injectedText)
    }

    @Test
    fun auditRecordsTypeLengthAndResultButNeverContent() {
        textAllowed = true
        val session = newSession()
        session.onPayload(textFrame("req-00000015", "SECRET-PAYLOAD"))

        assertTrue(audits.isNotEmpty())
        assertTrue(audits.all { !it.contains("SECRET") && !it.contains("PAYLOAD") })
        assertTrue(audits.any { it.startsWith("text_accepted") && it.contains("len14") })
    }

    @Test
    fun injectionFailureIsReportedAsErrorCode() {
        textAllowed = true
        injectFailure = ControlErrorCode.INJECTION_FAILED.wire
        val session = newSession()
        session.onPayload(textFrame("req-00000016", "boom"))
        assertEquals(ControlErrorCode.INJECTION_FAILED.wire, lastResult().code)
    }

    @Test
    fun authorizationRevokedMidSessionTakesEffectImmediately() {
        textAllowed = true
        val session = newSession()
        session.onPayload(textFrame("req-00000017", "first"))
        textAllowed = false
        session.onPayload(textFrame("req-00000018", "second"))

        assertEquals(listOf("first"), injectedText)
        assertEquals(ControlErrorCode.TEXT_NOT_AUTHORIZED.wire, lastResult().code)
    }

    @Test
    fun revokeClearsCacheAndWrittenClipboard() {
        textAllowed = true
        clipboardAllowed = true
        val session = newSession(dedupeWindowMs = 60_000L)
        session.onPayload(textFrame("req-00000019", "keep"))
        session.onPayload(clipboardFrame("req-00000020", "clip"))
        assertEquals(2, session.cachedDigestCount())

        session.revoke()

        assertEquals(0, session.cachedDigestCount())
        assertEquals("", injectedClipboard.last())
        assertTrue(audits.any { it.startsWith("clipboard_cleared") })
        // 缓存已清空：同一内容不再被当作重复。
        session.onPayload(textFrame("req-00000021", "keep"))
        assertEquals(listOf("keep", "keep"), injectedText)
    }

    @Test
    fun closeClearsCacheAndRejectsFurtherRequests() {
        clipboardAllowed = true
        val session = newSession()
        session.onPayload(clipboardFrame("req-00000022", "clip"))
        session.close()

        assertEquals(0, session.cachedDigestCount())
        assertEquals("", injectedClipboard.last())
        session.onPayload(clipboardFrame("req-00000023", "again"))
        assertEquals(ControlErrorCode.SESSION_ENDED.wire, lastResult().code)
    }

    @Test
    fun clearFrameWipesSessionCache() {
        textAllowed = true
        clipboardAllowed = true
        val session = newSession(dedupeWindowMs = 60_000L)
        session.onPayload(textFrame("req-00000024", "text"))
        session.onPayload(clipboardFrame("req-00000025", "clip"))

        session.onPayload(TextClipboardCodec.encode(TextClipboardCodec.Frame.Clear("req-00000026")))

        assertEquals(0, session.cachedDigestCount())
        assertEquals("", injectedClipboard.last())
        assertTrue(lastResult().ok)
    }

    @Test
    fun senderSideRefusesOversizeBeforeSending() {
        val session = newSession(maxTextBytes = 4)
        assertEquals(ControlErrorCode.TEXT_TOO_LONG.wire, session.sendText("req-00000027", "12345"))
        assertEquals(ControlErrorCode.CLIPBOARD_TOO_LONG.wire, session.sendClipboard("req-00000028", "12345"))
        assertTrue(sent.isEmpty())

        assertEquals("", session.sendText("req-00000029", "1234"))
        assertEquals(1, sent.size)
    }
}
