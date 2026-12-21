package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlUiCopyTest {

    @Test
    fun `idle hides overlay and other states stay visible`() {
        assertFalse(ControlUiCopy.visible(ControlUiState()))
        ControlUiPhase.entries.filter { it != ControlUiPhase.IDLE }.forEach {
            assertTrue("phase=$it", ControlUiCopy.visible(ControlUiState(phase = it)))
        }
    }

    @Test
    fun `active status stays terse and keeps device in a11y copy`() {
        val active = ControlUiState(ControlUiPhase.ACTIVE, "书房台式机", ControlDirection.PHONE_TO_PC)
        // 2026-12-11：顶部横幅只留一句状态，设备名移到读屏描述，避免横幅越铺越大。
        assertEquals("正在控制电脑", ControlUiCopy.status(active))
        assertEquals("手机控制电脑", ControlUiCopy.direction(active))
        assertEquals("停止控制", ControlUiCopy.stopLabel(active))
        assertTrue(ControlUiCopy.canStop(active))
        assertTrue(ControlUiCopy.statusDescription(active).contains("书房台式机"))
        assertTrue(ControlUiCopy.statusDescription(active).contains("点按停止控制"))
        assertEquals("停止控制，立即释放鼠标并退出", ControlUiCopy.stopActionDescription(active))
    }

    @Test
    fun `requested is cancellable and not called stop`() {
        val requested = ControlUiState(ControlUiPhase.REQUESTED, "客厅电脑")
        assertEquals("等待电脑授权", ControlUiCopy.status(requested))
        assertEquals("取消请求", ControlUiCopy.stopLabel(requested))
        assertTrue(ControlUiCopy.statusDescription(requested).contains("等待电脑"))
    }

    @Test
    fun `terminal states explain reason without raw exception`() {
        assertEquals("已停止：电脑已锁屏", ControlUiCopy.status(ControlUiState(ControlUiPhase.STOPPED, reason = "lock")))
        assertEquals("已停止：录屏授权已撤销", ControlUiCopy.status(ControlUiState(ControlUiPhase.STOPPED, reason = "projection_revoked")))
        assertEquals("电脑已拒绝控制", ControlUiCopy.status(ControlUiState(ControlUiPhase.DENIED)))
        assertEquals("控制失败：连接异常", ControlUiCopy.status(ControlUiState(ControlUiPhase.ERROR, reason = "error")))
        assertFalse(ControlUiCopy.canStop(ControlUiState(ControlUiPhase.STOPPED)))
        assertFalse(ControlUiCopy.canStop(ControlUiState(ControlUiPhase.ERROR)))
    }

    @Test
    fun `unknown reason does not expose raw detail`() {
        assertEquals("已停止", ControlUiCopy.status(ControlUiState(ControlUiPhase.STOPPED, reason = "java.io.IOException")))
    }

    @Test
    fun `p2a direction uses controlled side copy and reject label`() {
        val requested = ControlUiState(ControlUiPhase.REQUESTED, "书房电脑", ControlDirection.PC_TO_PHONE)
        assertEquals("电脑请求控制本机", ControlUiCopy.status(requested))
        assertEquals("拒绝控制", ControlUiCopy.stopLabel(requested))
        assertTrue(ControlUiCopy.statusDescription(requested).contains("30 秒"))
        assertTrue(ControlUiCopy.stopActionDescription(requested).contains("拒绝"))
        assertTrue(ControlUiCopy.stopActionDescription(ControlUiState(ControlUiPhase.REQUESTED)).contains("取消"))

        val active = ControlUiState(ControlUiPhase.ACTIVE, "书房电脑", ControlDirection.PC_TO_PHONE)
        assertEquals("电脑正在控制本机", ControlUiCopy.status(active))
        assertEquals("电脑控制手机", ControlUiCopy.direction(active))
        assertTrue(ControlUiCopy.statusDescription(active).contains("正在控制本机"))
        assertTrue(ControlUiCopy.statusDescription(active).contains("书房电脑"))

        val denied = ControlUiState(ControlUiPhase.DENIED, "书房电脑", ControlDirection.PC_TO_PHONE)
        assertEquals("本机已拒绝电脑控制", ControlUiCopy.status(denied))
    }

    @Test
    fun `seedless states keep copy differences unique`() {
        val statuses = listOf(
            ControlUiPhase.REQUESTED,
            ControlUiPhase.GRANTED,
            ControlUiPhase.ACTIVE,
            ControlUiPhase.STOPPED,
            ControlUiPhase.DENIED,
            ControlUiPhase.ERROR,
        ).map { ControlUiCopy.status(ControlUiState(it, "客厅电脑")) }
        assertEquals(statuses.size, statuses.toSet().size)
    }

    @Test
    fun `virtual mouse copy names relative movement left right and fine mode`() {
        assertEquals("虚拟鼠标", ControlUiCopy.virtualMouseLabel())
        assertEquals("精细", ControlUiCopy.fineLabel())
        assertTrue(ControlUiCopy.virtualMouseDescription(false).contains("相对移动"))
        assertTrue(ControlUiCopy.virtualMouseDescription(false).contains("任意位置"))
        assertTrue(ControlUiCopy.virtualMouseDescription(true).contains("开启"))
        assertTrue(ControlUiCopy.virtualMouseHint().contains("任意位置"))
        assertTrue(ControlUiCopy.virtualMouseHint().contains("单击左键"))
        assertTrue(ControlUiCopy.virtualMouseHint().contains("长按右键"))
        assertTrue(ControlUiCopy.fineDescription(true).contains("精细模式"))
        assertEquals("已恢复触摸控制", ControlUiCopy.virtualMouseAnnouncement(false))
    }

    @Test
    fun `gesture hint names all mvp gestures without button substitutes`() {
        val hint = ControlUiCopy.gestureHint()
        assertTrue(hint.contains("单指点击"))
        assertTrue(hint.contains("拖拽"))
        assertTrue(hint.contains("长按"))
        assertTrue(hint.contains("双指"))
        assertFalse(hint.contains("左键按钮"))
        assertFalse(hint.contains("右键按钮"))
    }
}
