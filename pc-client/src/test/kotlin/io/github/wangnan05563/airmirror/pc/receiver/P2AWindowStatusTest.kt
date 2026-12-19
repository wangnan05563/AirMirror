package io.github.wangnan05563.airmirror.pc.receiver

import org.junit.Assert.assertEquals
import org.junit.Test

class P2AWindowStatusTest {
    @Test
    fun keepsControlStatusAgainstContinuousFrames() {
        assertEquals("被拒绝 · timeout", p2aWindowStatus(true, "被拒绝 · timeout", "A2-sha256-86941738"))
        assertEquals("已发送控制请求", p2aWindowStatus(true, "已发送控制请求", "A2-sha256-86941738"))
        assertEquals("已授权 · ok", p2aWindowStatus(true, "已授权 · ok", "A2-sha256-86941738"))
        assertEquals("控制请求超时", p2aWindowStatus(true, "控制请求超时", "A2-sha256-86941738"))
    }

    @Test
    fun fallsBackToConnectedForPlainMirroring() {
        assertEquals("已连接 · A2-sha256-86941738", p2aWindowStatus(false, null, "A2-sha256-86941738"))
        assertEquals("已连接 · A2-sha256-86941738", p2aWindowStatus(true, null, "A2-sha256-86941738"))
    }
}