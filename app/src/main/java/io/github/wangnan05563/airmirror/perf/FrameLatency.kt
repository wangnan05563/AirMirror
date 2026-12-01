package io.github.wangnan05563.airmirror.perf

/**
 * 帧延迟分位数统计：按固定毫秒宽度的桶累计，内存恒定。
 *
 * 「P90 ≤150ms」这类指标必须在低内存盒子上跑几小时也拿得出分位数，
 * 留存样本数组（60fps × 8h ≈ 170 万点）不可行，因此只留桶计数与极值。
 * 落在同一个毫秒桶内的样本不可区分，取该桶下沿作为分位数值。
 *
 * ## 两套口径同时记（T06823）
 *
 * 接收端为了对齐音频主时钟会主动扣住早到的帧（[VideoHold]）。这部分等待是同步策略
 * 自己选的，不是链路跑不动，所以**画质阶梯判决**只看剔除等待的「管线延迟」；
 * 但用户眼睛看到的画面确实被扣住了，对外指标与取证必须看「含扣帧延迟」。
 * 一个数兼两件事已经造成过「同一条链路仅改统计口径就从 193ms 变成 13ms」的跨口径误读，
 * 因此这里把三者分开存：管线、含扣帧（逐帧相加）、扣帧时长本身。
 */
class FrameLatency(private val bucketMs: Int = DEFAULT_BUCKET_MS, private val bucketCount: Int = DEFAULT_BUCKETS) {

    /** 一套固定桶宽的分位数统计，管线口径与含扣帧口径各持一份。 */
    private class Buckets(private val bucketMs: Int, private val bucketCount: Int) {
        private val counts = IntArray(bucketCount)
        var samples = 0L
            private set
        private var totalMs = 0L
        private var maxMs = 0L

        /** 超出统计窗口（bucketMs × bucketCount）的样本数：分位数会被压到窗口下沿，报告时要点名 */
        var overCount = 0L
            private set

        /** 时钟基准不一致导致的负延迟样本数；非零说明打点本身不可信。 */
        var clockSkewCount = 0L
            private set

        fun record(latencyMs: Long) {
            if (latencyMs < 0) {
                clockSkewCount++
                return
            }
            samples++
            totalMs += latencyMs
            if (latencyMs > maxMs) maxMs = latencyMs
            // 下标必须先在 Long 上判断是否超出窗口再转 Int：两端时钟基准不同时，
            // 样本可能是一个几十天量级的正数（如一台设备 uptime 30 天、另一台刚重启），
            // 先 toInt 会截成负数，counts[负下标] 直接把解码线程崩掉。
            val index = latencyMs / bucketMs
            if (index >= bucketCount) {
                overCount++
                counts[bucketCount - 1]++
            } else {
                counts[index.toInt()]++
            }
        }

        /** 第 [percent] 百分位的延迟（毫秒）：取累计计数首次达到 ceil(n×p/100) 的那个桶的下沿。 */
        fun percentile(percent: Int): Long {
            if (samples == 0L) return 0L
            val p = percent.coerceIn(0, 100)
            var rank = (samples * p + 99) / 100
            if (rank < 1) rank = 1
            var accumulated = 0L
            for (index in counts.indices) {
                accumulated += counts[index]
                if (accumulated >= rank) return index.toLong() * bucketMs
            }
            return maxMs
        }

        fun averageMs(): Long = if (samples == 0L) 0L else totalMs / samples

        fun maxMs(): Long = maxMs

        fun reset() {
            counts.fill(0)
            samples = 0L
            totalMs = 0L
            maxMs = 0L
            overCount = 0L
            clockSkewCount = 0L
        }
    }

    private val pipeline = Buckets(bucketMs, bucketCount)
    private val withHold = Buckets(bucketMs, bucketCount)
    private val hold = Buckets(bucketMs, bucketCount)

    /** 参与统计的有效样本数（管线口径） */
    val samples: Long get() = pipeline.samples

    /** 超出统计窗口的样本数（管线口径） */
    val overCount: Long get() = pipeline.overCount

    val clockSkewCount: Long get() = pipeline.clockSkewCount

    /**
     * 记一帧：[latencyMs] 是剔除主动等待后的管线延迟，[holdMs] 是这帧按主时钟被扣住的时长。
     * [holdMs] 为负按 0 处理——放行时刻与入队时刻来自不同线程，倒挂时宁可少算等待。
     */
    fun record(latencyMs: Long, holdMs: Long = 0L) {
        pipeline.record(latencyMs)
        // 负样本是「打点不可信」而不是「延迟为负」，不能进含等待口径：
        // 拿 -1 加一个扣帧时长会造出一个看起来合理、实际没有观测支撑的读数。
        if (latencyMs < 0) return
        val held = holdMs.coerceAtLeast(0L)
        withHold.record(latencyMs + held)
        // 只有真被扣过的帧才进扣帧桶：0 等待也记账的话 hold.samples 就等于总帧数，
        // 「每一帧都进过队列」会变成假的统计事实，无扣帧会话的摘要也回不到旧格式。
        if (held > 0L) hold.record(held)
    }

