package io.github.wangnan05563.airmirror.perf

import io.github.wangnan05563.airmirror.device.QualityTier
import io.github.wangnan05563.airmirror.device.QualityTiers

/**
 * 一个统计窗口的延迟结论（由 [FrameLatency.snapshot] 产出）。
 *
 * [overWindow] 与 [clockSkew] 必须一起带上：分位数是按桶取的，
 * 落在窗口外的样本全压在同一格子里，只看 p90 会把「延迟爆表」读成刚好卡在边界。
 *
 * `WithHold` 一组与 `hold*` 一组是 T06823 补的对外口径：[p50Ms]/[p90Ms]/[maxMs] 只算管线延迟
 * （供 [LatencyPolicy] 判阶梯），[p90WithHoldMs] 才是画面实际被推迟多久。两组必须同时留下，
 * 否则「p90 达标」这句话没有主语。
 */
data class LatencyWindow(
    val frames: Long,
    val p50Ms: Long,
    val p90Ms: Long,
    val averageMs: Long,
    val maxMs: Long,
    val overWindow: Long = 0L,
    val clockSkew: Long = 0L,
    val p50WithHoldMs: Long = 0L,
    val p90WithHoldMs: Long = 0L,
    val maxWithHoldMs: Long = 0L,
    val holdFrames: Long = 0L,
    val holdP50Ms: Long = 0L,
    val holdP90Ms: Long = 0L,
    val holdAvgMs: Long = 0L,
    val holdMaxMs: Long = 0L,
    val p80Ms: Long = 0L,
    val p80WithHoldMs: Long = 0L,
    val seq: Long = 0L,
) {
    /** 打点本身不可信（负样本占多数）时不能据此降档 */
    val isTrustworthy: Boolean get() = frames > 0 && clockSkew <= frames / 2

    /** 本窗有多少比例的渲染帧被主动扣过，取证要能一眼看出含等待口径覆盖了多大范围。 */
    val heldRatio: Double get() = if (frames <= 0L) 0.0 else holdFrames.toDouble() / frames.toDouble()

    /**
     * 前缀 `n= p50= p90= max=` 的键名与顺序是既有取证脚本的解析锚点，不能改；
     * 含扣帧口径以 `hold*` 追加在后，没有扣帧的会话保持与旧日志逐字节一致。
     *
     * `win=` 是本窗序号（T06869）：同一次关窗的 `latency` 行与 `av-drift` 行必须同号，
     * 否则「管线 p90 与含扣帧 p90 是否同一批帧」根本无从核对——既有报表 53%/63%
     * 的字段一致率就是这么来的（两条线各自取快照，取到的是相邻两窗）。
     */
    fun text(): String {
        val base = "n=$frames p50=${p50Ms}ms p90=${p90Ms}ms max=${maxMs}ms"
        if (holdFrames <= 0L) return base
        return "$base 延迟(含扣帧)p90=${p90WithHoldMs}ms 扣帧p50=${holdP50Ms}ms 扣帧p90=${holdP90Ms}ms 扣帧帧数=$holdFrames" +
            " 延迟(含扣帧)p50=${p50WithHoldMs}ms 延迟(含扣帧)p80=${p80WithHoldMs}ms 管线p80=${p80Ms}ms win=$seq"
    }
}

/**
 * 延迟降档序列（PRD REQ-077「不达标时先降帧率再降分辨率，不出现黑屏」）。
 *
 * 帧率先减半直到 [minFpsFloor]，帧率到底后才动分辨率，一路到 480p 为止；
 * 序列按「从好到差」排列，第 0 位就是基线。回升沿同一序列倒着走，
 * 这样降下去几档就只可能回到几档，不会越过协商好的画质上限。
 *
 * 注：REQ-136 写的是「超出优先牺牲分辨率」，与 REQ-077 的杠杆顺序相反；
 * 本实现按更具体的 FS-06 验收行 REQ-077 走，分歧已回写待裁决。
 */
