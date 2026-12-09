package io.github.wangnan05563.airmirror.protocol

import java.security.MessageDigest

/**
 * 文本输入与剪贴板同步会话（T08577 / PRD v1.3 FR-17、AC-10）。
 *
 * 设计要点：
 * - 独立授权：[textAuthorized] 与 [clipboardAuthorized] 每帧实时读取，默认关闭；
 *   控制授权不会带出这两个能力，会话中途关开关立即拒绝后续请求。
 * - 只写不读：注入只通过回调写被控端，从不读取被控端系统剪贴板或窗口内容。
 * - 限长/限频/去重：单次上限 [maxTextBytes]，滑动窗口 [maxPerWindow] 次/[windowMs]，
 *   相同内容在 [dedupeWindowMs] 内只生效一次。
 * - 不留内容：会话只缓存摘要用于去重，正文只交给注入回调；
 *   [close] / [revoke] 立即清空摘要、限频窗口与已写入的剪贴板。
 * - 审计只带事件类型、长度与结果码，不带正文、剪贴板内容或窗口节点。
 */
class TextClipboardSession(
    /** 被控端是否已允许文本输入；每次请求实时读取。 */
    private val textAuthorized: () -> Boolean,
    /** 被控端是否已允许剪贴板同步；每次请求实时读取。 */
    private val clipboardAuthorized: () -> Boolean,
    /** 发送一帧；返回 false 表示连接已不可用。 */
    private val send: (ByteArray) -> Boolean,
    /** 注入文本；返回空串表示成功，否则返回 [ControlErrorCode] 的 wire 码。 */
    private val injectText: (String) -> String,
    /** 写入剪贴板（只写不读）；返回空串表示成功，否则返回错误码。 */
    private val injectClipboard: (String) -> String,
    /** 审计回调：事件类型、计数、长度原因、结果码——不含任何正文。 */
    private val audit: (ControlAuditLog.Kind, Long, String, String) -> Unit = { _, _, _, _ -> },
    private val now: () -> Long = System::currentTimeMillis,
    private val maxTextBytes: Int = TextClipboardCodec.MAX_TEXT_BYTES,
    private val maxPerWindow: Int = DEFAULT_MAX_PER_WINDOW,
    private val windowMs: Long = DEFAULT_WINDOW_MS,
    private val dedupeWindowMs: Long = DEFAULT_DEDUPE_WINDOW_MS,
    private val direction: String = "a2p",
) {

    private val lock = Any()
    private var lastTextDigest = ""
    private var lastTextAtMs = 0L
    private var lastClipboardDigest = ""
    private var lastClipboardAtMs = 0L
    private val textWindow = ArrayDeque<Long>()
    private val clipboardWindow = ArrayDeque<Long>()
    private var clipboardWritten = false
    private var closed = false

    /** 被控端入口：处理一帧入站载荷。 */
    fun onPayload(bytes: ByteArray) {
        when (val decoded = TextClipboardCodec.decode(bytes)) {
            is TextClipboardCodec.Decoded.Unknown -> Unit
            is TextClipboardCodec.Decoded.Rejected -> reject(
                decoded.op,
                decoded.id.ifEmpty { FALLBACK_ID },
                decoded.code,
                0,
            )
            is TextClipboardCodec.Decoded.Ok -> handle(decoded.frame)
        }
    }

    /** 控制端出口：发送文本；返回空串表示已发出，否则返回错误码供 UI 提示。 */
    fun sendText(id: String, text: String): String = sendContent(id, text, isText = true)

    /** 控制端出口：发送剪贴板内容；返回空串表示已发出，否则返回错误码。 */
    fun sendClipboard(id: String, text: String): String = sendContent(id, text, isText = false)

    /** 控制端出口：请求被控端清空会话缓存与已写入的剪贴板。 */
    fun sendClear(id: String): String =
        if (send(TextClipboardCodec.encode(TextClipboardCodec.Frame.Clear(id)))) "" else ControlErrorCode.SESSION_ENDED.wire

    /** 权限撤销：立即清空缓存与已写入剪贴板，后续请求仍按实时授权判定。 */
    fun revoke() {
        synchronized(lock) {
            clearCacheLocked()
            clearClipboardLocked()
        }
    }

    /** 会话结束、权限撤销或断线时调用：立即清空会话缓存。 */
    fun close() {
        synchronized(lock) {
            closed = true
            clearCacheLocked()
            clearClipboardLocked()
        }
    }

    /** 会话缓存条目数（仅测试与自检用；正常实现下只会是 0/1/2）。 */
    fun cachedDigestCount(): Int = synchronized(lock) {
        (if (lastTextDigest.isEmpty()) 0 else 1) + (if (lastClipboardDigest.isEmpty()) 0 else 1)
    }

    private fun handle(frame: TextClipboardCodec.Frame) {
        when (frame) {
            is TextClipboardCodec.Frame.TextInput -> {
                val length = frame.text.toByteArray(Charsets.UTF_8).size
                val code = synchronized(lock) {
                    if (closed) return@synchronized ControlErrorCode.SESSION_ENDED.wire
                    if (!textAuthorized()) return@synchronized ControlErrorCode.TEXT_NOT_AUTHORIZED.wire
                    if (length > maxTextBytes) return@synchronized ControlErrorCode.TEXT_TOO_LONG.wire
                    if (!allowLocked(textWindow)) return@synchronized ControlErrorCode.RATE_LIMITED.wire
                    if (isDuplicateLocked(frame.text, lastTextDigest, lastTextAtMs)) {
                        return@synchronized ControlErrorCode.DUPLICATE_CONTENT.wire
                    }
                    val injected = injectText(frame.text)
                    if (injected.isNotEmpty()) return@synchronized injected
                    lastTextDigest = digest(frame.text)
                    lastTextAtMs = now()
                    ""
                }
                if (code.isEmpty()) {
                    audit(ControlAuditLog.Kind.TEXT_ACCEPTED, 1, reasonOf(length), "")
                    reply(frame.id, true, "", length)
                } else {
                    reject(TextClipboardCodec.OP_TEXT_INPUT, frame.id, code, length)
                }
            }
            is TextClipboardCodec.Frame.ClipboardSet -> {
                val length = frame.text.toByteArray(Charsets.UTF_8).size
                val code = synchronized(lock) {
                    if (closed) return@synchronized ControlErrorCode.SESSION_ENDED.wire
                    if (!clipboardAuthorized()) return@synchronized ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire
                    if (length > maxTextBytes) return@synchronized ControlErrorCode.CLIPBOARD_TOO_LONG.wire
                    if (!allowLocked(clipboardWindow)) return@synchronized ControlErrorCode.RATE_LIMITED.wire
                    if (isDuplicateLocked(frame.text, lastClipboardDigest, lastClipboardAtMs)) {
                        return@synchronized ControlErrorCode.DUPLICATE_CONTENT.wire
                    }
                    val injected = injectClipboard(frame.text)
                    if (injected.isNotEmpty()) return@synchronized injected
                    lastClipboardDigest = digest(frame.text)
                    lastClipboardAtMs = now()
                    clipboardWritten = true
                    ""
                }
                if (code.isEmpty()) {
                    audit(ControlAuditLog.Kind.CLIPBOARD_ACCEPTED, 1, reasonOf(length), "")
                    reply(frame.id, true, "", length)
                } else {
                    reject(TextClipboardCodec.OP_CLIPBOARD_SET, frame.id, code, length)
                }
            }
            is TextClipboardCodec.Frame.Clear -> {
                synchronized(lock) {
                    clearCacheLocked()
                    clearClipboardLocked()
                }
                reply(frame.id, true, "", 0)
            }
            is TextClipboardCodec.Frame.Result -> Unit
        }
    }

    private fun sendContent(id: String, text: String, isText: Boolean): String {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val tooLong = if (isText) ControlErrorCode.TEXT_TOO_LONG else ControlErrorCode.CLIPBOARD_TOO_LONG
        if (bytes.size > maxTextBytes) return tooLong.wire
        val frame = if (isText) {
            TextClipboardCodec.Frame.TextInput(id, text)
        } else {
            TextClipboardCodec.Frame.ClipboardSet(id, text)
        }
        return if (send(TextClipboardCodec.encode(frame))) "" else ControlErrorCode.SESSION_ENDED.wire
    }

    private fun allowLocked(window: ArrayDeque<Long>): Boolean {
        val nowMs = now()
        while (window.isNotEmpty() && nowMs - window.first() > windowMs) window.removeFirst()
        if (window.size >= maxPerWindow) return false
        window.addLast(nowMs)
        return true
    }

    private fun isDuplicateLocked(text: String, lastDigest: String, lastAtMs: Long): Boolean =
        lastDigest.isNotEmpty() && now() - lastAtMs <= dedupeWindowMs && digest(text) == lastDigest

    private fun clearCacheLocked() {
        lastTextDigest = ""
        lastTextAtMs = 0L
        lastClipboardDigest = ""
        lastClipboardAtMs = 0L
        textWindow.clear()
        clipboardWindow.clear()
    }

    private fun clearClipboardLocked() {
        if (!clipboardWritten) return
        clipboardWritten = false
        injectClipboard("")
        audit(ControlAuditLog.Kind.CLIPBOARD_CLEARED, 1, "", "")
    }

    private fun reply(id: String, ok: Boolean, code: String, length: Int) {
        send(TextClipboardCodec.encode(TextClipboardCodec.Frame.Result(id, ok, code, length)))
    }

    private fun reject(op: String, id: String, code: String, length: Int) {
        val kind = if (op == TextClipboardCodec.OP_CLIPBOARD_SET) {
            ControlAuditLog.Kind.CLIPBOARD_REJECTED
        } else {
            ControlAuditLog.Kind.TEXT_REJECTED
        }
        audit(kind, 1, reasonOf(length), code)
        reply(id, false, code, length)
    }

    private fun reasonOf(length: Int): String = if (length > 0) "len$length" else ""

    private fun digest(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }

    companion object {
        const val DEFAULT_MAX_PER_WINDOW = 30
        const val DEFAULT_WINDOW_MS = 60_000L
        const val DEFAULT_DEDUPE_WINDOW_MS = 2_000L
        private const val FALLBACK_ID = "rejected-frame"
    }
}
