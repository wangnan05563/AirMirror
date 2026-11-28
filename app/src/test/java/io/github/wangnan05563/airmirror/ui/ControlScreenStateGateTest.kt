package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlScreenStateGateTest {

    @Test
    fun `screen off interrupts once and blocks injection`() {
        var now = 1_000L
        var interrupts = 0
        val gate = ControlScreenStateGate(nowMs = { now })
        gate.onInterrupt { interrupts++ }

        assertTrue(gate.update(screenOn = true, keyguardLocked = false))
        assertTrue(gate.canInject())

        now = 1_400L
        assertFalse(gate.update(screenOn = false, keyguardLocked = false))
        assertEquals(1, interrupts)
        assertFalse(gate.canInject())
        assertEquals(1_400L, gate.interruptedAtMs())

        assertFalse(gate.update(screenOn = false, keyguardLocked = false))
        assertEquals("同一轮息屏只释放一次", 1, interrupts)
    }

    @Test
    fun `unlock does not auto resume old authorization`() {
        var interrupts = 0
        val gate = ControlScreenStateGate()
        gate.onInterrupt { interrupts++ }

        gate.update(screenOn = true, keyguardLocked = false)
        gate.update(screenOn = true, keyguardLocked = true)
        assertEquals(1, interrupts)

        assertTrue("屏幕安全状态已恢复", gate.update(screenOn = true, keyguardLocked = false))
        assertFalse("旧授权不得自动恢复", gate.canInject())

        gate.markAuthorized()
        assertTrue(gate.canInject())
    }

    @Test
    fun `control stop latches until new authorization`() {
        val gate = ControlScreenStateGate()
        gate.update(screenOn = true, keyguardLocked = false)
        assertTrue(gate.canInject())

        gate.markStopped()
        assertFalse(gate.canInject())
        assertTrue(gate.update(screenOn = true, keyguardLocked = false))
        assertFalse("收到 STOP 后不能因亮屏自动恢复", gate.canInject())
        gate.markAuthorized()
        assertTrue(gate.canInject())
    }

    @Test
    fun `initial state is safe and has no interrupt timestamp`() {
        val gate = ControlScreenStateGate()
        assertTrue(gate.canInject())
        assertNull(gate.interruptedAtMs())
    }
}