class LatencyLadder(base: QualityTier, private val fpsFloor: Int = MIN_FPS_FLOOR) {

    /** 一档编码参数：档位决定分辨率上限与码率，[fps] 可以低于档位帧率 */
    data class Step(val tier: QualityTier, val fps: Int) {
        fun text(): String = "${tier.label}@${fps}"
    }

    val steps: List<Step> = buildSteps(base)

    /** 索引超出序列时按 [step] 的夹取规则收敛 */
    fun step(index: Int): Step = steps[index.coerceIn(0, steps.size - 1)]

    /**
     * 序列里第一个「不高于 [tier]」的一步，用于带宽骤降时一步跳过去（PRD FS-05「直接跳到可维持档位」）。
     * 回 -1 表示当前画质已经不比 [tier] 好，没什么可跳的。
     */
    fun indexOfTierAtOrBelow(tier: QualityTier): Int = steps.indexOfFirst { it.tier.rank >= tier.rank }

    /**
     * 序列里与 ([tier], [fps]) 最贴近的一档，用于阶梯重建后接着往下走：
     * 当前画质比整条新序列还好，说明这次重建本身就是降档，落在新序列的基线；
     * 比整条序列都差，说明已经在新序列的底部，落在最后。
     */
    fun indexNearest(tier: QualityTier, fps: Int): Int {
        val exact = steps.indexOfFirst { it.tier == tier && it.fps == fps }
        if (exact >= 0) return exact
        val sameTier = steps.indexOfLast { it.tier == tier }
        if (sameTier >= 0) return sameTier
        return if (tier.rank < steps.first().tier.rank) 0 else steps.size - 1
    }

    private fun buildSteps(base: QualityTier): List<Step> {
        if (!base.isUsable) return listOf(Step(base, 0))
        val list = ArrayList<Step>(6)
        var tier = base
        var fps = base.fps
        list.add(Step(tier, fps))
        while (true) {
            if (fps > fpsFloor) {
                fps = (fps / 2).coerceAtLeast(fpsFloor)
            } else {
                val lower = QualityTiers.downgrade(tier)
                if (lower == tier || !lower.isUsable) return list
                tier = lower
                fps = minOf(tier.fps, fps)
            }
            val next = Step(tier, fps)
            // 档位与帧率同时到边界时可能算出重复的一档，重复即到底
            if (next == list.last()) return list
            list.add(next)
        }
    }

    companion object {
        /** 镜像投屏低于 15fps 已经没有跟手意义，作为帧率下限 */
        const val MIN_FPS_FLOOR = 15
    }
}

/** 策略对当前窗口表态：保持不变、降一档、回升一档，或「已锁定、只提示」。 */
enum class LatencyMove { KEEP, DEGRADE, RECOVER, NOTIFY }

data class LatencyDecision(val move: LatencyMove, val stepIndex: Int, val reason: String)

/**
 * 端到端延迟达标的守护策略：输入窗口统计，输出该不该动画质。
 *
 * 四条不可省：
 * ① 迟滞——单个窗口超标就动画质，会让画面在档位间来回抖；
 * ② 动作后静默——换档要重建编码器并等 IDR，其间帧数少、延迟也没稳定下来；
 *    本机主动重建阶梯/下发上限走的是另一条路径，同样要静默（[notePipelineChange]）；
 * ③ 回升线低于达标线——踩着达标线回升，下一窗大概率又超标，来回砍；
 * ④ 到底就停——最低档之后继续「降」只会把流关掉，PRD 明确要不出现黑屏。
 */
