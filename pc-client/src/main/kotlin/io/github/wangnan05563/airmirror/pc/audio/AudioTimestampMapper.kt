package io.github.wangnan05563.airmirror.pc.audio

internal class AudioTimestampMapper(
    private val epochNanos: Long,
    private val qpcFrequency: Long,
    private val qpcOffsetNanos: Long,
) {
    fun sessionUs(qpc: Long): Long =
        (qpcOffsetNanos + qpcToNanos(qpc, qpcFrequency) - epochNanos) / 1_000L

    companion object {
        fun qpcToNanos(qpc: Long, frequency: Long): Long {
            require(frequency > 0L)
            val wholeSeconds = qpc / frequency
            val remainder = qpc % frequency
            return wholeSeconds * 1_000_000_000L + remainder * 1_000_000_000L / frequency
        }
    }
}
