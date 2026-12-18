package io.github.wangnan05563.airmirror.pc.multi

/**
 * 工作区布局与分页控制器（FR-06 / FR-14 / AC-02）：
 * - 布局切换只调用 [TerminalPoolModel.setLayout]，不重建会话、授权或同步组；
 * - 维护当前页码，并在终端增删/重排、窗口宽度或布局变化后收敛到合法范围；
 * - 翻页只改变可见瓦片集合，不改同步组（隐藏页终端仍参与同步，由设备池维护）。
 */
class WorkspaceLayoutController(
    private val pool: TerminalPoolModel,
    private val windowWidth: () -> Int = { Int.MAX_VALUE },
    private val onVisibleTerminalsChanged: (Set<String>) -> Unit = {},
) {
    var pageIndex: Int = 0
        private set

    val layout: LayoutMode get() = pool.layout

    /** 实际生效布局：窄窗口下 3×3 临时按 2×2 计算（PRD §4.8）。 */
    val effectiveLayout: LayoutMode get() = LayoutEngine.effectiveMode(layout, windowWidth())

    val entries: List<TerminalEntry> get() = pool.entries()

    val pageCount: Int get() = LayoutEngine.pageCount(effectiveLayout, entries.size)

    /** 仅网格布局且终端数超过一页容量时显示分页器（◀ 1/2 ▶）。 */
    val showPager: Boolean get() = effectiveLayout.isGrid && pageCount > 1

    val canGoPrev: Boolean get() = showPager && pageIndex > 0

    val canGoNext: Boolean get() = showPager && pageIndex < pageCount - 1

    /** 当前分页文本，例如 `1/2`。 */
    val pagerLabel: String get() = pagerText(pageIndex, pageCount)

    /** 当前网格页；单屏 Tab 返回 null，页码越界时自动收敛。 */
    fun currentPage(): GridPage? {
        val page = LayoutEngine.gridPage(effectiveLayout, entries, pageIndex)
        if (page != null) pageIndex = page.pageIndex
        return page
    }

    fun visibleTerminalIds(): Set<String> =
        LayoutEngine.visibleTerminalIds(effectiveLayout, entries, pageIndex)

    /** 切换布局：只改显示组织，不触碰任何会话/授权/同步状态（AC-02）。 */
    fun setLayout(mode: LayoutMode): Boolean {
        val changed = pool.setLayout(mode)
        if (changed) {
            clampPage()
            onVisibleTerminalsChanged(visibleTerminalIds())
        }
        return changed
    }

    fun nextPage(): Boolean {
        if (!canGoNext) return false
        pageIndex += 1
        onVisibleTerminalsChanged(visibleTerminalIds())
        return true
    }

    fun prevPage(): Boolean {
        if (!canGoPrev) return false
        pageIndex -= 1
        onVisibleTerminalsChanged(visibleTerminalIds())
        return true
    }

    fun goToPage(index: Int): Boolean {
        val target = index.coerceIn(0, pageCount - 1)
        if (target == pageIndex) return false
        pageIndex = target
        onVisibleTerminalsChanged(visibleTerminalIds())
        return true
    }

    /** 当前布局下各终端的画质/帧率解码档位（FR-08 / AC-14）。 */
    fun qualityPlan(
        focusedId: String? = pool.selectedDeviceId,
        config: QualityProfileConfig = QualityProfileConfig(priority = pool.qualityPriority),
        capabilityFor: (TerminalEntry) -> TerminalCapability = { TerminalCapability() },
    ): Map<String, StreamQuality> = QualityPolicy.assign(
        entries = entries,
        layout = effectiveLayout,
        visibleIds = visibleTerminalIds(),
        focusedId = focusedId,
        syncEnabled = pool.syncEnabled,
        config = config,
        capabilityFor = capabilityFor,
    )

    /** 终端增删、重排或窗口宽度变化后调用：保持当前页，越界时收敛。 */
    fun sync(): Boolean {
        val beforeVisible = visibleTerminalIds()
        clampPage()
        val afterVisible = visibleTerminalIds()
        if (beforeVisible != afterVisible) {
            onVisibleTerminalsChanged(afterVisible)
            return true
        }
        return false
    }

    /** 定位到某终端所在网格页（单屏 Tab 切回网格时使用）。 */
    fun revealTerminal(deviceId: String): Int {
        val target = LayoutEngine.pageForTerminal(effectiveLayout, entries, deviceId).coerceIn(0, pageCount - 1)
        goToPage(target)
        return pageIndex
    }

    private fun clampPage() {
        val max = (pageCount - 1).coerceAtLeast(0)
        pageIndex = pageIndex.coerceIn(0, max)
    }

    companion object {
        const val EMPTY_SLOT_LABEL = "＋ 添加终端"
        const val PAGER_PREV_LABEL = "◀"
        const val PAGER_NEXT_LABEL = "▶"

        fun pagerText(pageIndex: Int, pageCount: Int): String = "${pageIndex + 1}/${pageCount.coerceAtLeast(1)}"
    }
}