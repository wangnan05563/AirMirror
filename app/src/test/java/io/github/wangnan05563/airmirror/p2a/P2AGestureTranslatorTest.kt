package io.github.wangnan05563.airmirror.p2a

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class P2AGestureTranslatorTest {

    private fun input(
        kind: ControlPacketCodec.InputKind,
        action: ControlPacketCodec.InputAction,
        x: Double? = 0.5,
        y: Double? = 0.5,
        dy: Int? = null,
    ) = P2ARouteEvent.Input(
        requestId = "request-0123456789",
        kind = kind,
        action = action,
        x = x,
        y = y,
        pid = null,
        btn = "",
        dy = dy,
        seq = 1,
    )

    @Test
    fun `tap down and up becomes short path`() {
        val translator = P2AGestureTranslator(1080, 1920)
        assertNull(translator.translate(input(ControlPacketCodec.InputKind.TAP, ControlPacketCodec.InputAction.DOWN)))
        val command = translator.translate(
            input(ControlPacketCodec.InputKind.TAP, ControlPacketCodec.InputAction.UP, x = 0.5, y = 0.5),
        ) as P2AGestureCommand.Path
        assertEquals(80, command.durationMs)
        assertEquals(2, command.points.size)
        assertEquals(539.5f, command.points.first().x, 0.01f)
        assertEquals(959.5f, command.points.first().y, 0.01f)
    }

    @Test
    fun `drag accumulates move points`() {
        val translator = P2AGestureTranslator(1080, 1920)
        translator.translate(input(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.DOWN))
        translator.translate(input(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.MOVE, x = 0.6))
        translator.translate(input(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.MOVE, x = 0.7))
        val command = translator.translate(
            input(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.UP, x = 0.8),
        ) as P2AGestureCommand.Path
        assertEquals(200, command.durationMs)
        assertEquals(4, command.points.size)
    }

    @Test
    fun `long press uses 600ms stroke`() {
        val translator = P2AGestureTranslator(1080, 1920)
        translator.translate(input(ControlPacketCodec.InputKind.LONG, ControlPacketCodec.InputAction.DOWN))
        val command = translator.translate(
            input(ControlPacketCodec.InputKind.LONG, ControlPacketCodec.InputAction.UP),
        ) as P2AGestureCommand.Path
        assertEquals(600, command.durationMs)
    }

    @Test
    fun `scroll dy converts to vertical swipe`() {
        val translator = P2AGestureTranslator(1080, 1920)
        val command = translator.translate(
            input(ControlPacketCodec.InputKind.SCROLL, ControlPacketCodec.InputAction.UP, x = 0.0, y = 0.0, dy = 5),
        ) as P2AGestureCommand.Path
        assertEquals(2, command.points.size)
        assertEquals(540f, command.points.first().x, 0.01f)
        assertTrue(command.points.first().y > command.points.last().y)
    }

    @Test
    fun `global actions map directly`() {
        val translator = P2AGestureTranslator(1080, 1920)
        val command = translator.translate(
            input(ControlPacketCodec.InputKind.GLOBAL, ControlPacketCodec.InputAction.BACK, x = null, y = null),
        ) as P2AGestureCommand.Global
        assertEquals(ControlPacketCodec.InputAction.BACK, command.action)
    }

    @Test
    fun `cancel clears pending stroke`() {
        val translator = P2AGestureTranslator(1080, 1920)
        translator.translate(input(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.DOWN))
        assertNull(translator.translate(input(ControlPacketCodec.InputKind.DRAG, ControlPacketCodec.InputAction.CANCEL)))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `out of range coordinate is rejected`() {
        P2AGestureTranslator(1080, 1920)
            .translate(input(ControlPacketCodec.InputKind.TAP, ControlPacketCodec.InputAction.DOWN, x = 1.2))
    }
}
