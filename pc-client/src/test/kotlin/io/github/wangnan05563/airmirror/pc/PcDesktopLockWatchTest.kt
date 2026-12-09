package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine

class PcDesktopLockWatchTest {

    @Test
    fun `locked desktop releases once and does not auto resume`() {
        var available = true
        var releases = 0
        var locked = 0
        val watch = PcDesktopLockWatch(
            probe = { available },
            releaseAll = { releases++ },
            onLocked = { locked++ },
            periodMs = 500,
        )

        assertTrue(watch.poll())
        assertEquals(0, releases)

        available = false
        assertFalse(watch.poll())
        assertEquals("进入锁屏/UAC 必须立即释放", 1, releases)
        assertEquals(1, locked)
        assertFalse(watch.poll())
        assertEquals("持续锁屏不重复回调", 1, releases)

        available = true
        assertTrue("解锁只恢复探测，不自动恢复控制", watch.poll())
        assertEquals(1, releases)

        available = false
        assertFalse(watch.poll())
        assertEquals("下一次锁屏重新释放", 2, releases)
    }

    @Test
    fun `locked desktop stops injection and unlock requires new authorization`() {
        var available = true
        lateinit var watch: PcDesktopLockWatch
        val machine = ControlSessionStateMachine()
        val request = "req-00000000000001"
        assertTrue(machine.request(ControlPacketCodec.Direction.A2P, request, "nonce-000000000001").ok)
        assertTrue(machine.grant(request).ok)
        val backend = FakeBackend()
        val injector = PcInputInjector(
            session = machine,
            backend = backend,
            desktopAvailable = { watch.isInjectable() },
        )
        watch = PcDesktopLockWatch(
            probe = { available },
            releaseAll = { injector.releaseAll() },
        )

        assertEquals(
            PcInputInjector.Result.OK,
            injector.mousePress(ControlPacketCodec.Direction.A2P, request, PcInputInjector.Button.LEFT),
        )
        assertEquals(1, backend.pressedLeft)

        available = false
        assertFalse(watch.poll())
        assertEquals("锁屏/UAC 必须释放左键", 1, backend.releasedLeft)
        assertEquals("锁屏/UAC 必须释放右键", 1, backend.releasedRight)

        available = true
        assertTrue(watch.poll())
        assertFalse("解锁不自动恢复", watch.isInjectable())
        assertEquals(
            "解锁后旧授权仍必须返回 desktop_locked",
            PcInputInjector.Result.DESKTOP_UNAVAILABLE,
            injector.mouseMove(ControlPacketCodec.Direction.A2P, request, 10, 10),
        )
        assertEquals("0 注入", 0, backend.moves)

        watch.markAuthorized()
        assertEquals(
            PcInputInjector.Result.OK,
            injector.mouseMove(ControlPacketCodec.Direction.A2P, request, 10, 10),
        )
        assertEquals(1, backend.moves)
    }

    private class FakeBackend : PcInputInjector.Backend {
        var moves = 0
        var pressedLeft = 0
        var releasedLeft = 0
        var releasedRight = 0

        override fun move(x: Int, y: Int) {
            moves++
        }

        override fun press(button: PcInputInjector.Button) {
            if (button == PcInputInjector.Button.LEFT) pressedLeft++
        }

        override fun release(button: PcInputInjector.Button) {
            when (button) {
                PcInputInjector.Button.LEFT -> releasedLeft++
                PcInputInjector.Button.RIGHT -> releasedRight++
            }
        }

        override fun wheel(notches: Int) = Unit

        override fun typeText(text: String, allowClipboardFallback: Boolean): String = ""

        override fun setClipboard(text: String): String = ""
    }

    @Test
    fun `probe exception is treated as unavailable`() {
        var releases = 0
        val watch = PcDesktopLockWatch(
            probe = { error("user32 unavailable") },
            releaseAll = { releases++ },
        )
        assertFalse(watch.poll())
        assertEquals(1, releases)
    }

    @Test
    fun `period must stay within one second`() {
        val ok = PcDesktopLockWatch(periodMs = 500)
        assertEquals(500L, ok.periodMs)
        val tooSlow = runCatching { PcDesktopLockWatch(periodMs = 1500) }
        assertTrue(tooSlow.isFailure)
        ok.stop()
    }

    @Test
    fun `windows probe never throws`() {
        val value = runCatching { WindowsInteractiveDesktop.isAvailable() }
        assertTrue(value.isSuccess)
    }
}
