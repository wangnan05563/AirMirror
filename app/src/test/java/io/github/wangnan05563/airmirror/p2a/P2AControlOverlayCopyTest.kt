package io.github.wangnan05563.airmirror.p2a

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class P2AControlOverlayCopyTest {

    @Test
    fun `request reads device source scope and thirty second default`() {
        val device = P2AControlOverlayCopy.requestDevice("书房台式机")
        assertTrue(device.contains("书房台式机"))
        assertTrue(P2AControlOverlayCopy.requestSource().contains("同一局域网"))
        assertTrue(P2AControlOverlayCopy.requestScope().contains("点击"))
        assertTrue(P2AControlOverlayCopy.requestScope().contains("最近任务"))
        assertEquals("30 秒后自动拒绝", P2AControlOverlayCopy.countdown(30))
        assertEquals("0 秒后自动拒绝", P2AControlOverlayCopy.countdown(0))
        assertEquals("0 秒后自动拒绝", P2AControlOverlayCopy.countdown(-2))
    }

    @Test
    fun `active banner names controller and offers stop`() {
        assertEquals("电脑正在控制本机", P2AControlOverlayCopy.activeTitle())
        // T09022：设备名与停止说明只进读屏描述，不再出现在顶部可见文案里。
        assertEquals("控制设备：客厅电脑", P2AControlOverlayCopy.activeDetail("客厅电脑"))
        assertFalse(P2AControlOverlayCopy.activeDetail("客厅电脑").contains("可随时停止"))
        assertEquals("停止控制", P2AControlOverlayCopy.stopLabel())
        assertTrue(P2AControlOverlayCopy.stopDescription().contains("立即释放"))
        assertTrue(P2AControlOverlayCopy.denyDescription().contains("不会再次弹窗"))
    }

    @Test
    fun `terminal copy explains known reasons and hides raw exceptions`() {
        assertEquals("远程控制已停止：授权超时", P2AControlOverlayCopy.terminal("timeout"))
        assertEquals("远程控制已停止：本机已锁屏", P2AControlOverlayCopy.terminal("lock"))
        assertEquals("远程控制已停止：录屏授权已撤销", P2AControlOverlayCopy.terminal("projection_revoked"))
        assertEquals("远程控制已停止：无障碍已关闭", P2AControlOverlayCopy.terminal("accessibility_revoked"))
        assertEquals("远程控制已停止：用户已停止", P2AControlOverlayCopy.terminal("user"))
        assertEquals("远程控制已停止", P2AControlOverlayCopy.terminal("java.io.IOException"))
        assertFalse(P2AControlOverlayCopy.terminal("java.io.IOException").contains("IOException"))
    }
}
