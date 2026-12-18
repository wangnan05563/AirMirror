package io.github.wangnan05563.airmirror.pc.multi

/** FR-08 设置项「画质优先 / 流畅优先」。 */
enum class QualityPriority(val label: String) {
    QUALITY("画质优先"),
    FLOW("流畅优先"),
}

/** FR-12 单屏快捷操作条的画质档位：自动 / 高清 / 流畅，点击按钮按此顺序循环。 */
enum class SingleScreenQuality(val label: String, val detail: String) {
    AUTO("自动", "自动"),
    HD("高清", "高清 1080p"),
    FLOW("流畅", "流畅 480p");

    fun next(): SingleScreenQuality = entries[(ordinal + 1) % entries.size]
}

/** FR-08 瓦片在画质策略中的角色（由布局可见性与同步/聚焦身份决定）。 */
enum class TileQualityRole(val label: String) {
    FOCUSED("聚焦瓦片"),
    MASTER("主控瓦片"),
    SLAVE("从控预览"),
    HIDDEN("不可见"),
}

/** 不可见页 / 切到其他布局的终端处理方式：暂停解码，或降到最低帧率继续解码。 */
enum class HiddenDecodeMode(val label: String) {
    PAUSE("暂停解码"),
    LOWEST_FPS("最低帧率"),
}

data class QualityProfileConfig(
    val priority: QualityPriority = QualityPriority.QUALITY,
    val hiddenDecodeMode: HiddenDecodeMode = HiddenDecodeMode.PAUSE,
)

/** 终端能力上限（FR-08：「能力允许时 1080p30」）。 */
data class TerminalCapability(
    val supports1080p: Boolean = true,
    val maxFps: Int = 30,
)

/** 单台终端的解码/渲染档位；decodeEnabled=false 表示暂停解码。 */
data class StreamQuality(
    val width: Int,
    val height: Int,
    val fps: Int,
    val decodeEnabled: Boolean = true,
) {
    val label: String
        get() = if (!decodeEnabled) "已暂停解码" else "${width}x${height}@${fps}fps"
}

/**
 * 分级画质与帧率纯策略（FR-08 / AC-14）：
 * - 主控 / 聚焦瓦片：画质优先且能力允许 1080p30，否则 720p30；
 * - 网格从控预览：画质优先 480p15，流畅优先 360p10（均满足 AC-14 从控 ≥10fps）；
 * - 不可见页 / 切换至其他布局的终端：默认暂停解码，也可降为 360p5 最低帧率；
 * - 单屏 Tab 只有聚焦 Tab 解码，其余按不可见处理，切换布局后解码数量立即回落。
 */
object QualityPolicy {
    fun resolve(
        role: TileQualityRole,
        config: QualityProfileConfig = QualityProfileConfig(),
        capability: TerminalCapability = TerminalCapability(),
    ): StreamQuality {
        val maxFps = capability.maxFps.coerceAtLeast(1)
        return when (role) {
            TileQualityRole.HIDDEN -> when (config.hiddenDecodeMode) {
                HiddenDecodeMode.PAUSE -> StreamQuality(0, 0, 0, decodeEnabled = false)
                HiddenDecodeMode.LOWEST_FPS -> StreamQuality(640, 360, minOf(5, maxFps), decodeEnabled = true)
            }
            TileQualityRole.FOCUSED, TileQualityRole.MASTER -> {
                if (config.priority == QualityPriority.QUALITY && capability.supports1080p) {
                    StreamQuality(1920, 1080, minOf(30, maxFps), decodeEnabled = true)
                } else {
                    StreamQuality(1280, 720, minOf(30, maxFps), decodeEnabled = true)
                }
            }
            TileQualityRole.SLAVE -> when (config.priority) {
                QualityPriority.QUALITY -> StreamQuality(854, 480, minOf(15, maxFps), decodeEnabled = true)
                QualityPriority.FLOW -> StreamQuality(640, 360, minOf(10, maxFps), decodeEnabled = true)
            }
        }
    }

    /**
     * FR-12 单屏画质档位：自动沿用 FR-08 聚焦档位；高清优先 1080p30（能力不足回落 720p30）；
     * 流畅固定 480p30，确保单屏快速切换有明确且可复核的码率/分辨率语义。
     */
    fun resolveSingleScreen(
        quality: SingleScreenQuality,
        config: QualityProfileConfig = QualityProfileConfig(),
        capability: TerminalCapability = TerminalCapability(),
    ): StreamQuality {
        val maxFps = capability.maxFps.coerceAtLeast(1)
        return when (quality) {
            SingleScreenQuality.AUTO -> resolve(TileQualityRole.FOCUSED, config, capability)
            SingleScreenQuality.HD -> if (capability.supports1080p) {
                StreamQuality(1920, 1080, minOf(30, maxFps), decodeEnabled = true)
            } else {
                StreamQuality(1280, 720, minOf(30, maxFps), decodeEnabled = true)
            }
            SingleScreenQuality.FLOW -> StreamQuality(854, 480, minOf(30, maxFps), decodeEnabled = true)
        }
    }

    /** 判断终端在给定布局/可见集合/聚焦/同步状态下应使用的画质角色。 */
    fun resolveRole(
        entry: TerminalEntry,
        layout: LayoutMode,
        visibleIds: Set<String>,
        focusedId: String?,
        syncEnabled: Boolean,
    ): TileQualityRole {
        if (layout == LayoutMode.SINGLE_TAB) {
            // 单屏 Tab 的未选中 Tab 虽在 Tab 栏可见，但画面不可见，不继续解码（FR-08）。
            return if (focusedId != null && entry.deviceId == focusedId) TileQualityRole.FOCUSED else TileQualityRole.HIDDEN
        }
        if (entry.deviceId !in visibleIds) return TileQualityRole.HIDDEN
        if (focusedId != null && entry.deviceId == focusedId) return TileQualityRole.FOCUSED
        if (syncEnabled && entry.syncRole == SyncRole.MASTER) return TileQualityRole.MASTER
        return TileQualityRole.SLAVE
    }

    /** 为设备池全部终端生成当前档位表（保持 entries 顺序）。 */
    fun assign(
        entries: List<TerminalEntry>,
        layout: LayoutMode,
        visibleIds: Set<String>,
        focusedId: String?,
        syncEnabled: Boolean,
        config: QualityProfileConfig = QualityProfileConfig(),
        capabilityFor: (TerminalEntry) -> TerminalCapability = { TerminalCapability() },
    ): Map<String, StreamQuality> {
        val plan = LinkedHashMap<String, StreamQuality>()
        for (entry in entries) {
            val role = resolveRole(entry, layout, visibleIds, focusedId, syncEnabled)
            plan[entry.deviceId] = resolve(role, config, capabilityFor(entry))
        }
        return plan
    }
}