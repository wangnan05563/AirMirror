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

    /** FR-12 单屏快捷操作条画质档位；仅单屏布局生效，不改全局画质偏好。 */
    var singleScreenQuality: SingleScreenQuality = SingleScreenQuality.AUTO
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

    /** FR-16：当前网格档位的空格剩余格位提示；单屏 Tab 无网格格位，返回 null。 */
    fun emptySlotHint(mode: LayoutMode = effectiveLayout): String? =
        if (mode.isGrid) "${mode.label} 网格剩余格位" else null

    /** 当前页剩余空格数量（单屏 Tab 返回 0）。 */
    fun remainingEmptySlots(): Int = currentPage()?.slots?.count { it.terminal == null } ?: 0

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

    /** FR-15：上移一台终端并持久化顺序（已在首位返回 false）。 */
    fun moveTerminalUp(deviceId: String): Boolean = pool.moveUp(deviceId)

    /** FR-15：下移一台终端并持久化顺序（已在末位返回 false）。 */
    fun moveTerminalDown(deviceId: String): Boolean = pool.moveDown(deviceId)

    /** FR-15：按当前顺序紧凑填充格位并持久化；已紧凑时幂等返回 false。 */
    fun autoArrange(): Boolean = pool.autoArrange()

    /** 单屏 Tab 当前聚焦设备；未选中时回退到首台，空池返回 null（FR-10）。 */
    fun focusedDeviceId(): String? {
        val list = entries
        val selected = pool.selectedDeviceId
        if (selected != null && list.any { it.deviceId == selected }) return selected
        return list.firstOrNull()?.deviceId
    }

    /** 点击 Tab：只改选中设备，不改变会话/授权/同步状态（FR-10）。 */
    fun selectTab(deviceId: String): Boolean = pool.select(deviceId)

    /** Ctrl+1…9 直达：按 1 起始序号选择对应终端，越界返回 false。 */
    fun selectTabNumber(number: Int): Boolean {
        if (number !in 1..9) return false
        return selectTabIndex(number - 1)
    }

    fun selectTabIndex(index: Int): Boolean {
        val entry = entries.getOrNull(index) ?: return false
        return pool.select(entry.deviceId)
    }

    /** Ctrl+Tab：按当前顺序切换到下一台，末尾循环回第一台；不足两台不消费。 */
    fun selectNextTab(): Boolean {
        val list = entries
        if (list.size < 2) return false
        val current = list.indexOfFirst { it.deviceId == focusedDeviceId() }.coerceAtLeast(0)
        val target = list[(current + 1) % list.size]
        return pool.select(target.deviceId)
    }

    /** Ctrl+Shift+Tab：按当前顺序切换到上一台，首台循环回末尾；不足两台不消费。 */
    fun selectPreviousTab(): Boolean {
        val list = entries
        if (list.size < 2) return false
        val current = list.indexOfFirst { it.deviceId == focusedDeviceId() }.coerceAtLeast(0)
        val target = list[(current - 1 + list.size) % list.size]
        return pool.select(target.deviceId)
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

    /** 设置单屏画质档位；同一档位返回 false（不触发重复刷新）。 */
    fun setSingleScreenQuality(quality: SingleScreenQuality): Boolean {
        if (singleScreenQuality == quality) return false
        singleScreenQuality = quality
        return true
    }

    /** 单屏画质按钮：按 自动 → 高清 → 流畅 → 自动 循环。 */
    fun cycleSingleScreenQuality(): SingleScreenQuality {
        singleScreenQuality = singleScreenQuality.next()
        return singleScreenQuality
    }

    /** 当前布局下各终端的画质/帧率解码档位（FR-08 / AC-14）。 */
    fun qualityPlan(
        focusedId: String? = pool.selectedDeviceId,
        config: QualityProfileConfig = QualityProfileConfig(priority = pool.qualityPriority),
        capabilityFor: (TerminalEntry) -> TerminalCapability = { TerminalCapability() },
    ): Map<String, StreamQuality> {
        val base = QualityPolicy.assign(
            entries = entries,
            layout = effectiveLayout,
            visibleIds = visibleTerminalIds(),
            focusedId = focusedId,
            syncEnabled = pool.syncEnabled,
            config = config,
            capabilityFor = capabilityFor,
        )
        if (effectiveLayout != LayoutMode.SINGLE_TAB) return base
        val focused = focusedId ?: focusedDeviceId() ?: return base
        val entry = entries.firstOrNull { it.deviceId == focused } ?: return base
        val focusedQuality = QualityPolicy.resolveSingleScreen(singleScreenQuality, config, capabilityFor(entry))
        return base + (focused to focusedQuality)
    }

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
        const val EMPTY_SLOT_HINT_SUFFIX = "网格剩余格位"
        const val PAGER_PREV_LABEL = "◀"
        const val PAGER_NEXT_LABEL = "▶"

        fun pagerText(pageIndex: Int, pageCount: Int): String = "${pageIndex + 1}/${pageCount.coerceAtLeast(1)}"
    }
}