    /** 第 [percent] 百分位的管线延迟（毫秒）：画质阶梯判决用的就是这个口径。 */
    fun percentile(percent: Int): Long = pipeline.percentile(percent)

    /** 第 [percent] 百分位的含扣帧延迟：用户实际看到画面被推迟多久，对外指标用这个。 */
    fun percentileWithHold(percent: Int): Long = withHold.percentile(percent)

    /** 第 [percent] 百分位的扣帧等待时长本身（毫秒）。 */
    fun holdPercentile(percent: Int): Long = hold.percentile(percent)

    fun holdAverageMs(): Long = hold.averageMs()

    fun holdMaxMs(): Long = hold.maxMs()

    /** 真正被扣过的帧数：入队时等待为 0 的帧不进扣帧桶，所以这个数就是「同步策略动了多少帧」。 */
    fun heldFrameCount(): Long = hold.samples

    /**
     * 已出窗序号（T06869）：每次 [snapshot] 递增，[reset] 不回卷。
     * 换解码流水线时桶要清零，但日志行的编号必须继续往前——否则同一个 logcat 文件里
     * 会出现两个 `win=1`，跨重连的取证行就无法配对。
     */
    private var windowSeq = 0L

    fun averageMs(): Long = pipeline.averageMs()

    fun maxMs(): Long = pipeline.maxMs()

    /** 取一张窗口快照交给延迟降级策略；调用方随后 [reset] 开始下一个窗口。 */
    fun snapshot(): LatencyWindow = LatencyWindow(
        frames = pipeline.samples,
        p50Ms = pipeline.percentile(50),
        p80Ms = pipeline.percentile(80),
        p90Ms = pipeline.percentile(90),
        averageMs = pipeline.averageMs(),
        maxMs = pipeline.maxMs(),
        overWindow = pipeline.overCount,
        clockSkew = pipeline.clockSkewCount,
        p50WithHoldMs = withHold.percentile(50),
        p80WithHoldMs = withHold.percentile(80),
        p90WithHoldMs = withHold.percentile(90),
        maxWithHoldMs = withHold.maxMs(),
        holdFrames = hold.samples,
        holdP50Ms = hold.percentile(50),
        holdP90Ms = hold.percentile(90),
        holdAvgMs = hold.averageMs(),
        holdMaxMs = hold.maxMs(),
        seq = ++windowSeq,
    )

    fun reset() {
        pipeline.reset()
        withHold.reset()
        hold.reset()
    }

    /**
     * 一行式摘要，直接进 logcat 与投屏状态行，便于「双端打点」取证。
     *
     * 前缀 `n= p50= p90= p99= avg= max=` 的键名与顺序不能动：既有取证脚本按这几个键解析管线口径。
     * 含扣帧口径以 `hold*` 前缀追加在后，缺省时整段不出现（无扣帧的会话日志保持原样）。
     */
    fun summary(): String {
        val builder = StringBuilder()
        builder.append("n=").append(pipeline.samples)
            .append(" p50=").append(pipeline.percentile(50)).append("ms")
            .append(" p90=").append(pipeline.percentile(90)).append("ms")
            .append(" p99=").append(pipeline.percentile(99)).append("ms")
            .append(" avg=").append(pipeline.averageMs()).append("ms")
            .append(" max=").append(pipeline.maxMs()).append("ms")
        if (pipeline.overCount > 0) builder.append(" over=").append(pipeline.overCount)
        if (pipeline.clockSkewCount > 0) builder.append(" skew=").append(pipeline.clockSkewCount)
        if (hold.samples > 0L) {
            builder.append(" holdN=").append(hold.samples)
                .append(" 延迟(含扣帧)p50=").append(withHold.percentile(50)).append("ms")
                .append(" 延迟(含扣帧)p90=").append(withHold.percentile(90)).append("ms")
                .append(" 延迟(含扣帧)max=").append(withHold.maxMs()).append("ms")
                .append(" 扣帧p50=").append(hold.percentile(50)).append("ms")
                .append(" 扣帧p90=").append(hold.percentile(90)).append("ms")
                .append(" 延迟(含扣帧)p80=").append(withHold.percentile(80)).append("ms")
                .append(" 管线p80=").append(pipeline.percentile(80)).append("ms")
        }
        return builder.toString()
    }

    companion object {
        const val DEFAULT_BUCKET_MS = 1

        /** 统计窗口 5000ms：远超镜像延迟的量级，又只是 20KB 计数数组 */
        const val DEFAULT_BUCKETS = 5_000
    }
}
