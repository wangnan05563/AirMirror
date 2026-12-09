package io.github.wangnan05563.airmirror.text

import io.github.wangnan05563.airmirror.protocol.ControlErrorCode

/**
 * T08577 / PRD v1.3 FR-17 发送侧门禁（纯 Kotlin，不依赖 android.*，JVM 单测直接锁口径）。
 *
 * 两条口径必须同时成立入口才允许出现，任何一条不成立都不给可点击的假入口：
 * 1. **本机授权**：用户在设置里分别打开「发送文本输入」「发送剪贴板内容」，默认关闭，
 *    与控制授权完全解耦——控制已授权不带出这两项；
 * 2. **对端能力**：能力位含义是「本端支持接收」，本机本轮只做发送端，
 *    所以要看**对端**握手有没有声明 [io.github.wangnan05563.airmirror.protocol.Handshake.Capability.TEXT_INPUT]
 *    / [io.github.wangnan05563.airmirror.protocol.Handshake.Capability.CLIPBOARD_SYNC]。
 *
 * 全部判定都是实时读取：会话中途关掉开关或对端能力变化，立即拒绝后续发送。
 */
class TextSendGate(
    private val textAuthorized: () -> Boolean,
    private val clipboardAuthorized: () -> Boolean,
    private val peerTextInput: () -> Boolean,
    private val peerClipboardSync: () -> Boolean,
) {

    fun canSendText(): Boolean = blockCodeForText().isEmpty()

    fun canSendClipboard(): Boolean = blockCodeForClipboard().isEmpty()

    /**
     * 文本入口的拦截码：空串表示放行，否则是 [ControlErrorCode] 的 wire 码，
     * 交给 UI 走 `ControlErrorCatalog.copyOf(code)` 的三段式文案，不显示裸码。
     */
    fun blockCodeForText(): String = when {
        !textAuthorized() -> ControlErrorCode.TEXT_NOT_AUTHORIZED.wire
        !peerTextInput() -> ControlErrorCode.UNSUPPORTED.wire
        else -> ""
    }

    /** 剪贴板入口的拦截码；口径同 [blockCodeForText]。 */
    fun blockCodeForClipboard(): String = when {
        !clipboardAuthorized() -> ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire
        !peerClipboardSync() -> ControlErrorCode.UNSUPPORTED.wire
        else -> ""
    }
}
