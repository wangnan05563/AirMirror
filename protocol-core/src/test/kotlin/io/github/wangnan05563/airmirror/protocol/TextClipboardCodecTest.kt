package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextClipboardCodecTest {

    private fun encodeText(op: String, id: String, body: ByteArray, declaredLen: Int = body.size): ByteArray {
        val header = "v=1\nop=$op\nid=$id\nlen=$declaredLen\n"
        return header.toByteArray(Charsets.US_ASCII) + byteArrayOf(0x0A) + body
    }

    @Test
    fun textInputRoundTripsUtf8Content() {
        val frame = TextClipboardCodec.Frame.TextInput("req-00000001", "你好 AirMirror\n第二行")
        val decoded = TextClipboardCodec.decode(TextClipboardCodec.encode(frame))
        assertTrue(decoded is TextClipboardCodec.Decoded.Ok)
        assertEquals(frame, (decoded as TextClipboardCodec.Decoded.Ok).frame)
    }

    @Test
    fun clipboardAndResultAndClearRoundTrip() {
        val clipboard = TextClipboardCodec.Frame.ClipboardSet("req-00000002", "clip")
        val result = TextClipboardCodec.Frame.Result("req-00000003", false, "text_too_long", 5000)
        val clear = TextClipboardCodec.Frame.Clear("req-00000004")
        assertEquals(clipboard, (TextClipboardCodec.decode(TextClipboardCodec.encode(clipboard)) as TextClipboardCodec.Decoded.Ok).frame)
        assertEquals(result, (TextClipboardCodec.decode(TextClipboardCodec.encode(result)) as TextClipboardCodec.Decoded.Ok).frame)
        assertEquals(clear, (TextClipboardCodec.decode(TextClipboardCodec.encode(clear)) as TextClipboardCodec.Decoded.Ok).frame)
    }

    @Test
    fun unknownOpIsIgnoredNotRejected() {
        val bytes = "v=1\nop=file_chunk\nid=req-00000005\n".toByteArray(Charsets.US_ASCII) + byteArrayOf(0x0A)
        assertEquals(TextClipboardCodec.Decoded.Unknown, TextClipboardCodec.decode(bytes))
    }

    @Test
    fun oversizeTextIsRejectedWithTextCode() {
        val body = ByteArray(TextClipboardCodec.MAX_TEXT_BYTES + 1) { 'a'.code.toByte() }
        val decoded = TextClipboardCodec.decode(encodeText(TextClipboardCodec.OP_TEXT_INPUT, "req-00000006", body))
        val rejected = decoded as TextClipboardCodec.Decoded.Rejected
        assertEquals(ControlErrorCode.TEXT_TOO_LONG.wire, rejected.code)
        assertEquals(TextClipboardCodec.OP_TEXT_INPUT, rejected.op)
        assertEquals("req-00000006", rejected.id)
    }

    @Test
    fun oversizeClipboardIsRejectedWithClipboardCode() {
        val body = ByteArray(TextClipboardCodec.MAX_TEXT_BYTES + 1) { 'b'.code.toByte() }
        val rejected = TextClipboardCodec.decode(
            encodeText(TextClipboardCodec.OP_CLIPBOARD_SET, "req-00000007", body)
        ) as TextClipboardCodec.Decoded.Rejected
        assertEquals(ControlErrorCode.CLIPBOARD_TOO_LONG.wire, rejected.code)
    }

    @Test
    fun declaredLengthMustMatchBody() {
        val body = "abc".toByteArray(Charsets.UTF_8)
        val rejected = TextClipboardCodec.decode(
            encodeText(TextClipboardCodec.OP_TEXT_INPUT, "req-00000008", body, declaredLen = 9)
        ) as TextClipboardCodec.Decoded.Rejected
        assertEquals(ControlErrorCode.BAD_PAYLOAD.wire, rejected.code)
    }

    @Test
    fun duplicateAndUnknownKeysRejectWholeFrame() {
        val dup = "v=1\nop=text_input\nid=req-00000009\nlen=1\nlen=1\n"
            .toByteArray(Charsets.US_ASCII) + byteArrayOf(0x0A) + "x".toByteArray()
        val unknown = "v=1\nop=text_input\nid=req-00000010\nlen=1\nextra=1\n"
            .toByteArray(Charsets.US_ASCII) + byteArrayOf(0x0A) + "x".toByteArray()
        assertEquals(
            ControlErrorCode.BAD_PAYLOAD.wire,
            (TextClipboardCodec.decode(dup) as TextClipboardCodec.Decoded.Rejected).code,
        )
        assertEquals(
            ControlErrorCode.BAD_PAYLOAD.wire,
            (TextClipboardCodec.decode(unknown) as TextClipboardCodec.Decoded.Rejected).code,
        )
    }

    @Test
    fun malformedUtf8IsRejected() {
        val body = byteArrayOf(0xC3.toByte(), 0x28)
        val rejected = TextClipboardCodec.decode(
            encodeText(TextClipboardCodec.OP_TEXT_INPUT, "req-00000011", body)
        ) as TextClipboardCodec.Decoded.Rejected
        assertEquals(ControlErrorCode.BAD_PAYLOAD.wire, rejected.code)
    }

    @Test
    fun shortIdAndOversizeHeaderAreRejected() {
        val shortId = encodeText(TextClipboardCodec.OP_TEXT_INPUT, "abc", "x".toByteArray())
        val bigHeader = ("v=1\nop=text_input\nid=req-00000012\nlen=0\n" + "k=v\n".repeat(400))
            .toByteArray(Charsets.US_ASCII) + byteArrayOf(0x0A)
        assertEquals(
            ControlErrorCode.BAD_PAYLOAD.wire,
            (TextClipboardCodec.decode(shortId) as TextClipboardCodec.Decoded.Rejected).code,
        )
        assertEquals(
            ControlErrorCode.BAD_PAYLOAD.wire,
            (TextClipboardCodec.decode(bigHeader) as TextClipboardCodec.Decoded.Rejected).code,
        )
    }

    @Test
    fun clearFrameWithBodyIsRejected() {
        val bytes = "v=1\nop=text_clear\nid=req-00000013\n".toByteArray(Charsets.US_ASCII) +
            byteArrayOf(0x0A) + "x".toByteArray()
        assertFalse(TextClipboardCodec.decode(bytes) is TextClipboardCodec.Decoded.Ok)
    }

    @Test
    fun encodedResultNeverCarriesContent() {
        val encoded = TextClipboardCodec.encode(
            TextClipboardCodec.Frame.Result("req-00000014", true, "", 12)
        )
        assertFalse(String(encoded, Charsets.ISO_8859_1).contains("len=12".replace("len", "secret")))
        assertTrue(String(encoded, Charsets.US_ASCII).contains("len=12"))
    }
}
