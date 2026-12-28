package io.github.wangnan05563.airmirror.ui

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec

/** 快捷键面板的分组：与 CrossDesk 一致，按用途收敛到少数图标，而不是铺满键盘。 */
enum class ShortcutTab(val label: String) {
    COMMON("常用"),
    KEYS("按键"),
    NAVIGATION("方向"),
    SYSTEM("系统"),
}

data class ShortcutItem(
    val title: String,
    val combo: String,
    val keycap: String,
)

/**
 * 手机远控 PC 的快捷操作目录。所有 combo 必须在协议白名单 [ControlPacketCodec.KEY_SHORTCUTS]
 * 内，避免 UI 能点但 PC 端拒绝，或误开放危险系统组合。
 */
object ShortcutCatalog {

    fun items(tab: ShortcutTab): List<ShortcutItem> = when (tab) {
        ShortcutTab.COMMON -> listOf(
            ShortcutItem("复制", "ctrl+c", "Ctrl+C"),
            ShortcutItem("粘贴", "ctrl+v", "Ctrl+V"),
            ShortcutItem("剪切", "ctrl+x", "Ctrl+X"),
            ShortcutItem("全选", "ctrl+a", "Ctrl+A"),
            ShortcutItem("撤销", "ctrl+z", "Ctrl+Z"),
            ShortcutItem("保存", "ctrl+s", "Ctrl+S"),
        )
        ShortcutTab.KEYS -> listOf(
            ShortcutItem("Esc", "esc", "Esc"),
            ShortcutItem("Tab", "tab", "Tab"),
            ShortcutItem("回车", "enter", "Enter"),
            ShortcutItem("退格", "backspace", "Backspace"),
            ShortcutItem("删除", "delete", "Delete"),
            ShortcutItem("空格", "space", "Space"),
        )
        ShortcutTab.NAVIGATION -> listOf(
            ShortcutItem("向上", "up", "↑"),
            ShortcutItem("向下", "down", "↓"),
            ShortcutItem("向左", "left", "←"),
            ShortcutItem("向右", "right", "→"),
            ShortcutItem("上一页", "pageup", "PageUp"),
            ShortcutItem("下一页", "pagedown", "PageDown"),
        )
        ShortcutTab.SYSTEM -> listOf(
            ShortcutItem("切换窗口", "alt+tab", "Alt+Tab"),
            ShortcutItem("显示桌面", "win+d", "Win+D"),
            ShortcutItem("任务管理器", "ctrl+shift+esc", "Ctrl+Shift+Esc"),
            ShortcutItem("新标签页", "ctrl+t", "Ctrl+T"),
            ShortcutItem("关闭标签页", "ctrl+w", "Ctrl+W"),
            ShortcutItem("恢复标签页", "ctrl+shift+t", "Ctrl+Shift+T"),
        )
    }

    fun titleOf(combo: String): String =
        ShortcutTab.entries.asSequence()
            .flatMap { items(it).asSequence() }
            .firstOrNull { it.combo == combo }
            ?.title
            ?: combo

    /** 开发期与单测守卫：目录里每个组合都必须被协议白名单接受。 */
    fun allCombos(): List<String> =
        ShortcutTab.entries.flatMap { tab -> items(tab).map { it.combo } }

    fun isSupported(): Boolean = allCombos().all { it in ControlPacketCodec.KEY_SHORTCUTS }
}
