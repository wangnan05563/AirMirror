package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** T08614：虚拟鼠标相对位移、左右键与双指滚动的纯状态机测试。 */
class VirtualMouseControllerTest {

    private fun pointer(x: Float, y: Float, id: Int = 0) =
        ControlGestureRecognizer.Pointer(id, x, y)

    private fun enabled(): VirtualMouseController = VirtualMouseController().apply {
        setEnabled(true, 1L)
    }

    @Test
    fun `disabled controller ignores gestures`() {
        val controller = VirtualMouseController()
        assertTrue(controller.setEnabled(false, 1L).isEmpty())
        controller.onDown(10f, 10f, 2L)
        assertTrue(controller.onMove(listOf(pointer(20f, 20f)), 1000, 1000, 3L).isEmpty())
        assertTrue(controller.onUp(4L).isEmpty())
        assertFalse(controller.enabled)
    }

    @Test
    fun `enable parks pointer at center with a hover move`() {
        val controller = VirtualMouseController()
        val events = controller.setEnabled(true, 10L)

        assertTrue(controller.enabled)
        assertEquals(1, events.size)
        assertEquals(ControlGestureRecognizer.Kind.TAP, events[0].kind)
        assertEquals(ControlGestureRecognizer.Action.MOVE, events[0].action)
        assertEquals(0.5f, events[0].x)
        assertEquals(0.5f, events[0].y)
        assertEquals(10L, events[0].timeMs)
    }

    @Test
    fun `relative move waits for slop then uses screen width`() {
        val controller = enabled()
        controller.onDown(100f, 100f, 20L)
        assertTrue(controller.onMove(listOf(pointer(108f, 100f)), 1000, 1000, 30L).isEmpty())

        val events = controller.onMove(listOf(pointer(109f, 100f)), 1000, 1000, 40L)
        assertEquals(1, events.size)
        assertEquals(ControlGestureRecognizer.Kind.TAP, events[0].kind)
        assertEquals(ControlGestureRecognizer.Action.MOVE, events[0].action)
        assertEquals(0.509f, events[0].x!!, 0.0005f)
        assertEquals(0.5f, events[0].y!!, 0.0005f)
    }

    @Test
    fun `fine mode slows pointer and clamps to screen edges`() {
        val controller = enabled().apply { setFine(true) }
        controller.onDown(100f, 100f, 20L)
        val fineMove = controller.onMove(listOf(pointer(200f, 100f)), 1000, 1000, 30L).single()
        assertEquals(0.535f, fineMove.x!!, 0.0005f)

        controller.onMove(listOf(pointer(2000f, 2000f)), 1000, 1000, 40L)
        assertEquals(1f, controller.x)
        assertEquals(1f, controller.y)
        assertNull(controller.press)
    }

    @Test
    fun `tap without movement emits left down and up`() {
        val controller = enabled()
        controller.onDown(200f, 300f, 20L)
        val events = controller.onUp(30L)

        assertEquals(2, events.size)
        assertEquals(ControlGestureRecognizer.Kind.TAP, events[0].kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, events[0].action)
        assertEquals(ControlGestureRecognizer.Button.LEFT, events[0].button)
        assertEquals(ControlGestureRecognizer.Action.UP, events[1].action)
        assertEquals(ControlGestureRecognizer.Button.LEFT, events[1].button)
        assertNull(controller.press)
    }

    @Test
    fun `long press maps right button and its drag`() {
        val controller = enabled()
        controller.onDown(100f, 100f, 20L)

        val down = controller.onLongPress(520L).single()
        assertEquals(ControlGestureRecognizer.Kind.LONG, down.kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, down.action)
        assertEquals(ControlGestureRecognizer.Button.RIGHT, down.button)
        assertEquals(ControlGestureRecognizer.Button.RIGHT, controller.press)

        val move = controller.onMove(listOf(pointer(120f, 100f)), 1000, 1000, 540L).single()
        assertEquals(ControlGestureRecognizer.Kind.LONG, move.kind)
        assertEquals(ControlGestureRecognizer.Action.MOVE, move.action)
        assertEquals(ControlGestureRecognizer.Button.RIGHT, move.button)

        val up = controller.onUp(560L).single()
        assertEquals(ControlGestureRecognizer.Kind.LONG, up.kind)
        assertEquals(ControlGestureRecognizer.Action.UP, up.action)
        assertEquals(ControlGestureRecognizer.Button.RIGHT, up.button)
        assertNull(controller.press)
    }

    @Test
    fun `two fingers scroll without moving pointer`() {
        val controller = enabled()
        val startX = controller.x
        controller.onDown(100f, 100f, 20L)

        val down = controller.onMove(
            listOf(pointer(100f, 100f, 0), pointer(200f, 100f, 1)),
            1000,
            1000,
            30L,
        ).single()
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, down.kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, down.action)