class LatencyPolicy(
    private val targetP90Ms: Long = DEFAULT_TARGET_P90_MS,
    private val minFrames: Long = DEFAULT_MIN_FRAMES,
    private val badWindowsNeeded: Int = DEFAULT_BAD_WINDOWS,
    private val goodWindowsNeeded: Int = DEFAULT_GOOD_WINDOWS,
    private val settleWindows: Int = DEFAULT_SETTLE_WINDOWS,
    private val changeWindows: Int = DEFAULT_CHANGE_WINDOWS,
    private val recoverRatio: Double = RECOVER_RATIO,
) {
    private var badStreak = 0
    private var goodStreak = 0
    private var settling = 0

    /** 锁定后「放不稳」提示的静默窗数，避免 3 秒浮层被同一句话反复顶掉 */
    private var notifyQuiet = 0

    /** 当前处在降档序列的第几档（0 = 基线） */
    var stepIndex = 0
        private set

    /**
     * 用户锁定画质（PRD FS-05「手动锁定 | 锁定后不再自动升降，仅在严重卡顿时提示」）。
     * 锁定时策略照旧观察，但表态改成 NOTIFY：画质一格不动，只把「放不稳」说给用户。
     */
    @Volatile
    var locked: Boolean = false

    /** 会话重新开始：画质回到基线，观察计数全清 */
    fun reset() = anchorAt(0)

    /**
     * 本机主动换了管线（下发画质上限、阶梯重建、带宽直跳、主时钟换基准）：
     * 发送端要重建编码器并等 IDR，这几窗的帧成串到达，读数必然偏高。
     * 策略自己动作后已有 [settling]，但主动重建这条路径不经过它，
     * 没有这段静默就会把「换档瞬态」当成「这一档跑不动」而连着往下砍（T06820）。
     */
    fun notePipelineChange() {
        badStreak = 0
        if (settling < changeWindows) settling = changeWindows
    }

    /**
     * 阶梯重建后把当前档对齐到真实画质（接收端自己要求过降分辨率，新序列从那一档起步）。
     * 只夹住上界的话，「降到 720p」会让新阶梯立刻以为自己已经到底，480p 永远试不到；
     * 反过来当成基线，又会把刚降下去的画质误判成已恢复。
     */
    fun anchorAt(index: Int) {
        badStreak = 0
        goodStreak = 0
        settling = 0
        notifyQuiet = 0
        stepIndex = index.coerceAtLeast(0)
    }

    /**
     * [ladderLength] 是本次判定的降档序列长度（[LatencyLadder.steps]）。
     * 必须由调用方每次带上：阶梯在本机会话中会变短（硬解降档、对端改推低分辨率），
     * 漏带一次就会「以为只有一档」而永远不降级——这类静默失效比报错难查。
     */
    fun onWindow(window: LatencyWindow, ladderLength: Int): LatencyDecision {
        val steps = ladderLength.coerceAtLeast(1)
        if (stepIndex >= steps) stepIndex = steps - 1
        if (settling > 0) {
            settling--
            return keep("换档后观察 ${settling + 1}/${settleWindows}")
        }
        if (!window.isTrustworthy) return keep("打点样本不足，不动画质")
        if (window.frames < minFrames) return keep("窗口只有 ${window.frames} 帧")
        return when {
            isOver(window) -> degrade(window, steps)
            !isComfortable(window) -> {
                badStreak = 0
                goodStreak = 0
                keep("p90 ${window.p90Ms}ms 未超 ${targetP90Ms}ms，但高于回升线 ${recoverBarMs()}ms")
            }
            else -> recover()
        }
    }

    /** 超标窗：连续超窗才动档，锁定只发提示，已到最低档就保画面不黑屏。 */
    private fun degrade(window: LatencyWindow, steps: Int): LatencyDecision {
        goodStreak = 0
        badStreak++
        if (badStreak < badWindowsNeeded) return keep("超标 ${badStreak}/${badWindowsNeeded} 窗")
        badStreak = 0
        if (locked) {
            // 锁定 = 用户表了态，画质一格都不能动；但「放不稳」得说，只说不降（PRD FS-05）
            if (notifyQuiet > 0) {
                notifyQuiet--
                return keep("锁定中，提示静默剩 $notifyQuiet 窗")
            }
            notifyQuiet = NOTIFY_QUIET_WINDOWS
            return LatencyDecision(LatencyMove.NOTIFY, stepIndex, "档位已锁定，p90 ${window.p90Ms}ms 超 ${targetP90Ms}ms")
        }
        if (stepIndex >= steps - 1) return keep("已到最低档（第 $stepIndex 档），保画面不黑屏")
        stepIndex++
        settling = settleWindows
        return LatencyDecision(LatencyMove.DEGRADE, stepIndex, "p90 ${window.p90Ms}ms 超 ${targetP90Ms}ms")
    }

    /** 达标窗累计到阈值就回升一档；锁定或已在最高档时只清计数。 */
    private fun recover(): LatencyDecision {
        badStreak = 0
        notifyQuiet = 0
        goodStreak++
        if (goodStreak < goodWindowsNeeded) return keep(if (stepIndex > 0) "达标 ${goodStreak}/${goodWindowsNeeded} 窗，等回升" else "达标")
        if (stepIndex == 0) {
            goodStreak = 0
            return keep("达标")
        }
        if (locked) return keep("档位已锁定，不自动回升")
        stepIndex--
        goodStreak = 0
        settling = settleWindows
        return LatencyDecision(LatencyMove.RECOVER, stepIndex, "连续 ${goodWindowsNeeded + 1} 窗达标")
    }

    private fun isOver(window: LatencyWindow): Boolean =
        window.p90Ms > targetP90Ms || window.overWindow * 2 > window.frames

    /** 回升线：明显优于目标才算「这一档跑得轻松」，踩着达标线回升下一窗大概率又超标 */
    private fun isComfortable(window: LatencyWindow): Boolean = window.p90Ms <= recoverBarMs()

    private fun recoverBarMs(): Long = (targetP90Ms * recoverRatio).toLong()

    private fun keep(reason: String) = LatencyDecision(LatencyMove.KEEP, stepIndex, reason)

    companion object {
        /**
         * PRD REQ-003 / REQ-333 / REQ-380：1080p60 局域网同 Wi-Fi 下 P90 ≤150ms。
         *
         * ⚠ 本阈值判的是 [LatencyWindow.p90Ms]＝**管线口径**（已剔除 [VideoHold] 的主动等待），
         * 用途是「这一档画质跑不跑得动」的阶梯判决；它不等于 PRD 那句 glass-to-glass。
         * 对外声明延迟达标时必须同时给出 [LatencyWindow.p90WithHoldMs]（含扣帧口径），
         * 否则会出现同一条链路仅改统计口径就从 193ms 读成 13ms 的跨口径误读（T06823）。
         * 真实 glass-to-glass 仍需外接测量（慢动作拍屏或采集卡对齐时间码）标定。
         */
        const val DEFAULT_TARGET_P90_MS = 150L

        const val DEFAULT_MIN_FRAMES = 20L
        const val DEFAULT_BAD_WINDOWS = 2

        /**
         * 回升要连续几窗轻松达标。12 窗在 15fps 下≈24 秒，配合降档只需 2 窗，
         * 降下去就再也回不来（T06820 实测：30 分钟会话全程钉在最低档）。
         * 4 窗（15fps≈8 秒、60fps≈2 秒）配上 [RECOVER_RATIO] 的滞回才既快又不抖。
         */
        const val DEFAULT_GOOD_WINDOWS = 4
        const val DEFAULT_SETTLE_WINDOWS = 4

        /** 本机主动重建阶梯/下发上限后的静默窗数：换档要等编码器重建 + IDR */
        const val DEFAULT_CHANGE_WINDOWS = 3

        /** 回升线 = 达标线 × 0.8 */
        const val RECOVER_RATIO = 0.8

        /** 一次 30 帧窗口约 0.5～1 秒，静默 10 窗≈10 秒才再说一次「放不稳」 */
        const val NOTIFY_QUIET_WINDOWS = 10
    }
}
