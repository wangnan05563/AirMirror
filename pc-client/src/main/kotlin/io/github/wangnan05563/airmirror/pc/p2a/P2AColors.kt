package io.github.wangnan05563.airmirror.pc.p2a

import java.awt.Color

/**
 * T06665：P2A 远程 Android 窗口的唯一颜色来源。
 *
 * 页面/组件不得再写 `Color(0x...)` 字面量；主题调整只改本文件。
 * 这些值对齐 Android Light 语义色板（白底、深字、深青强调），保证 PC 工具条与手机端一致。
 */
object P2AColors {
    /** 工具条/内容区底色。 */
    val surface: Color = Color(0xF4F6F8)

    /** 工具条半透明底（alpha 240）。 */
    val toolbarSurface: Color = Color(0xF1, 0xF5, 0xF9, 240)

    /** 主文字（近黑蓝）。 */
    val textPrimary: Color = Color(0x0F172A)

    /** 次要文字。 */
    val textSecondary: Color = Color(0x475569)

    /** 弱化文字（延迟等）。 */
    val textMuted: Color = Color(0x64748B)

    /** 普通按钮底。 */
    val buttonNeutral: Color = Color(0xE2E8F0)

    /** 次按钮底。 */
    val buttonSecondary: Color = Color(0xDCE3EA)

    /** 停止/危险动作。 */
    val danger: Color = Color(0xD93B3B)

    /** 危险底上的文字。 */
    val onDanger: Color = Color.WHITE
}
