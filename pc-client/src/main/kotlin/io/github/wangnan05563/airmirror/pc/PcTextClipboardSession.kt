package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.ControlAuditLog
import io.github.wangnan05563.airmirror.protocol.TextClipboardSession

/**
 * PC 被控端文本/剪贴板会话适配（T08577 / PRD v1.3 FR-17、AC-10）。
 *
 * 只做接线，不做判定：授权、限长、限频、去重与审计口径全部由协议层的
 * [TextClipboardSession] 负责，这里只负责把 PC 侧注入器与发送通道接上去。
 *
 * - 授权逐帧实时读取，[textAuthorized] / [clipboardAuthorized] 默认由调用方给开关函数；
 *   控制授权不会带出这两项，会话中途关开关立即拒绝后续请求。
 * - 只写不读：注入只经 [PcInputInjector.typeText] / [PcInputInjector.setClipboard] 写本机，
 *   从不读取本机剪贴板或窗口内容。
 * - 审计回调只带事件类型、计数、长度原因与结果码，结构上不带正文。
 */
class PcTextClipboardSession(
    textAuthorized: () -> Boolean,
    clipboardAuthorized: () -> Boolean,
    send: (ByteArray) -> Boolean,
    private val injector: PcInputInjector,
    audit: (ControlAuditLog.Kind, Long, String, String) -> Unit = { _, _, _, _ -> },
) {

    private val session = TextClipboardSession(
        textAuthorized = textAuthorized,
        clipboardAuthorized = clipboardAuthorized,
        send = send,
        // 打不出字符时的剪贴板回退必须另有剪贴板授权，否则文本通道会绕过独立授权边界。
        injectText = { text -> injector.typeText(text, allowClipboardFallback = clipboardAuthorized()) },
        injectClipboard = { text -> injector.setClipboard(text) },
        audit = audit,
    )

    /** 被控端入口：处理一帧入站 TEXT 载荷。 */
    fun onPayload(bytes: ByteArray) = session.onPayload(bytes)

    /** 开关被关掉时调用：立即清空去重摘要、限频窗口与已写入的剪贴板。 */
    fun revoke() = session.revoke()

    /** 断线/停止/撤销统一入口：清空缓存与已写入剪贴板，并拒绝后续请求。 */
    fun close() = session.close()

    /** 会话缓存条目数；仅测试与自检用。 */
    fun cachedDigestCount(): Int = session.cachedDigestCount()
}
