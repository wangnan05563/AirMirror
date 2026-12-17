package io.github.wangnan05563.airmirror.protocol

import java.io.ByteArrayOutputStream
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

private const val ERR_SIZE_MISSING = "bad_payload: size missing"
private const val ERR_SEQ_MISSING = "bad_payload: seq missing"
private const val ERR_OFFSET_MISSING = "bad_payload: offset missing"
private const val ERR_TOO_LARGE = "bad_payload: too_large"
private const val ERR_ESCAPE = "bad_payload: escape"


/**
 * 文件任务载荷编解码（T08576 / PRD v1.3 FR-16）。
 *
 * 文件任务不复用点击事件协议：op 自成一族，载荷是「严格 k=v 头 + 空行 + 二进制块」。
 * 块数据直接走二进制体，而不是塞进 CONTROL 的短字段，避免大文件被 Base64 多付 33% 带宽。
 * 未知 op 返回 null 供调用方忽略（与 [ControlPacketCodec] 同一降级口径）；
 * 已知 op 的任一字段非法整帧拒绝，不做部分接收。
 */
object FilePacketCodec {
    /** CONTROL 只有 200 字节；文件块与目录列表需要更大的上限，但仍要有明确天花板。 */
    const val MAX_PAYLOAD_BYTES = 1024 * 1024
    const val MAX_HEADER_BYTES = 4096
    const val MAX_PATH_BYTES = 512
    const val MAX_NAME_BYTES = 128
    const val MIN_TASK_ID_BYTES = 8
    const val MAX_TASK_ID_BYTES = 64
    const val MAX_ENTRIES = 500
    /** 单文件上限 4GB：超过后临时文件与进度字段都还能放下，但不再属于局域网随手传的尺度。 */
    const val MAX_FILE_BYTES = 4L * 1024 * 1024 * 1024

    const val OP_LIST = "file_list"
    const val OP_LIST_RESULT = "file_list_result"
    const val OP_GET = "file_get"
    const val OP_OFFER = "file_offer"
    const val OP_ACCEPT = "file_accept"
    const val OP_REJECT = "file_reject"
    const val OP_CHUNK = "file_chunk"
    const val OP_ACK = "file_ack"
    const val OP_DONE = "file_done"
    const val OP_COMPLETE = "file_complete"
    const val OP_CANCEL = "file_cancel"
    const val OP_ERROR = "file_error"

    private val KNOWN_OPS = setOf(
        OP_LIST, OP_LIST_RESULT, OP_GET, OP_OFFER, OP_ACCEPT, OP_REJECT,
        OP_CHUNK, OP_ACK, OP_DONE, OP_COMPLETE, OP_CANCEL, OP_ERROR,
    )

    private const val VERSION = "1"
    private val COMMON_KEYS = setOf("v", "op", "taskId")
    private val LIST_KEYS = COMMON_KEYS + setOf("path")
    private val LIST_RESULT_KEYS = COMMON_KEYS + setOf("path", "count", "code")
    private val GET_KEYS = COMMON_KEYS + setOf("path")
    private val OFFER_KEYS = COMMON_KEYS + setOf("name", "dir", "size", "sha256")
    private val ACCEPT_KEYS = COMMON_KEYS + setOf("offset")
    private val REJECT_KEYS = COMMON_KEYS + setOf("code")
    private val CHUNK_KEYS = COMMON_KEYS + setOf("seq", "offset")
    private val ACK_KEYS = COMMON_KEYS + setOf("seq", "offset")
    private val DONE_KEYS = COMMON_KEYS + setOf("size", "sha256")
    private val COMPLETE_KEYS = COMMON_KEYS + setOf("ok", "code")
    private val CANCEL_KEYS = COMMON_KEYS + setOf("code")
    private val ERROR_KEYS = COMMON_KEYS + setOf("code", "path")

    private val UNRESERVED =
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_.~".toSet()
    private const val HEX = "0123456789ABCDEF"

    /** 目录项：只带相对名与元数据，不返回服务端完整路径。 */
    data class Entry(val name: String, val dir: Boolean, val size: Long)