        val move = controller.onMove(
            listOf(pointer(100f, 50f, 0), pointer(200f, 50f, 1)),
            1000,
            1000,
            40L,
        ).single()
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, move.kind)
        assertEquals(ControlGestureRecognizer.Action.MOVE, move.action)
        assertEquals(1, move.dy)
        assertEquals(startX, controller.x)

        val up = controller.onPointerUp(50L).single()
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, up.kind)
        assertEquals(ControlGestureRecognizer.Action.UP, up.action)
    }

    @Test
    fun `disable while right pressed releases button`() {
        val controller = enabled()
        controller.onDown(100f, 100f, 20L)
        controller.onLongPress(520L)

        val events = controller.setEnabled(false, 600L).single()
        assertEquals(ControlGestureRecognizer.Kind.LONG, events.kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, events.action)
        assertEquals(ControlGestureRecognizer.Button.RIGHT, events.button)
        assertFalse(controller.enabled)
        assertNull(controller.press)
    }

    @Test
    fun `two fingers pinch switch from scroll to zoom`() {
        val controller = enabled()
        controller.onDown(100f, 100f, 20L)
        val down = controller.onMove(
            listOf(pointer(100f, 100f, 0), pointer(200f, 100f, 1)),
            1000,
            1000,
            30L,
        ).single()
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, down.kind)

        val switch = controller.onMove(
            listOf(pointer(40f, 100f, 0), pointer(260f, 100f, 1)),
            1000,
            1000,
            40L,
        )
        assertEquals(2, switch.size)
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, switch[0].kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, switch[0].action)
        assertEquals(ControlGestureRecognizer.Kind.ZOOM, switch[1].kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, switch[1].action)

        val zoom = controller.onMove(
            listOf(pointer(0f, 100f, 0), pointer(300f, 100f, 1)),
            1000,
            1000,
            50L,
        ).single()
        assertEquals(ControlGestureRecognizer.Kind.ZOOM, zoom.kind)
        assertEquals(ControlGestureRecognizer.Action.MOVE, zoom.action)
        assertTrue(zoom.dy!! < 0)

        val up = controller.onPointerUp(60L).single()
        assertEquals(ControlGestureRecognizer.Kind.ZOOM, up.kind)
        assertEquals(ControlGestureRecognizer.Action.UP, up.action)
    }

    @Test
    fun `mouse bar press ignores screen touches and keeps button held until endButton`() {
        val controller = enabled()
        val down = controller.beginButton(ControlGestureRecognizer.Button.LEFT, 100L).single()
        assertEquals(ControlGestureRecognizer.Action.DOWN, down.action)
        controller.onDown(100f, 100f, 110L)
        assertTrue("鼠标条按住时屏幕单指不得改写状态", controller.onMove(listOf(pointer(150f, 150f)), 1000, 1000, 120L).isEmpty())
        assertTrue("鼠标条按住时双指不得误入滚动", controller.onMove(listOf(pointer(100f, 100f, 0), pointer(200f, 100f, 1)), 1000, 1000, 130L).isEmpty())
        assertTrue(controller.onUp(140L).isEmpty())
        assertTrue(controller.onCancel(145L).isEmpty())
        assertEquals(ControlGestureRecognizer.Button.LEFT, controller.press)

        val up = controller.endButton(ControlGestureRecognizer.Button.LEFT, 150L, cancelled = false).single()
        assertEquals(ControlGestureRecognizer.Action.UP, up.action)
        assertNull(controller.press)
    }

    @Test
    fun `beginButton releases active long press before bar press`() {
        val controller = enabled()
        controller.onDown(100f, 100f, 20L)
        controller.onLongPress(520L)
        val events = controller.beginButton(ControlGestureRecognizer.Button.LEFT, 530L)
        assertEquals(2, events.size)
        assertEquals(ControlGestureRecognizer.Kind.LONG, events[0].kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, events[0].action)
        assertEquals(ControlGestureRecognizer.Kind.TAP, events[1].kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, events[1].action)
        assertEquals(ControlGestureRecognizer.Button.LEFT, events[1].button)
    }

    @Test
    fun `endButton without matching press is ignored`() {
        val controller = enabled()
        assertTrue(controller.endButton(ControlGestureRecognizer.Button.LEFT, 100L, cancelled = false).isEmpty())
        controller.beginButton(ControlGestureRecognizer.Button.LEFT, 110L)
        assertTrue(controller.endButton(ControlGestureRecognizer.Button.RIGHT, 120L, cancelled = false).isEmpty())
        assertEquals(ControlGestureRecognizer.Button.LEFT, controller.press)
    }

    @Test
    fun `cancel during scroll releases scroll`() {
        val controller = enabled()
        controller.onDown(100f, 100f, 20L)
        controller.onMove(listOf(pointer(100f, 100f, 0), pointer(200f, 100f, 1)), 1000, 1000, 30L)

        val events = controller.onCancel(40L).single()
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, events.kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, events.action)
    }
}
