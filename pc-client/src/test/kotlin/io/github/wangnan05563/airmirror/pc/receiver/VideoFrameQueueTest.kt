package io.github.wangnan05563.airmirror.pc.receiver

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoFrameQueueTest {

    @Test
    fun `preserves frame order and drops oldest when full`() {
        val queue = VideoFrameQueue(capacity = 2)
        queue.put(PendingVideo(byteArrayOf(1), byteArrayOf(10)))
        queue.put(PendingVideo(byteArrayOf(2), byteArrayOf(20)))
        queue.put(PendingVideo(byteArrayOf(3), byteArrayOf(30)))
        assertEquals(2, queue.size())
        assertArrayEquals(byteArrayOf(20), queue.take()!!.payload)
        assertArrayEquals(byteArrayOf(30), queue.take()!!.payload)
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