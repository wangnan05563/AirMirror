package io.github.wangnan05563.airmirror.pc

import java.util.ArrayDeque

/**
 * 把 FFmpeg `showinfo` 报出的帧时刻换算成本机 `System.nanoTime()` 轴上的**采集时刻**。
 *
 * 编码输出到达 [FfmpegCaptureEncoder] 时只能看到「现在」，用它当视频 PTS 会把整条
 * 采集+编码管线时延算进时间轴；音频侧已经改用 WASAPI 捕获 QPC，两者不同基准就会留下恒定正偏。
 * `showinfo` 在帧进入编码链之前打印，其 `pts_time` 是采集后端（gdigrab/ddagrab）自己的相对秒数，
 * 因此需要把它平移到会话时间轴上。
 */
class FrameArrivalClock(private val maxQueued: Int = DEFAULT_QUEUE) {

    private val lock = Any()
    private val ptsQueue = ArrayDeque<Long>()

    /** 采集流起点在 nanoTime 轴上的位置； stderr 只会带来额外延迟，所以取历史最小值。 */
    private var anchorNanos = Long.MIN_VALUE
    private var lastPtsUs = Long.MIN_VALUE
    @Volatile private var stream = 0L
    @Volatile var loggedFrames = 0L
        private set
    @Volatile var truncated = 0L
        private set

    /**
     * 开一路新采集流，返回本路代号。
     * 重建编码器时旧 FFmpeg 的 stderr 还会迟到吐出高 `pts_time` 的尾帧，混进新流就会把
     * 「到达时刻 − pts」锚到几秒前，画面时间轴整体倒退；调用方拿着代号喂行，旧路即可丢弃。
     */
    fun newStream(): Long = synchronized(lock) {
        ptsQueue.clear()
        anchorNanos = Long.MIN_VALUE
        lastPtsUs = Long.MIN_VALUE
        loggedFrames = 0L
        truncated = 0L
        ++stream
    }

    /**
     * @param ptsTimeUs 该帧在采集流内的微秒时刻
     * @param arrivalNanos 读到这行日志的本机时刻
     * @param streamToken [newStream] 返回的代号，非当前路的采样直接丢弃
     */
    fun onFrameLogged(ptsTimeUs: Long, arrivalNanos: Long, streamToken: Long = stream) {
        synchronized(lock) {
            if (streamToken != stream) return
            if (ptsTimeUs < lastPtsUs) {
                // 采集后端重启（换模式/换编码器）会重新从 0 计时，旧锚点会把新流算到过去
                ptsQueue.clear()
                anchorNanos = Long.MIN_VALUE
            }
            lastPtsUs = ptsTimeUs
            val candidate = arrivalNanos - ptsTimeUs * 1_000L
            if (anchorNanos == Long.MIN_VALUE || candidate < anchorNanos) anchorNanos = candidate
            if (ptsQueue.size >= maxQueued) {
                ptsQueue.pollFirst()
                truncated++
            }
            ptsQueue.addLast(ptsTimeUs)
            loggedFrames++
        }
    }

    /** 取下一个输出帧的采集时刻；还没有可用采样时返回 null，由调用方决定兜底。 */
    fun pollCaptureNanos(): Long? = synchronized(lock) {
        val pts = ptsQueue.pollFirst() ?: return null
        if (anchorNanos == Long.MIN_VALUE) null else anchorNanos + pts * 1_000L
    }

    /** 当前排队帧数，用于判断编码是否落后于采集（落后时队列增长属正常）。 */
    fun queued(): Int = synchronized(lock) { ptsQueue.size }

    fun reset() {
        newStream()
    }

    companion object {
        /** 5 秒 30fps 的在途帧数，超过说明采样与输出已经脱节，宁可丢弃最旧的也不无界增长。 */
        const val DEFAULT_QUEUE = 150

        private val SHOW_INFO = Regex("""n:\s*\d+\s+pts:\s*(-?\d+)\s+pts_time:\s*(-?\d+(?:\.\d+)?)""")

        /**
         * 解析 `showinfo` 行，返回该帧在采集流内的微秒时刻；非帧行返回 null。
         * 用 `pts_time` 而不是 `pts`：后者的时基随采集后端变化，`pts_time` 恒为秒。
         */
        fun parseShowInfo(line: String): Long? {
            val m = SHOW_INFO.find(line) ?: return null
            val seconds = m.groupValues[2].toDoubleOrNull() ?: return null
            return (seconds * 1_000_000L).toLong()
        }
    }
}
