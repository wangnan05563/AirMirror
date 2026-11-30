package io.github.wangnan05563.airmirror.perf

import java.util.ArrayDeque

/**
 * 早到帧的等待队列（PRD FR-09 处理规则「早到的帧等待」）。
 *
 * 音频是主时钟，画面只能等它：帧的 pts 比主时钟超前容忍区时先扣在队列里，到点再喂解码器。
 * 不扣住就等于让画面恒定领先声音一整条音频链路的延迟，音画偏差永远压不进验收口径。
 * 队列只做「延后」，不做丢弃——抽掉中间帧会断参考链、画面发花，那是 [AvSync.VideoAction.DROP] 的活。
 */
class VideoHold<T>(private val maxHeld: Int = DEFAULT_HELD) {

    private val queue = ArrayDeque<Pair<T, Long>>()

    /** 历史上最多同时扣住几帧，取证看这一条判断等待有没有失控 */
    var peak = 0
        private set

    /** 积压到上限、没到点就提前放行的帧数：真出现说明画面已经追不上音频 */
    var forced = 0L
        private set

    fun size(): Int = queue.size

    fun isEmpty(): Boolean = queue.isEmpty()

    /** 扣住一帧，[dueAtMs] 到点放行。 */
    fun add(item: T, dueAtMs: Long) {
        queue.addLast(item to dueAtMs)
        if (queue.size > peak) peak = queue.size
    }

    /**
     * 取出可以上屏的帧，保持入队顺序。
     * 扣到上限时把最旧的先放出去：等待本身是延迟，宁可让它早几十毫秒上屏，
     * 也不要为了严守基准把整条视频链路越拖越深。
     */
    fun takeDue(nowMs: Long): List<T> {
        if (queue.isEmpty()) return emptyList()
        val out = ArrayList<T>()
        while (queue.isNotEmpty()) {
            val (item, dueAt) = queue.first()
            if (dueAt > nowMs && queue.size <= maxHeld) break
            queue.pollFirst()
            if (dueAt > nowMs) forced++
            out.add(item)
        }
        return out
    }

    /** 主时钟换了基准（硬对齐、重新对齐、暂停）：扣着的帧没有新基准可等，按原序立即放行。 */
    fun drain(): List<T> = queue.map { it.first }.also { queue.clear() }

    companion object {
        /** 30fps 下约 400ms 的在途帧数：再深就不是同步，是自己造延迟了 */
        const val DEFAULT_HELD = 12
    }
}
