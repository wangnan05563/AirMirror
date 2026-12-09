package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Rectangle

class PcInputInjectorTest {

    private class FakeBackend : PcInputInjector.Backend {
        val calls = mutableListOf<String>()
        var failPress = false
        var failText = false
        var failClipboard = false

        override fun move(x: Int, y: Int) {
            calls += "move:$x,$y"
        }

        override fun press(button: PcInputInjector.Button) {
            calls += "press:${button.name}"
            if (failPress) throw IllegalStateException("robot unavailable")
        }

        override fun release(button: PcInputInjector.Button) {
            calls += "release:${button.name}"
        }

        override fun wheel(notches: Int) {
            calls += "wheel:$notches"
        }

        override fun typeText(text: String, allowClipboardFallback: Boolean): String {
            calls += "typeText:${text.length}"
            return if (failText) ControlErrorCode.INJECTION_FAILED.wire else ""
        }

        override fun setClipboard(text: String): String {
            calls += "setClipboard:${text.length}"
            return if (failClipboard) ControlErrorCode.INJECTION_FAILED.wire else ""
        }
    }

    private fun id(n: Int): String = "req-${n.toString().padStart(16, '0')}"
    private fun nonce(n: Int): String = "nonce-${n.toString().padStart(16, '0')}"

    private fun granted(): Triple<ControlSessionStateMachine, String, FakeBackend> {
        val machine = ControlSessionStateMachine()
        val request = id(1)
        assertTrue(machine.request(ControlPacketCodec.Direction.A2P, request, nonce(1)).ok)
        assertTrue(machine.grant(request).ok)
        return Triple(machine, request, FakeBackend())
    }

    @Test
    fun normalizedCoordinatesMapToPrimaryScreenEdges() {
        val injector = PcInputInjector(
            session = ControlSessionStateMachine(),
            backend = FakeBackend(),
            screenBounds = { Rectangle(100, 50, 1920, 1080) },
        )
        assertEquals(100 to 50, injector.toPixel(0.0, 0.0))
        assertEquals(2019 to 1129, injector.toPixel(1.0, 1.0))
        assertNull(injector.toPixel(-0.01, 0.5))
        assertNull(injector.toPixel(0.5, 1.01))
    }

    @Test
    fun idleSessionProducesZeroBackendCalls() {
        val backend = FakeBackend()
        val injector = PcInputInjector(ControlSessionStateMachine(), backend)
        assertEquals(
            PcInputInjector.Result.NOT_AUTHORIZED,
            injector.mouseMove(ControlPacketCodec.Direction.A2P, id(1), 10, 20),
        )
        assertTrue(backend.calls.isEmpty())
    }

    @Test
    fun grantedSessionAcceptsAllMvpInputs() {
        val (machine, request, backend) = granted()
        val injector = PcInputInjector(machine, backend)
        assertEquals(PcInputInjector.Result.OK, injector.mouseMove(ControlPacketCodec.Direction.A2P, request, 100, 200))
        assertEquals(PcInputInjector.Result.OK, injector.mousePress(ControlPacketCodec.Direction.A2P, request, PcInputInjector.Button.LEFT))
        assertEquals(PcInputInjector.Result.OK, injector.mouseRelease(ControlPacketCodec.Direction.A2P, request, PcInputInjector.Button.LEFT))
        assertEquals(PcInputInjector.Result.OK, injector.mousePress(ControlPacketCodec.Direction.A2P, request, PcInputInjector.Button.RIGHT))
        assertEquals(PcInputInjector.Result.OK, injector.mouseWheel(ControlPacketCodec.Direction.A2P, request, 2))
        assertEquals(
            listOf("move:100,200", "press:LEFT", "release:LEFT", "press:RIGHT", "wheel:2"),
            backend.calls,
        )
    }

    @Test
    fun wrongDirectionOrRequestIdIsRejected() {
        val (machine, request, backend) = granted()
        val injector = PcInputInjector(machine, backend)
        assertEquals(
            PcInputInjector.Result.NOT_AUTHORIZED,
            injector.mouseMove(ControlPacketCodec.Direction.P2A, request, 1, 1),
        )
        assertEquals(
            PcInputInjector.Result.NOT_AUTHORIZED,
            injector.mouseMove(ControlPacketCodec.Direction.A2P, id(2), 1, 1),
        )
        assertTrue(backend.calls.isEmpty())
    }

