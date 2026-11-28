package io.github.wangnan05563.airmirror.p2a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2ACaptureLifecycleTest {

    private class Recorder : P2ACaptureLifecycle.Listener {
        val states = mutableListOf<P2ACaptureState>()
        val stops = mutableListOf<String>()
        var stopCaptureCount = 0

        override fun onState(state: P2ACaptureState) {
            states += state
        }

        override fun onStopCapture() {
            stopCaptureCount++
        }

        override fun onStopBroadcast(reason: String) {
            stops += reason
        }
    }

    @Test
    fun `consent only from foreground idle`() {
        val recorder = Recorder()
        val lifecycle = P2ACaptureLifecycle(recorder)
        assertFalse(lifecycle.requestConsent(activityForeground = false))
        assertEquals(P2ACaptureState.IDLE, lifecycle.state)
        assertEquals(P2AFgsPolicy.FOREGROUND_SERVICE_DENIED, lifecycle.lastError)
        assertTrue(lifecycle.requestConsent(activityForeground = true))
        assertEquals(P2ACaptureState.CONSENT_REQUIRED, lifecycle.state)
    }

    @Test
    fun `capturing requires foreground first`() {
        val lifecycle = P2ACaptureLifecycle(Recorder())
        assertFalse(lifecycle.markCapturing())
        lifecycle.requestConsent(true)
        assertFalse(lifecycle.markCapturing())
        assertTrue(lifecycle.onForegroundReady())
        assertTrue(lifecycle.markCapturing())
        assertEquals(P2ACaptureState.CAPTURING, lifecycle.state)
    }

    @Test
    fun `projection revoked releases within one second and broadcasts reason`() {
        val recorder = Recorder()
        val lifecycle = P2ACaptureLifecycle(recorder)
        lifecycle.requestConsent(true)
        lifecycle.onForegroundReady()
        lifecycle.markCapturing()
        val started = System.nanoTime()
        assertTrue(lifecycle.onProjectionRevoked())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(P2ACaptureState.RELEASED, lifecycle.state)
        assertEquals(listOf("projection_revoked"), recorder.stops)
        assertEquals(1, recorder.stopCaptureCount)
        assertTrue("释放耗时 ${elapsedMs}ms 必须 <1000ms", elapsedMs < 1_000)
        assertEquals(
            listOf(
                P2ACaptureState.CONSENT_REQUIRED,
                P2ACaptureState.FOREGROUND,
                P2ACaptureState.CAPTURING,
                P2ACaptureState.STOPPING,
                P2ACaptureState.RELEASED,
            ),
            recorder.states,
        )
    }

    @Test
    fun `lock releases within one second and broadcasts lock`() {
        val recorder = Recorder()
        val lifecycle = P2ACaptureLifecycle(recorder)
        lifecycle.requestConsent(true)
        lifecycle.onForegroundReady()
        lifecycle.markCapturing()
        val started = System.nanoTime()
        assertTrue(lifecycle.onBackgroundOrLock())
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(P2ACaptureState.RELEASED, lifecycle.state)
        assertEquals(listOf("lock"), recorder.stops)
        assertEquals(1, recorder.stopCaptureCount)
        assertTrue("释放耗时 ${elapsedMs}ms 必须 <1000ms", elapsedMs < 1_000)
        assertFalse(lifecycle.onBackgroundOrLock())
        assertEquals(listOf("lock"), recorder.stops)
    }

    @Test
    fun `lock before first frame also releases`() {
        val recorder = Recorder()
        val lifecycle = P2ACaptureLifecycle(recorder)
        lifecycle.requestConsent(true)
        lifecycle.onForegroundReady()
        assertTrue(lifecycle.onBackgroundOrLock())
        assertEquals(P2ACaptureState.RELEASED, lifecycle.state)
        assertEquals(listOf("lock"), recorder.stops)
        assertEquals(1, recorder.stopCaptureCount)
    }

    @Test
    fun `stop from idle or released is rejected`() {
        val lifecycle = P2ACaptureLifecycle(Recorder())
        assertFalse(lifecycle.stop("user"))
        lifecycle.requestConsent(true)
        lifecycle.onForegroundReady()
        lifecycle.markCapturing()
        assertTrue(lifecycle.stop("user"))
        assertFalse(lifecycle.stop("user"))
    }
}
