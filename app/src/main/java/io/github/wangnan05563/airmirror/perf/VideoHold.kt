package io.github.wangnan05563.airmirror.perf

import java.util.ArrayDeque

/**
 * 早到帧的等待队列（PRD FR-09 处理规则「早到的帧等待」）。
 *
 * 音频是主时钟，画面只能等它：帧的 pts 比主时钟超前容忍区时先扣在队列里，到点再喂解码器。
 * 不扣住就等于让画面恒定领先声音一整条音频链路的延迟，音画偏差永远压不进验收口径。
 * 队列只做「延后」，不做丢弃——抽掉中间帧会断参考链、画面发花，那是 [AvSync.VideoAction.DROP] 的活。
 */
class VideoHold<T>(private var maxHeld: Int = heldCapFor(DEFAULT_FPS)) {

    private val queue = ArrayDeque<Pair<T, Long>>()

    /** 历史上最多同时扣住几帧，取证看这一条判断等待有没有失控 */
    var peak = 0
        private set

    /** 积压到上限、没到点就提前放行的帧数：真出现说明画面已经追不上音频 */
    var forced = 0L
        private set

    fun size(): Int = queue.size

    fun isEmpty(): Boolean = queue.isEmpty()

    /**
     * 按当前档位帧率重算积压上限。
     * 队列的账是墙钟时长：同样扣 12 帧，30fps 是 400ms、60fps 只有 200ms，
     * 按帧数封顶等于在低帧率档自己多造一倍的等待延迟（T06821 的 AC-03 命中率就这么掉的）。
     */
    fun capFps(fps: Int) {
        maxHeld = heldCapFor(fps)
    }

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
        /**
         * 队列最多积压多久的墙钟时长。
         * 200ms 在 30fps 档等于 6 帧（原来固定 12 帧＝400ms，等待本身把画面推到容忍区外），
         * 在 60fps 档等于 12 帧，与 T06820 已验证过的高帧率行为同一个数。
         */
        const val MAX_HELD_MS = 200

        /** 还没拿到档位帧率时按 30fps 计，与真机稳态档一致 */
        const val DEFAULT_FPS = 30

        /** 墙钟时长换算成当前帧率下的帧数上限（向上取整），至少留 1 帧的等待。 */
        fun heldCapFor(fps: Int): Int = ((MAX_HELD_MS * fps + 999) / 1000).coerceAtLeast(1)
    }
}
