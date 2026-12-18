package io.github.wangnan05563.airmirror.pc.multi

/** 工作区布局模式（FR-06）：单屏 Tab / 2×2 / 3×3。布局切换只改变显示组织，不改变会话与授权。 */
enum class LayoutMode(val label: String, val columns: Int, val rows: Int) {
    SINGLE_TAB("单屏 Tab", 1, 1),
    GRID_2X2("2×2", 2, 2),
    GRID_3X3("3×3", 3, 3);

    val isGrid: Boolean get() = this != SINGLE_TAB

    /** 网格每页容量；单屏 Tab 不分页，返回 0。 */
    val pageSize: Int get() = if (isGrid) columns * rows else 0
}

/** 网格中的一格；[terminal] 为空表示缺位占位（UI 显示「＋ 添加终端」）。 */
data class TileSlot(
    val indexInPage: Int,
    val terminal: TerminalEntry?,
)

data class GridPage(
    val layout: LayoutMode,
    val pageIndex: Int,
    val pageCount: Int,
    val slots: List<TileSlot>,
    val terminalCount: Int,
)

/**
 * 纯函数布局计算，供网格视图 / 分页器 / 解码调度共用：
 * - 2×2 每页 4 台，3×3 每页 9 台，超出自动分页；
 * - 不足一页的格子补空占位（＋ 添加终端）；
 * - 窗口宽度 < 1024px 时 3×3 临时降为 2×2（PRD §4.8）。
 */
object LayoutEngine {
    const val NARROW_WINDOW_WIDTH = 1024

    fun pageCount(mode: LayoutMode, terminalCount: Int): Int {
        if (!mode.isGrid) return 1
        val size = mode.pageSize
        return maxOf(1, (maxOf(0, terminalCount) + size - 1) / size)
    }

    /** 网格分页；单屏 Tab 返回 null（单屏视图使用 Tab 栏而不是网格）。 */
    fun gridPage(mode: LayoutMode, terminals: List<TerminalEntry>, requestedPage: Int): GridPage? {
        if (!mode.isGrid) return null
        val pageCount = pageCount(mode, terminals.size)
        val pageIndex = requestedPage.coerceIn(0, pageCount - 1)
        val start = pageIndex * mode.pageSize
        val pageEntries = terminals.drop(start).take(mode.pageSize)
        val slots = List(mode.pageSize) { i ->
            TileSlot(indexInPage = i, terminal = pageEntries.getOrNull(i))
        }
        return GridPage(
            layout = mode,
            pageIndex = pageIndex,
            pageCount = pageCount,
            slots = slots,
            terminalCount = terminals.size,
        )
    }

    /** 当前可见（需要解码/渲染画面）的终端集合；隐藏页终端仍保留会话与同步身份。 */
    fun visibleTerminalIds(mode: LayoutMode, terminals: List<TerminalEntry>, requestedPage: Int): Set<String> {
        if (!mode.isGrid) return terminals.map { it.deviceId }.toSet()
        val start = requestedPage.coerceIn(0, pageCount(mode, terminals.size) - 1) * mode.pageSize
        return terminals.drop(start).take(mode.pageSize).map { it.deviceId }.toSet()
    }

    /** 某终端所在网格页（用于从单屏 Tab / 同步列表跳转定位）。 */
    fun pageForTerminal(mode: LayoutMode, terminals: List<TerminalEntry>, deviceId: String): Int {
        if (!mode.isGrid) return 0
        val index = terminals.indexOfFirst { it.deviceId == deviceId }
        if (index < 0) return 0
        return index / mode.pageSize
    }

    /** 窄窗口保护：3×3 在 <1024px 时临时按 2×2 计算。 */
    fun effectiveMode(mode: LayoutMode, windowWidth: Int): LayoutMode =
        if (mode == LayoutMode.GRID_3X3 && windowWidth in 1 until NARROW_WINDOW_WIDTH) LayoutMode.GRID_2X2 else mode

    /** 窄窗口降级提示文案；未发生降级返回 null。 */
    fun narrowWindowNotice(mode: LayoutMode, windowWidth: Int): String? =
        if (mode == LayoutMode.GRID_3X3 && windowWidth in 1 until NARROW_WINDOW_WIDTH) {
            "窗口较窄，3×3 已临时切换为 2×2"
        } else {
            null
        }
}