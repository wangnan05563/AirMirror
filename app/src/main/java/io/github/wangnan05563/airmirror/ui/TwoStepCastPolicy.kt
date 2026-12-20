package io.github.wangnan05563.airmirror.ui

import io.github.wangnan05563.airmirror.net.DeviceRegistry
import io.github.wangnan05563.airmirror.net.DiscoveryLadder

/**
 * T06105 两步投屏的纯判定层：入口优先级、自动选中与决策计数都不依赖 android.*。
 *
 * 入口优先级：唯一在线且上次成功投屏的设备 > 同网在线设备列表 > 扫码 > 投屏码。
 * 自动选中必须同时满足：
 * 1. 发现窗口已稳定（[AUTO_SETTLE_MS]），避免第二台电视晚到时静默选错；
 * 2. 恰好一台在线且协议可用；
 * 3. 这台设备命中本机「上次成功投屏」记录，且记录未超过 30 天；
 * 4. 用户还没主动改动入口、这次没有自动尝试过、没有正在连接或投屏。
 *
 * 步骤计数只跟踪当前尝试里的主动选择：展开设备 1 次、选择镜像 1 次；输入投屏码与提交属于
 * 执行，不重复计数。扫码/投屏码入口切换、返回扫码、取消或失败后的重试都是可逆导航，不消耗
 * 计数且会开启新回合，反复操作不会被历史步骤挡下。
 */
object TwoStepCastPolicy {

    /** 发现稳定窗：完整走完三轮探测（1.5s/轮）再判定，避免第一台到了就抢先连、第二台晚到被静默忽略。 */
    const val AUTO_SETTLE_MS = DiscoveryLadder.DEFAULT_ROUND * DiscoveryLadder.DEFAULT_ROUNDS
    const val MAX_DECISIONS = 2

    enum class EntryMode { SCAN, CODE }

    data class Candidate(
        val fingerprint: String,
        val name: String,
        val online: Boolean,
        val supported: Boolean,
    )

    data class Trusted(
        val fingerprint: String,
        val usedAt: Long,
    )

    data class Input(
        val rows: List<Candidate>,
        val trusted: Trusted?,
        val now: Long,
        val discoverySettled: Boolean,
        val userChoseEntry: Boolean,
        val autoAttempted: Boolean,
        val connecting: Boolean,
        val casting: Boolean,
        val trustedTtl: Long = 30L * 24 * 60 * 60 * 1000,
    )

    fun defaultMode(cameraAvailable: Boolean): EntryMode =
        if (cameraAvailable) EntryMode.SCAN else EntryMode.CODE

    /** 返回唯一允许自动连接的设备；任何一条不满足都返回 null，宁可让用户点一下也不投错屏。 */
    fun autoTarget(input: Input): Candidate? {
        if (!input.discoverySettled || input.userChoseEntry || input.autoAttempted) return null
        if (input.connecting || input.casting) return null
        val trusted = input.trusted ?: return null
        if (trusted.fingerprint.isBlank() || trusted.usedAt <= 0L) return null
        val expired = input.now >= trusted.usedAt && input.now - trusted.usedAt >= input.trustedTtl
        if (expired) return null
        val online = input.rows.filter { it.online }
        if (online.size != 1) return null
        val only = online.single()
        if (!only.supported) return null
        return only.takeIf { it.fingerprint == trusted.fingerprint }
    }

    /**
     * 扫码入口是否露出：扫码模式下恒显示（T09200：不能再被在线设备列表挤掉，
     * 否则发现一台上线可用设备时扫码按钮偶发消失，用户无法走扫码路径）；
     * 投屏码模式隐藏扫码行，显示投屏码输入区。
     */
    @Suppress("UNUSED_PARAMETER")
    fun scanEntryVisible(rows: List<DeviceRegistry.Row>, mode: EntryMode): Boolean =
        mode == EntryMode.SCAN

    /**
     * 当前回合的步骤计数：保留两步目标用于度量，不再作为交互阻断条件。
     * [take] 仍可用于纯策略判定“本轮是否还有余量”，页面只调用不拦截的 [recordStep]。
     */
    class Budget(private val max: Int = MAX_DECISIONS) {
        var used: Int = 0
            private set

        val remaining: Int get() = (max - used).coerceAtLeast(0)

        fun take(): Boolean {
            if (used >= max) return false
            recordStep()
            return true
        }

        /** 记录一步但不返回/触发阻断：用于支持用户反复切换入口与重试的页面路径。 */
        fun recordStep() {
            if (used < max) used++
        }

        fun reset() {
            used = 0
        }
    }
}
