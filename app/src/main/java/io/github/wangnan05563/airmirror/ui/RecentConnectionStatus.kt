package io.github.wangnan05563.airmirror.ui

/**
 * 首页「最近连接」在线态：历史记录只证明曾经连过，是否在线要由本轮发现结果决定。
 *
 * 独立成不依赖 android.* 的状态机，便于单测锁定「检测中 → 在线/离线」的迁移；
 * 界面只负责把状态渲染成角标。
 */
object RecentConnectionStatus {

    enum class State { CHECKING, ONLINE, OFFLINE }

    fun label(state: State): String = when (state) {
        State.CHECKING -> "检测中…"
        State.ONLINE -> "在线"
        State.OFFLINE -> "离线"
    }

    fun a11yLabel(state: State): String = when (state) {
        State.CHECKING -> "正在检测是否在线"
        State.ONLINE -> "在线"
        State.OFFLINE -> "离线"
    }

    /** 在线复用协议角标配色，离线复用离线角标，检测中走中性角标。 */
    fun tagKind(state: State): DeviceCardPolicy.TagKind = when (state) {
        State.ONLINE -> DeviceCardPolicy.TagKind.PROTOCOL
        State.OFFLINE -> DeviceCardPolicy.TagKind.OFFLINE
        State.CHECKING -> DeviceCardPolicy.TagKind.UNSUPPORTED
    }
}

/** 本轮发现内各台历史设备的在线状态；只跟踪历史列表里的指纹，未知设备不污染状态。 */
class RecentConnectionTracker {

    private val states = LinkedHashMap<String, RecentConnectionStatus.State>()
    /** 每个历史设备本轮由哪些发现源命中（如 NSD/UDP）；单个源 onLost 不能直接判离线。 */
    private val seenSources = HashMap<String, MutableSet<String>>()

    /** 页面回到前台或重新扫描：先把所有历史设备置为「检测中」，等发现回调或超时收口。 */
    fun reset(fingerprints: Collection<String>) {
        states.clear()
        seenSources.clear()
        for (fingerprint in fingerprints) {
            if (fingerprint.isNotBlank()) states[fingerprint] = RecentConnectionStatus.State.CHECKING
        }
    }

    fun stateOf(fingerprint: String): RecentConnectionStatus.State =
        states[fingerprint] ?: RecentConnectionStatus.State.OFFLINE

    fun onSeen(fingerprint: String, source: String = DEFAULT_SOURCE): Boolean {
        if (fingerprint !in states) return false
        seenSources.getOrPut(fingerprint) { LinkedHashSet() }.add(source)
        if (states[fingerprint] == RecentConnectionStatus.State.ONLINE) return false
        states[fingerprint] = RecentConnectionStatus.State.ONLINE
        return true
    }

    /** 只撤销该来源的命中；仍有其他来源在线时保持 ONLINE，全部来源都撤销后才离线。 */
    fun onLost(fingerprint: String, source: String = DEFAULT_SOURCE): Boolean {
        if (fingerprint !in states) return false
        val sources = seenSources[fingerprint] ?: return false
        if (!sources.remove(source)) return false
        if (sources.isNotEmpty()) return false
        if (states[fingerprint] == RecentConnectionStatus.State.OFFLINE) return false
        states[fingerprint] = RecentConnectionStatus.State.OFFLINE
        return true
    }

    /** 发现窗口结束：仍停在「检测中」的设备收口为「离线」，已命中的在线态保持不变。 */
    fun settle(): Boolean {
        var changed = false
        for ((fingerprint, state) in states) {
            if (state == RecentConnectionStatus.State.CHECKING) {
                states[fingerprint] = RecentConnectionStatus.State.OFFLINE
                changed = true
            }
        }
        return changed
    }

    private companion object {
        const val DEFAULT_SOURCE = "default"
    }
}