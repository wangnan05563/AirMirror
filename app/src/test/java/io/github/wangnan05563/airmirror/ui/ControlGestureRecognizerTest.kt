package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ControlGestureRecognizerTest {

    private val recognizer = ControlGestureRecognizer()

    private fun frame(
        action: ControlGestureRecognizer.Action,
        points: List<ControlGestureRecognizer.Pointer>,
        time: Long,
        rotation: Int = 0,
    ): ControlGestureRecognizer.TouchFrame =
        ControlGestureRecognizer.TouchFrame(action, points, time, rotation)

    private fun point(id: Int, x: Float, y: Float) = ControlGestureRecognizer.Pointer(id, x, y)

    @Test
    fun singleTapEmitsTapDownAndUpWithoutDrag() {
        assertTrue(recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_000)).events.isEmpty())
        val up = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.UP, listOf(point(0, 0.205f, 0.2f)), 1_100),
        )
        assertEquals(2, up.events.size)
        assertEquals(ControlGestureRecognizer.Kind.TAP, up.events[0].kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, up.events[0].action)
        assertEquals(ControlGestureRecognizer.Action.UP, up.events[1].action)
        assertEquals(0.2f, up.events[0].x!!, 0.0001f)
        assertEquals(0.205f, up.events[1].x!!, 0.0001f)
    }

    @Test
    fun dragEmitsDownMovesAndUp() {
        assertTrue(recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_000)).events.isEmpty())
        val move1 = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.3f, 0.3f)), 1_050),
        )
        assertEquals(2, move1.events.size)
        assertEquals(ControlGestureRecognizer.Kind.DRAG, move1.events[0].kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, move1.events[0].action)
        assertEquals(ControlGestureRecognizer.Action.MOVE, move1.events[1].action)

        val move2 = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.5f, 0.5f)), 1_100),
        )
        assertEquals(1, move2.events.size)
        val up = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.UP, listOf(point(0, 0.55f, 0.55f)), 1_150),
        )
        assertEquals(ControlGestureRecognizer.Action.UP, up.events.single().action)
        assertEquals(ControlGestureRecognizer.Kind.DRAG, up.events.single().kind)
    }

    @Test
    fun longPressAfter500msEmitsRightButtonOnly() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.4f, 0.4f)), 1_000))
        assertTrue(recognizer.onTick(1_400).events.isEmpty())
        val tick = recognizer.onTick(1_500)
        assertEquals(1, tick.events.size)
        assertEquals(ControlGestureRecognizer.Kind.LONG, tick.events[0].kind)
        assertEquals(ControlGestureRecognizer.Button.RIGHT, tick.events[0].button)
        assertNull(tick.events[0].dy)

        val up = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.UP, listOf(point(0, 0.4f, 0.4f)), 1_600),
        )
        assertEquals(ControlGestureRecognizer.Action.UP, up.events.single().action)
        assertEquals(ControlGestureRecognizer.Button.RIGHT, up.events.single().button)
        assertTrue(recognizer.onTick(2_000).events.isEmpty())
    }

    @Test
    fun movementBefore500msTurnsIntoDragNotLongPress() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_000))
        val move = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.4f, 0.4f)), 1_100),
        )
        assertEquals(ControlGestureRecognizer.Action.DOWN, move.events[0].action)
        assertTrue(recognizer.onTick(1_500).events.isEmpty())
        assertEquals(
            ControlGestureRecognizer.Kind.DRAG,
            recognizer.onFrame(
                frame(ControlGestureRecognizer.Action.UP, listOf(point(0, 0.4f, 0.4f)), 1_600),
            ).events.single().kind,
        )
    }

    @Test
    fun twoFingerSwipeUpScrollsPositiveAndStopsOnRelease() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.5f, 0.5f)), 1_000))
        val pointerDown = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.POINTER_DOWN,
                listOf(point(0, 0.4f, 0.5f), point(1, 0.6f, 0.5f)),
                1_050,
            ),
        )
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, pointerDown.events.single().kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, pointerDown.events.single().action)

        val swipeUp = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.MOVE,
                listOf(point(0, 0.4f, 0.3f), point(1, 0.6f, 0.3f)),
                1_100,
            ),
        )
        assertEquals(4, swipeUp.events.single().dy)
        assertNull(swipeUp.events.single().x)

        val swipeDown = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.MOVE,
                listOf(point(0, 0.4f, 0.35f), point(1, 0.6f, 0.35f)),
                1_150,
            ),
        )
        assertEquals(-1, swipeDown.events.single().dy)

        val end = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.POINTER_UP, listOf(point(0, 0.4f, 0.35f)), 1_200),
        )
        assertEquals(ControlGestureRecognizer.Action.UP, end.events.single().action)

        assertTrue(
            recognizer.onFrame(
                frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.4f, 0.2f)), 1_300),
            ).events.isEmpty(),
        )
    }

    @Test
    fun twoFingerSpreadSwitchesFromScrollToZoom() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.5f, 0.5f)), 1_000))
        recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.POINTER_DOWN,
                listOf(point(0, 0.4f, 0.5f), point(1, 0.6f, 0.5f)),
                1_050,
            ),
        )
        val spread = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.MOVE,
                listOf(point(0, 0.2f, 0.5f), point(1, 0.8f, 0.5f)),
                1_100,
            ),
        )
        assertEquals(2, spread.events.size)
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, spread.events[0].kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, spread.events[0].action)
        assertEquals(ControlGestureRecognizer.Kind.ZOOM, spread.events[1].kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, spread.events[1].action)

        val zoomIn = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.MOVE,
                listOf(point(0, 0.1f, 0.5f), point(1, 0.9f, 0.5f)),
                1_150,
            ),
        )
        val zoomEvent = zoomIn.events.single()
        assertEquals(ControlGestureRecognizer.Kind.ZOOM, zoomEvent.kind)
        assertEquals(ControlGestureRecognizer.Action.MOVE, zoomEvent.action)
        assertTrue("spread should zoom in with negative dy", zoomEvent.dy!! < 0)
        assertNull(zoomEvent.x)

        val end = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.POINTER_UP, listOf(point(0, 0.1f, 0.5f)), 1_200),
        )
        assertEquals(ControlGestureRecognizer.Kind.ZOOM, end.events.single().kind)
        assertEquals(ControlGestureRecognizer.Action.UP, end.events.single().action)
    }

    @Test
    fun secondFingerCancelsHeldRightButtonBeforeScrolling() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.4f, 0.4f)), 1_000))
        assertEquals(1, recognizer.onTick(1_500).events.size)
        val second = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.POINTER_DOWN,
                listOf(point(0, 0.4f, 0.4f), point(1, 0.6f, 0.4f)),
                1_550,
            ),
        )
        assertEquals(2, second.events.size)
        assertEquals(ControlGestureRecognizer.Kind.LONG, second.events[0].kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, second.events[0].action)
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, second.events[1].kind)
    }

    @Test
    fun secondFingerCancelsActiveDragBeforeScrolling() {        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_000))
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.4f, 0.4f)), 1_050))
        val second = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.POINTER_DOWN,
                listOf(point(0, 0.4f, 0.4f), point(1, 0.6f, 0.4f)),
                1_100,
            ),
        )
        assertEquals(2, second.events.size)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, second.events[0].action)
        assertEquals(ControlGestureRecognizer.Kind.DRAG, second.events[0].kind)
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, second.events[1].kind)
    }

    @Test
    fun twoFingerTapDoesNotBecomeLeftClick() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.4f, 0.4f)), 1_000))
        recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.POINTER_DOWN,
                listOf(point(0, 0.4f, 0.4f), point(1, 0.6f, 0.4f)),
                1_050,
            ),
        )
        val pointerUp = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.POINTER_UP, listOf(point(0, 0.4f, 0.4f)), 1_080),
        )
        assertEquals(ControlGestureRecognizer.Kind.SCROLL, pointerUp.events.single().kind)
        val up = recognizer.onFrame(frame(ControlGestureRecognizer.Action.UP, listOf(point(0, 0.4f, 0.4f)), 1_100))
        assertTrue(up.events.isEmpty())
    }

    @Test
    fun rotationChangeDropsCurrentGestureAndAllowsFreshDown() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_000, 0))
        val changed = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.4f, 0.4f)), 1_050, 1),
        )
        assertEquals(ControlGestureRecognizer.Error.ORIENTATION_CHANGED, changed.error)
        assertTrue(changed.events.isEmpty())

        val fresh = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_100, 1),
        )
        assertTrue(fresh.events.isEmpty())
        assertTrue(
            recognizer.onFrame(
                frame(ControlGestureRecognizer.Action.UP, listOf(point(0, 0.2f, 0.2f)), 1_150, 1),
            ).events.isNotEmpty(),
        )
    }

    @Test
    fun cancelReleasesActiveLeftButton() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_000))
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.4f, 0.4f)), 1_050))
        val cancel = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.CANCEL, emptyList(), 1_100),
        )
        assertEquals(ControlGestureRecognizer.Action.CANCEL, cancel.events.single().action)
        assertEquals(ControlGestureRecognizer.Button.LEFT, cancel.events.single().button)
        assertTrue(recognizer.onFrame(frame(ControlGestureRecognizer.Action.UP, emptyList(), 1_200)).events.isEmpty())
    }

    @Test
    fun rotationChangeDuringActiveDragEmitsDragCancelBeforeReset() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_000, 0))
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.4f, 0.4f)), 1_050, 0))
        val changed = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.5f, 0.5f)), 1_100, 1),
        )
        assertEquals(ControlGestureRecognizer.Error.ORIENTATION_CHANGED, changed.error)
        val cancel = changed.events.single()
        assertEquals(ControlGestureRecognizer.Kind.DRAG, cancel.kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, cancel.action)
        assertEquals(ControlGestureRecognizer.Button.LEFT, cancel.button)
        assertTrue("reset 后不再残留活动拖动", recognizer.onTick(2_000).events.isEmpty())
    }

    @Test
    fun thirdPointerDuringActiveDragEmitsCancelInsteadOfSilentDrop() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.2f, 0.2f)), 1_000))
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.4f, 0.4f)), 1_050))
        val tooMany = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.POINTER_DOWN,
                listOf(point(0, 0.4f, 0.4f), point(1, 0.6f, 0.4f), point(2, 0.7f, 0.4f)),
                1_100,
            ),
        )
        assertEquals(ControlGestureRecognizer.Error.TOO_MANY_POINTERS, tooMany.error)
        val cancel = tooMany.events.single()
        assertEquals(ControlGestureRecognizer.Kind.DRAG, cancel.kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, cancel.action)
    }

    @Test
    fun moreThanTwoPointersIsRejectedWithoutEvents() {
        val down = recognizer.onFrame(
            frame(
                ControlGestureRecognizer.Action.DOWN,
                listOf(point(0, 0.2f, 0.2f), point(1, 0.3f, 0.3f), point(2, 0.4f, 0.4f)),
                1_000,
            ),
        )
        assertEquals(ControlGestureRecognizer.Error.TOO_MANY_POINTERS, down.error)
        assertTrue(down.events.isEmpty())
    }

    @Test
    fun tinyJitterStillCountsAsTap() {
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.DOWN, listOf(point(0, 0.5f, 0.5f)), 1_000))
        recognizer.onFrame(frame(ControlGestureRecognizer.Action.MOVE, listOf(point(0, 0.505f, 0.505f)), 1_050))
        val up = recognizer.onFrame(
            frame(ControlGestureRecognizer.Action.UP, listOf(point(0, 0.505f, 0.505f)), 1_100),
        )
        assertEquals(2, up.events.size)
        assertEquals(ControlGestureRecognizer.Kind.TAP, up.events[0].kind)
    }
}
