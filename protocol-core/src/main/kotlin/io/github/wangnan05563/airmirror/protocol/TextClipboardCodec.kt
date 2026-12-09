package io.github.wangnan05563.airmirror.protocol

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * 文本与剪贴板载荷编解码（T08577 / PRD v1.3 FR-17）。
 *
 * 不复用 [ControlPacketCodec]：控制帧只有 200 字节且键白名单极窄，
 * 文本需要独立上限与独立能力位，二者混用会让「控制已授权」隐含文本能力。
 * 载荷是「严格 k=v 头 + 空行 + UTF-8 正文」，正文只走二进制体，不做百分号转义。
 *
 * 未知 op 返回 [Decoded.Unknown] 供调用方忽略；已知 op 的任一字段非法整帧拒绝，
 * 并带上 [ControlErrorCode] 的 wire 码，供对端提示用户而不是静默丢弃。
 */
object TextClipboardCodec {
    /** 单次文本/剪贴板内容上限（UTF-8 字节）。 */
    const val MAX_TEXT_BYTES = 4096
    const val MAX_HEADER_BYTES = 1024
    const val MIN_ID_BYTES = 8
    const val MAX_ID_BYTES = 64

    const val OP_TEXT_INPUT = "text_input"
    const val OP_CLIPBOARD_SET = "clipboard_set"
    const val OP_RESULT = "text_result"
    const val OP_CLEAR = "text_clear"

    private const val VERSION = "1"
    private val KNOWN_OPS = setOf(OP_TEXT_INPUT, OP_CLIPBOARD_SET, OP_RESULT, OP_CLEAR)
    private val COMMON_KEYS = setOf("v", "op", "id")
    private val CONTENT_KEYS = COMMON_KEYS + setOf("len")
    private val RESULT_KEYS = COMMON_KEYS + setOf("ok", "code", "len")
    private val CLEAR_KEYS = COMMON_KEYS

    private val ID_PATTERN = Regex("^[A-Za-z0-9_-]{$MIN_ID_BYTES,$MAX_ID_BYTES}$")
    private val CODE_PATTERN = Regex("^[a-z0-9_]{0,32}$")

    private val BAD_PAYLOAD = ControlErrorCode.BAD_PAYLOAD.wire
    private val TEXT_TOO_LONG = ControlErrorCode.TEXT_TOO_LONG.wire
    private val CLIPBOARD_TOO_LONG = ControlErrorCode.CLIPBOARD_TOO_LONG.wire

    sealed class Frame {
        data class TextInput(val id: String, val text: String) : Frame()
        data class ClipboardSet(val id: String, val text: String) : Frame()
        data class Result(val id: String, val ok: Boolean, val code: String, val length: Int) : Frame()
        data class Clear(val id: String) : Frame()
    }

    sealed class Decoded {
        data class Ok(val frame: Frame) : Decoded()
        /** 已知 op 但字段非法：整帧拒绝，不注入。id/op 尽量保留，供对端回错误码。 */
        data class Rejected(val code: String, val op: String = "", val id: String = "") : Decoded()
        object Unknown : Decoded()
    }

    fun encode(frame: Frame): ByteArray {
        val body: ByteArray = when (frame) {
            is Frame.TextInput -> frame.text.toByteArray(Charsets.UTF_8)
            is Frame.ClipboardSet -> frame.text.toByteArray(Charsets.UTF_8)
            is Frame.Result -> ByteArray(0)
            is Frame.Clear -> ByteArray(0)
        }
        val header = buildString {
            append("v=").append(VERSION).append('\n')
            when (frame) {
                is Frame.TextInput -> {
                    append("op=").append(OP_TEXT_INPUT).append('\n')
                    append("id=").append(frame.id).append('\n')
                    append("len=").append(body.size).append('\n')
                }
                is Frame.ClipboardSet -> {
                    append("op=").append(OP_CLIPBOARD_SET).append('\n')
                    append("id=").append(frame.id).append('\n')
                    append("len=").append(body.size).append('\n')
                }
                is Frame.Result -> {
                    append("op=").append(OP_RESULT).append('\n')
                    append("id=").append(frame.id).append('\n')
                    append("ok=").append(if (frame.ok) "1" else "0").append('\n')
                    append("code=").append(frame.code).append('\n')
                    append("len=").append(frame.length).append('\n')
                }
                is Frame.Clear -> {
                    append("op=").append(OP_CLEAR).append('\n')
                    append("id=").append(frame.id).append('\n')
                }
            }
        }
        return header.toByteArray(Charsets.US_ASCII) + byteArrayOf(0x0A) + body
    }