    data class Packet(
        val op: String,
        val taskId: String = "",
        val path: String = "",
        val name: String = "",
        val dir: String = "",
        val sha256: String = "",
        val size: Long? = null,
        val seq: Long? = null,
        val offset: Long? = null,
        val count: Int? = null,
        val code: String = "",
        val ok: Boolean = false,
        val entries: List<Entry> = emptyList(),
        val body: ByteArray = EMPTY,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Packet) return false
            return op == other.op && taskId == other.taskId && path == other.path &&
                name == other.name && dir == other.dir && sha256 == other.sha256 &&
                size == other.size && seq == other.seq && offset == other.offset &&
                count == other.count && code == other.code && ok == other.ok &&
                entries == other.entries && body.contentEquals(other.body)
        }

        override fun hashCode(): Int {
            var result = op.hashCode()
            result = 31 * result + taskId.hashCode()
            result = 31 * result + path.hashCode()
            result = 31 * result + name.hashCode()
            result = 31 * result + dir.hashCode()
            result = 31 * result + sha256.hashCode()
            result = 31 * result + (size?.hashCode() ?: 0)
            result = 31 * result + (seq?.hashCode() ?: 0)
            result = 31 * result + (offset?.hashCode() ?: 0)
            result = 31 * result + (count ?: 0)
            result = 31 * result + code.hashCode()
            result = 31 * result + ok.hashCode()
            result = 31 * result + entries.hashCode()
            result = 31 * result + body.contentHashCode()
            return result
        }

        fun encode(): ByteArray {
            val fields = LinkedHashMap<String, String>()
            fields["v"] = VERSION
            fields["op"] = op
            fillOpFields(fields)
            val header = fields.entries.joinToString("&") { (key, value) -> "$key=$value" }
            if (header.toByteArray(Charsets.US_ASCII).size > MAX_HEADER_BYTES) {
                throw FilePacketException("bad_payload: header_too_large")
            }
            val suffix = if (op == OP_LIST_RESULT) encodeEntries(entries) else body
            val headerBytes = header.toByteArray(Charsets.US_ASCII)
            if (headerBytes.size + 2 + suffix.size > MAX_PAYLOAD_BYTES) {
                throw FilePacketException(ERR_TOO_LARGE)
            }
            val out = ByteArrayOutputStream(headerBytes.size + 2 + suffix.size)
            out.write(headerBytes)
            out.write('\n'.code)
            out.write('\n'.code)
            out.write(suffix)
            return out.toByteArray()
        }

        private fun fillOpFields(fields: MutableMap<String, String>) {
            when (op) {
                OP_LIST -> fields["path"] = encodeValue(path)
                OP_LIST_RESULT -> fillListResultFields(fields)
                OP_GET -> {
                    putTaskId(fields)
                    fields["path"] = encodeValue(path)
                }
                OP_OFFER -> fillOfferFields(fields)
                OP_ACCEPT -> {
                    putTaskId(fields)
                    fields["offset"] = (offset ?: 0L).toString()
                }
                OP_REJECT -> fillRejectFields(fields)
                OP_CHUNK -> fillSeqOffsetFields(fields)
                OP_ACK -> fillSeqOffsetFields(fields)
                OP_DONE -> fillDoneFields(fields)
                OP_COMPLETE -> fillCompleteFields(fields)
                OP_CANCEL -> fillCancelFields(fields)
                OP_ERROR -> fillErrorFields(fields)
                else -> throw FilePacketException("bad_payload: unknown op=$op")
            }
        }

        private fun fillListResultFields(fields: MutableMap<String, String>) {
            fields["path"] = encodeValue(path)
            fields["count"] = (count ?: entries.size).toString()
            if (code.isNotEmpty()) fields["code"] = code
        }

        private fun fillOfferFields(fields: MutableMap<String, String>) {
            putTaskId(fields)
            fields["name"] = encodeValue(name)
            fields["dir"] = encodeValue(dir)
            fields["size"] = (size ?: throw FilePacketException(ERR_SIZE_MISSING)).toString()
            if (sha256.isNotEmpty()) fields["sha256"] = sha256
        }

        private fun fillRejectFields(fields: MutableMap<String, String>) {
            putTaskId(fields)
            fields["code"] = code.ifEmpty { FileErrorCode.BAD_PAYLOAD }
        }

        private fun fillSeqOffsetFields(fields: MutableMap<String, String>) {
            putTaskId(fields)
            fields["seq"] = (seq ?: throw FilePacketException(ERR_SEQ_MISSING)).toString()
            fields["offset"] = (offset ?: throw FilePacketException(ERR_OFFSET_MISSING)).toString()
        }

        private fun fillDoneFields(fields: MutableMap<String, String>) {
            putTaskId(fields)
            fields["size"] = (size ?: throw FilePacketException(ERR_SIZE_MISSING)).toString()
            if (sha256.isNotEmpty()) fields["sha256"] = sha256
        }

        private fun fillCompleteFields(fields: MutableMap<String, String>) {
            putTaskId(fields)
            fields["ok"] = if (ok) "1" else "0"
            if (code.isNotEmpty()) fields["code"] = code
        }

        private fun fillCancelFields(fields: MutableMap<String, String>) {
            putTaskId(fields)
            if (code.isNotEmpty()) fields["code"] = code
        }

        private fun fillErrorFields(fields: MutableMap<String, String>) {
            putTaskId(fields)
            fields["code"] = code.ifEmpty { FileErrorCode.IO_ERROR }
            if (path.isNotEmpty()) fields["path"] = encodeValue(path)
        }

        private fun putTaskId(fields: MutableMap<String, String>) {
            if (taskId.isEmpty()) throw FilePacketException("bad_payload: taskId missing")
            fields["taskId"] = taskId
        }
    }

    fun newTaskId(): String = java.util.UUID.randomUUID().toString().replace("-", "")

    class FilePacketException(val code: String) : IllegalArgumentException(code)

    /** 已知 op 但字段非法时抛出；未知 op 返回 null。 */
    fun decode(payload: ByteArray): Packet? {
        if (payload.size > MAX_PAYLOAD_BYTES) throw FilePacketException(ERR_TOO_LARGE)
        val sep = indexOfHeaderEnd(payload)
        val headerBytes = if (sep < 0) payload else payload.copyOfRange(0, sep)
        val body = if (sep < 0) EMPTY else payload.copyOfRange(sep + 2, payload.size)
        if (headerBytes.size > MAX_HEADER_BYTES) throw FilePacketException("bad_payload: header_too_large")
        val header = ascii(headerBytes)
        val fields = parseFields(header)
        val op = fields["op"] ?: throw FilePacketException("bad_payload: op missing")
        if (op !in KNOWN_OPS) return null
        if (fields["v"] != VERSION) throw FilePacketException("bad_payload: version")
        validateFieldKeys(op, fields)
        return decodeFields(op, fields, body)
    }

    private fun validateFieldKeys(op: String, fields: Map<String, String>) {
        val allowed = when (op) {
            OP_LIST -> LIST_KEYS
            OP_LIST_RESULT -> LIST_RESULT_KEYS
            OP_GET -> GET_KEYS
            OP_OFFER -> OFFER_KEYS
            OP_ACCEPT -> ACCEPT_KEYS
            OP_REJECT -> REJECT_KEYS
            OP_CHUNK -> CHUNK_KEYS
            OP_ACK -> ACK_KEYS
            OP_DONE -> DONE_KEYS
            OP_COMPLETE -> COMPLETE_KEYS
            OP_CANCEL -> CANCEL_KEYS
            else -> ERROR_KEYS
        }
        if (fields.keys.any { it !in allowed }) throw FilePacketException("bad_payload: unknown_field")
    }

    private fun decodeFields(op: String, fields: Map<String, String>, body: ByteArray): Packet {
        val taskId = optional(fields, "taskId")
        validateTaskId(taskId)
        if (op != OP_LIST && op != OP_LIST_RESULT && taskId.isEmpty()) {
            throw FilePacketException("bad_payload: taskId missing")
        }
        val path = optionalValue(fields, "path")
        validatePath(path)
        val name = optionalValue(fields, "name")
        validateName(name)
        val dir = optionalValue(fields, "dir")
        validatePath(dir)
        val sha256 = decodeSha256(fields)
        val code = optional(fields, "code").also { validateCode(it) }
        val size = optionalLong(fields, "size")
        val seq = optionalLong(fields, "seq")
        val offset = optionalLong(fields, "offset")
        val count = decodeCount(fields)
        if (op == OP_CHUNK && body.size > MAX_PAYLOAD_BYTES) throw FilePacketException(ERR_TOO_LARGE)
        val ok = decodeOk(fields)
        validateOpRequirements(op, seq, offset, size, name)
        val entries = if (op == OP_LIST_RESULT) decodeEntries(body, count) else emptyList()
        return Packet(
            op = op,
            taskId = taskId,
            path = path,
            name = name,
            dir = dir,
            sha256 = sha256.lowercase(Locale.ROOT),
            size = size,
            seq = seq,
            offset = offset,
            count = count,
            code = code,
            ok = ok,
            entries = entries,
            body = if (op == OP_LIST_RESULT) EMPTY else body,
        )
    }

    private fun decodeSha256(fields: Map<String, String>): String =
        optional(fields, "sha256").also { digest ->
            if (digest.isNotEmpty() && (digest.length != 64 || digest.any { it.lowercaseChar() !in '0'..'9' && it.lowercaseChar() !in 'a'..'f' })) {
                throw FilePacketException("bad_payload: sha256")
            }
        }

    private fun decodeCount(fields: Map<String, String>): Int? {
        val count = optional(fields, "count").takeIf { it.isNotEmpty() }?.toIntOrNull()
            ?: if (fields.containsKey("count")) throw FilePacketException("bad_payload: count") else null
        if (count != null && count !in 0..MAX_ENTRIES) throw FilePacketException("bad_payload: count")
        return count
    }

    private fun decodeOk(fields: Map<String, String>): Boolean = when (optional(fields, "ok")) {
        "1" -> true
        "0" -> false
        "" -> false
        else -> throw FilePacketException("bad_payload: ok")
    }

    private fun validateOpRequirements(op: String, seq: Long?, offset: Long?, size: Long?, name: String) {
        if (op == OP_CHUNK && seq == null) throw FilePacketException(ERR_SEQ_MISSING)
        if (op == OP_CHUNK && offset == null) throw FilePacketException(ERR_OFFSET_MISSING)
        if (op == OP_ACK && (seq == null || offset == null)) throw FilePacketException("bad_payload: ack missing")
        if ((op == OP_OFFER || op == OP_DONE) && size == null) throw FilePacketException(ERR_SIZE_MISSING)
        if (op == OP_OFFER && name.isEmpty()) throw FilePacketException("bad_payload: name missing")
    }

    /** 目录列表体：每行 `d|f \t size \t 百分号编码名`；名字里的分隔符在编码阶段已消失。 */
    private fun encodeEntries(entries: List<Entry>): ByteArray {
        if (entries.size > MAX_ENTRIES) throw FilePacketException("bad_payload: too_many_entries")
        val text = entries.joinToString("\n") { entry ->
            val kind = if (entry.dir) "d" else "f"
            val name = entry.name.take(MAX_NAME_BYTES)
            "$kind\t${entry.size.coerceAtLeast(0)}\t${encodeValue(name)}"
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    private fun decodeEntries(body: ByteArray, count: Int?): List<Entry> {
        if (body.isEmpty()) return emptyList()
        val lines = String(body, Charsets.UTF_8).split('\n').filter { it.isNotEmpty() }
        if (lines.size > MAX_ENTRIES) throw FilePacketException("bad_payload: too_many_entries")
        if (count != null && count != lines.size) throw FilePacketException("bad_payload: count_mismatch")
        return lines.map { line ->
            val parts = line.split('\t')
            if (parts.size != 3) throw FilePacketException("bad_payload: entry")
            val dir = when (parts[0]) {
                "d" -> true
                "f" -> false
                else -> throw FilePacketException("bad_payload: entry_kind")
            }
            val size = parts[1].toLongOrNull()?.takeIf { it >= 0 }
                ?: throw FilePacketException("bad_payload: entry_size")
            val name = decodeValue(parts[2])
            validateName(name)
            if (name.isEmpty()) throw FilePacketException("bad_payload: entry_name")
            Entry(name, dir, size)
        }
    }

    private fun parseFields(header: String): LinkedHashMap<String, String> {
        val fields = LinkedHashMap<String, String>()
        if (header.isEmpty()) throw FilePacketException("bad_payload: empty_header")
        for (part in header.split('&')) {
            val at = part.indexOf('=')
            if (at <= 0) throw FilePacketException("bad_payload: field")
            val key = part.substring(0, at)
            if (!fields.containsKey(key)) {
                fields[key] = part.substring(at + 1)
            } else {
                throw FilePacketException("bad_payload: duplicate_key")
            }
        }
        return fields
    }

    private fun optional(fields: Map<String, String>, key: String): String =
        fields[key]?.let { decodeValue(it) } ?: ""

    private fun optionalValue(fields: Map<String, String>, key: String): String = optional(fields, key)

    private fun optionalLong(fields: Map<String, String>, key: String): Long? {
        val raw = fields[key] ?: return null
        val value = raw.toLongOrNull()?.takeIf { it >= 0 }
            ?: throw FilePacketException("bad_payload: $key")
        return value
    }

    private fun validateTaskId(taskId: String) {
        if (taskId.isEmpty()) return
        if (taskId.length !in MIN_TASK_ID_BYTES..MAX_TASK_ID_BYTES) {
            throw FilePacketException("bad_payload: taskId")
        }
        if (taskId.any { !(it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-') }) {
            throw FilePacketException("bad_payload: taskId")
        }
    }

    private fun validatePath(path: String) {
        if (path.toByteArray(Charsets.UTF_8).size > MAX_PATH_BYTES) {
            throw FilePacketException("bad_payload: path_too_long")
        }
    }

    private fun validateName(name: String) {
        if (name.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) {
            throw FilePacketException("bad_payload: name_too_long")
        }
    }

    private fun validateCode(code: String) {
        if (code.isEmpty()) return
        if (code.length > 32 || code.any { it !in 'a'..'z' && it != '_' }) {
            throw FilePacketException("bad_payload: code")
        }
    }

    private fun indexOfHeaderEnd(payload: ByteArray): Int {
        for (i in 0 until payload.size - 1) {
            if (payload[i] == '\n'.code.toByte() && payload[i + 1] == '\n'.code.toByte()) return i
        }
        return -1
    }

    /** 头部必须是纯 ASCII；非 ASCII 说明有人想绕过百分号编码把原始内容塞进来。 */
    private fun ascii(bytes: ByteArray): String = try {
        Charsets.US_ASCII.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(java.nio.ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        throw FilePacketException("bad_payload: non_ascii_header")
    }

    private fun encodeValue(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (byte in bytes) {
            val unsigned = byte.toInt() and 0xFF
            val ch = unsigned.toChar()
            if (ch in UNRESERVED) {
                out.append(ch)
            } else {
                out.append('%').append(HEX[unsigned shr 4]).append(HEX[unsigned and 0x0F])
            }
        }
        return out.toString()
    }

    private fun decodeValue(raw: String): String {
        val out = ByteArrayOutputStream(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            if (ch == '%') {
                if (i + 2 >= raw.length) throw FilePacketException(ERR_ESCAPE)
                val hi = hex(raw[i + 1])
                val lo = hex(raw[i + 2])
                out.write((hi shl 4) or lo)
                i += 3
            } else if (ch in UNRESERVED) {
                out.write(ch.code)
                i++
            } else {
                throw FilePacketException(ERR_ESCAPE)
            }
        }
        return String(out.toByteArray(), Charsets.UTF_8)
    }

    private fun hex(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'A'..'F' -> ch - 'A' + 10
        in 'a'..'f' -> ch - 'a' + 10
        else -> throw FilePacketException(ERR_ESCAPE)
    }

    private val EMPTY = ByteArray(0)
}

/**
 * 文件失败原因：两端只传枚举名，界面再翻成可读文案。
 * 协议层不接受任意文本，避免异常消息（可能带完整路径）借失败原因泄露到对端日志。
 */
object FileErrorCode {
    const val NOT_AUTHORIZED = "not_authorized"
    const val NOT_FOUND = "not_found"
    const val BAD_PATH = "bad_path"
    const val BAD_NAME = "bad_name"
    const val BAD_PAYLOAD = "bad_payload"
    const val TOO_LARGE = "too_large"
    const val IO_ERROR = "io_error"
    const val HASH_MISMATCH = "hash_mismatch"
    const val CANCELLED = "cancelled"
    const val TIMEOUT = "timeout"
    const val BUSY = "busy"
    const val UNSUPPORTED = "unsupported"
    const val UNKNOWN_TASK = "unknown_task"
    const val SESSION_CLOSED = "session_closed"

    /** 可读文案只描述原因和下一步，不带异常类名、路径或凭据。 */
    fun readable(code: String): String = when (code) {
        NOT_AUTHORIZED -> "对方未允许文件访问"
        NOT_FOUND -> "文件或目录不存在"
        BAD_PATH -> "路径不可访问"
        BAD_NAME -> "文件名不合法"
        BAD_PAYLOAD -> "文件请求格式错误"
        TOO_LARGE -> "文件超过大小上限"
        IO_ERROR -> "读写文件失败，请检查存储空间"
        HASH_MISMATCH -> "文件校验失败，内容可能已损坏"
        CANCELLED -> "传输已取消"
        TIMEOUT -> "传输超时，请重试"
        BUSY -> "已有文件任务在进行"
        UNSUPPORTED -> "对方不支持文件传输"
        UNKNOWN_TASK -> "任务不存在或已结束"
        SESSION_CLOSED -> "连接已断开"
        else -> "文件传输失败"
    }
}