    @Test
    fun stopReleasesBothButtonsAndBlocksFurtherInput() {
        val (machine, request, backend) = granted()
        assertTrue(machine.activate(request).ok)
        val injector = PcInputInjector(machine, backend)
        assertEquals(PcInputInjector.Result.OK, injector.mousePress(ControlPacketCodec.Direction.A2P, request, PcInputInjector.Button.LEFT))

        assertTrue(injector.stop(request))
        assertEquals(ControlSessionStateMachine.State.STOPPED, machine.snapshot().state)
        assertEquals(
            PcInputInjector.Result.NOT_AUTHORIZED,
            injector.mouseMove(ControlPacketCodec.Direction.A2P, request, 1, 1),
        )
        assertEquals(listOf("press:LEFT", "release:LEFT", "release:RIGHT"), backend.calls)
    }

    @Test
    fun lockedDesktopNeverTouchesBackend() {
        val (machine, request, backend) = granted()
        var unavailable = 0
        val injector = PcInputInjector(
            session = machine,
            backend = backend,
            desktopAvailable = { false },
            onDesktopUnavailable = { unavailable++ },
        )
        assertEquals(
            PcInputInjector.Result.DESKTOP_UNAVAILABLE,
            injector.mouseMove(ControlPacketCodec.Direction.A2P, request, 1, 1),
        )
        assertEquals(1, unavailable)
        assertTrue(backend.calls.isEmpty())
    }

    @Test
    fun backendFailureReleasesAllAndReportsInjectionFailed() {
        val (machine, request, backend) = granted()
        backend.failPress = true
        val injector = PcInputInjector(machine, backend)
        assertEquals(
            PcInputInjector.Result.INJECTION_FAILED,
            injector.mousePress(ControlPacketCodec.Direction.A2P, request, PcInputInjector.Button.LEFT),
        )
        assertEquals(listOf("press:LEFT", "release:LEFT", "release:RIGHT"), backend.calls)
    }

    @Test
    fun releaseAllIsIdempotentAndReleasesBothButtons() {
        val backend = FakeBackend()
        val injector = PcInputInjector(ControlSessionStateMachine(), backend)
        injector.releaseAll()
        injector.releaseAll()
        assertEquals(
            listOf(
                "release:LEFT", "release:RIGHT",
                "release:LEFT", "release:RIGHT",
            ),
            backend.calls,
        )
    }

    @Test
    fun wheelMagnitudeIsBounded() {
        val (machine, request, _) = granted()
        val injector = PcInputInjector(machine, FakeBackend())
        assertEquals(
            PcInputInjector.Result.BAD_EVENT,
            injector.mouseWheel(ControlPacketCodec.Direction.A2P, request, 11),
        )
        assertEquals(
            PcInputInjector.Result.OK,
            injector.mouseWheel(ControlPacketCodec.Direction.A2P, request, -10),
        )
    }

    @Test
    fun mvpExposesOnlyLeftAndRightButtons() {
        assertEquals(2, PcInputInjector.Button.values().size)
        assertFalse(PcInputInjector.Button.values().any { it.name == "MIDDLE" })
    }

    /** FR-17：文本/剪贴板注入不经过控制状态机——控制没授权也不该由这里拦，授权归独立开关。 */
    @Test
    fun textAndClipboardDoNotDependOnControlSessionState() {
        val backend = FakeBackend()
        val injector = PcInputInjector(ControlSessionStateMachine(), backend)
        assertEquals("", injector.typeText("hi", allowClipboardFallback = false))
        assertEquals("", injector.setClipboard("hi"))
        assertEquals(listOf("typeText:2", "setClipboard:2"), backend.calls)
    }

    @Test
    fun textInjectionFailureCollapsesToInjectionFailed() {
        val backend = FakeBackend().apply { failText = true }
        val injector = PcInputInjector(ControlSessionStateMachine(), backend)
        assertEquals(ControlErrorCode.INJECTION_FAILED.wire, injector.typeText("hi", allowClipboardFallback = false))
        assertEquals("", injector.setClipboard("hi"))
    }

    @Test
    fun backendExceptionNeverLeaksTextAndMapsToInjectionFailed() {
        val backend = object : PcInputInjector.Backend {
            override fun move(x: Int, y: Int) = Unit
            override fun press(button: PcInputInjector.Button) = Unit
            override fun release(button: PcInputInjector.Button) = Unit
            override fun wheel(notches: Int) = Unit
            override fun typeText(text: String, allowClipboardFallback: Boolean): String = error("robot unavailable: $text")
            override fun setClipboard(text: String): String = error("clipboard unavailable: $text")
        }
        val injector = PcInputInjector(ControlSessionStateMachine(), backend)
        assertEquals(ControlErrorCode.INJECTION_FAILED.wire, injector.typeText("SECRET", allowClipboardFallback = false))
        assertEquals(ControlErrorCode.INJECTION_FAILED.wire, injector.setClipboard("SECRET"))
    }
}