    fun decode(bytes: ByteArray): Decoded {
        val sep = separatorIndex(bytes) ?: return Decoded.Rejected(BAD_PAYLOAD)
        if (sep > MAX_HEADER_BYTES) return Decoded.Rejected(BAD_PAYLOAD)
        val fields = parseFields(String(bytes, 0, sep, Charsets.US_ASCII)) ?: return Decoded.Rejected(BAD_PAYLOAD)
        val op = fields["op"] ?: return Decoded.Rejected(BAD_PAYLOAD)
        if (op.isEmpty()) return Decoded.Rejected(BAD_PAYLOAD)
        if (op !in KNOWN_OPS) return Decoded.Unknown
        if (fields["v"] != VERSION) return Decoded.Rejected(BAD_PAYLOAD, op, fields["id"].orEmpty())
        val id = fields["id"] ?: return Decoded.Rejected(BAD_PAYLOAD, op)
        if (!ID_PATTERN.matches(id)) return Decoded.Rejected(BAD_PAYLOAD, op)
        val body = bytes.copyOfRange(sep + 2, bytes.size)
        return when (op) {
            OP_TEXT_INPUT -> decodeContent(fields, body, id, op, TEXT_TOO_LONG)
            OP_CLIPBOARD_SET -> decodeContent(fields, body, id, op, CLIPBOARD_TOO_LONG)
            OP_RESULT -> decodeResult(fields, body, id, op)
            else -> decodeClear(fields, body, id, op)
        }
    }

    private fun decodeContent(
        fields: Map<String, String>,
        body: ByteArray,
        id: String,
        op: String,
        tooLongCode: String,
    ): Decoded {
        if (fields.keys != CONTENT_KEYS) return Decoded.Rejected(BAD_PAYLOAD, op, id)
        val declared = fields["len"]?.toIntOrNull() ?: return Decoded.Rejected(BAD_PAYLOAD, op, id)
        if (declared < 0 || declared != body.size) return Decoded.Rejected(BAD_PAYLOAD, op, id)
        if (declared > MAX_TEXT_BYTES) return Decoded.Rejected(tooLongCode, op, id)
        val text = decodeUtf8(body) ?: return Decoded.Rejected(BAD_PAYLOAD, op, id)
        return Decoded.Ok(
            if (op == OP_TEXT_INPUT) Frame.TextInput(id, text) else Frame.ClipboardSet(id, text)
        )
    }

    private fun decodeResult(fields: Map<String, String>, body: ByteArray, id: String, op: String): Decoded {
        if (fields.keys != RESULT_KEYS || body.isNotEmpty()) return Decoded.Rejected(BAD_PAYLOAD, op, id)
        val ok = when (fields["ok"]) {
            "1" -> true
            "0" -> false
            else -> return Decoded.Rejected(BAD_PAYLOAD, op, id)
        }
        val code = fields["code"] ?: return Decoded.Rejected(BAD_PAYLOAD, op, id)
        if (!CODE_PATTERN.matches(code)) return Decoded.Rejected(BAD_PAYLOAD, op, id)
        val length = fields["len"]?.toIntOrNull() ?: return Decoded.Rejected(BAD_PAYLOAD, op, id)
        if (length < 0) return Decoded.Rejected(BAD_PAYLOAD, op, id)
        return Decoded.Ok(Frame.Result(id, ok, code, length))
    }

    private fun decodeClear(fields: Map<String, String>, body: ByteArray, id: String, op: String): Decoded {
        if (fields.keys != CLEAR_KEYS || body.isNotEmpty()) return Decoded.Rejected(BAD_PAYLOAD, op, id)
        return Decoded.Ok(Frame.Clear(id))
    }

    private fun separatorIndex(bytes: ByteArray): Int? {
        for (i in 0 until bytes.size - 1) {
            if (bytes[i] == 0x0A.toByte() && bytes[i + 1] == 0x0A.toByte()) return i
        }
        return null
    }

    private fun parseFields(header: String): Map<String, String>? {
        if (header.isEmpty()) return null
        val map = LinkedHashMap<String, String>()
        for (line in header.split('\n')) {
            if (line.isEmpty()) return null
            val idx = line.indexOf('=')
            // 值允许为空（例如成功结果帧的 code=）；各字段的合法性由各自校验器负责。
            if (idx <= 0) return null
            val key = line.substring(0, idx)
            if (key.any { !it.isLetterOrDigit() && it != '_' }) return null
            if (map.put(key, line.substring(idx + 1)) != null) return null
        }
        return map
    }

    private fun decodeUtf8(bytes: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
