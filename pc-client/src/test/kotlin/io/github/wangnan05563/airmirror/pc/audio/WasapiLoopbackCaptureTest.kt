package io.github.wangnan05563.airmirror.pc.audio

import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * WASAPI 回环采集冒烟：只验证 COM 初始化/Start/GetBuffer 不崩溃，
 * 不校验 PCM 内容（无声环境允许 0 帧）。
 */
class WasapiLoopbackCaptureTest {
    @Test
    fun loopbackStartsAndCapturesWithoutCrash() {
        val done = CountDownLatch(1)
        var error: String? = null
        val capture = WasapiLoopbackCapture(
            onPcm = { _, _ -> },
            onFormat = { println("format=$it") },
            onSilent = {},
            onError = { error = it; println("onError=$it"); done.countDown() },
        )
        try {
            if (!capture.start()) fail("WASAPI 不可用")
            if (!done.await(3, TimeUnit.SECONDS)) {
                error?.let { fail("WASAPI 报错：$it") }
            }
        } catch (t: Throwable) {
            t.printStackTrace()
            throw t
        } finally {
            capture.close()
        }
    }
}
