package io.github.wangnan05563.airmirror.pc.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class P2AControlDockTest {

    @Test
    fun `toolbar exposes five p2a actions at sixty four height`() {
        val toolbar = P2AControlToolbar()
        assertEquals(5, toolbar.buttonCount())
        assertEquals(P2AControlToolbar.HEIGHT_DP, toolbar.preferredSize.height)
        assertEquals(
            listOf("返回", "Home", "最近任务", "停止", "退出控制"),
            P2AControlAction.entries.map { toolbar.button(it).text },
        )
    }

    @Test
    fun `toolbar click reports action and stop has red emphasis`() {
        val toolbar = P2AControlToolbar()
        var last: P2AControlAction? = null
        toolbar.onAction = { last = it }
        toolbar.button(P2AControlAction.HOME).doClick()
        assertEquals(P2AControlAction.HOME, last)
        assertTrue(toolbar.button(P2AControlAction.STOP).background.red > 180)
        toolbar.hideDock()
    }

    @Test
    fun `auto hide waits three seconds and activity resets`() {
        val autoHide = P2AAutoHide()
        autoHide.activity(1_000)
        assertTrue(autoHide.tick(3_999))
        assertFalse(autoHide.tick(4_000))
        autoHide.activity(5_000)
        assertTrue(autoHide.tick(5_000))
    }

    @Test
    fun `global action encodes as p2a control input`() {
        val packet = ControlPacketCodec.decode(
            P2AControlCommands.global("req0123456789abcd", P2AControlAction.BACK, 7),
        )
        assertNotNull(packet)
        assertEquals(ControlPacketCodec.OP_INPUT, packet!!.op)
        assertEquals(ControlPacketCodec.Direction.P2A, packet.direction)
        assertEquals("req0123456789abcd", packet.requestId)
        assertEquals(7L, packet.seq)
        assertEquals(ControlPacketCodec.InputKind.GLOBAL, packet.kind)
        assertEquals(ControlPacketCodec.InputAction.BACK, packet.action)
        assertNull(packet.x)
        assertNull(packet.y)
    }

    @Test
    fun `stop encodes user stop frame`() {
        val packet = ControlPacketCodec.decode(P2AControlCommands.stop("req0123456789abcd"))
        assertNotNull(packet)
        assertEquals(ControlPacketCodec.OP_STOP, packet!!.op)
        assertEquals(ControlPacketCodec.Direction.P2A, packet.direction)
        assertEquals("req0123456789abcd", packet.requestId)
        assertEquals("user", packet.reason)
    }

    @Test(expected = IllegalArgumentException::class)
    fun `stop action cannot be encoded as global input`() {
        P2AControlCommands.global("req0123456789abcd", P2AControlAction.STOP, 1)
    }
}
