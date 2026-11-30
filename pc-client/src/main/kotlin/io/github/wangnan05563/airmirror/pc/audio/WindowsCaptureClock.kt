package io.github.wangnan05563.airmirror.pc.audio

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer

internal object WindowsCaptureClock {
    fun create(epochNanos: Long): AudioTimestampMapper {
        val kernel = Native.load("kernel32", Kernel32::class.java)
        val frequencyOut = Memory(8)
        val counterOut = Memory(8)
        check(kernel.QueryPerformanceFrequency(frequencyOut) != 0)
        check(kernel.QueryPerformanceCounter(counterOut) != 0)
        val frequency = frequencyOut.getLong(0)
        val counter = counterOut.getLong(0)
        val offsetNanos = System.nanoTime() - AudioTimestampMapper.qpcToNanos(counter, frequency)
        return AudioTimestampMapper(epochNanos, frequency, offsetNanos)
    }

    private interface Kernel32 : Library {
        fun QueryPerformanceFrequency(lpFrequency: Pointer?): Int
        fun QueryPerformanceCounter(lpPerformanceCount: Pointer?): Int
    }
}
