package io.github.wangnan05563.airmirror.pc.receiver

import io.github.wangnan05563.airmirror.protocol.Protocol
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoFrameQueueTest {

    private fun key(seq: Int) = PendingVideo(
        byteArrayOf(seq.toByte()),
        byteArrayOf(seq.toByte()),
        Protocol.Flags.KEY_FRAME,
        seq.toLong(),
    )

    private fun p(seq: Int) = PendingVideo(
        byteArrayOf(seq.toByte()),
        byteArrayOf(seq.toByte()),
        0,
        seq.toLong(),
    )

    @Test
    fun `overflow trims stale gop to newest keyframe instead of dropping p frames mid chain`() {
        val queue = VideoFrameQueue(capacity = 4)
        queue.put(key(0))
        queue.put(p(1))
        queue.put(key(2))
        queue.put(p(3))
        queue.put(p(4))
        assertEquals(3, queue.size())
        assertArrayEquals(byteArrayOf(2), queue.take()!!.payload)
        assertArrayEquals(byteArrayOf(3), queue.take()!!.payload)
        assertArrayEquals(byteArrayOf(4), queue.take()!!.payload)
    }

    @Test
    fun `overflow without room for a full gop waits for next keyframe`() {
        val queue = VideoFrameQueue(capacity = 2)
        queue.put(key(0))
        queue.put(p(1))
        queue.put(p(2))
        assertEquals(0, queue.size())
        queue.put(p(3))
        assertEquals(0, queue.size())
        queue.put(key(4))
        assertEquals(1, queue.size())
        assertArrayEquals(byteArrayOf(4), queue.take()!!.payload)
    }

    @Test
    fun `take waits for a frame and close unblocks it`() {
        val queue = VideoFrameQueue()
        val result = AtomicReference<PendingVideo?>()
        val done = CountDownLatch(1)
        Thread {
            result.set(queue.take())
            done.countDown()
        }.start()
        queue.put(PendingVideo(byteArrayOf(3), byteArrayOf(30)))
        assertEquals(true, done.await(2, TimeUnit.SECONDS))
        assertArrayEquals(byteArrayOf(30), result.get()!!.payload)

        val waiting = AtomicReference<PendingVideo?>()
        val waitDone = CountDownLatch(1)
        Thread {
            waiting.set(queue.take())
            waitDone.countDown()
        }.start()
        queue.close()
        assertEquals(true, waitDone.await(2, TimeUnit.SECONDS))
        assertNull(waiting.get())
    }
}