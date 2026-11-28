package io.github.wangnan05563.airmirror.pc

import java.awt.GraphicsEnvironment
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume
import org.junit.Test

class PcControlAuthorizationPolicyTest {

    private val request = PcControlRequest(
        requestId = "req-0123456789abcdef",
        requesterName = "王工的 Pixel",
        source = "192.168.1.23 · 手机",
    )

    @Test
    fun `gate checks plaintext guest switch and busy in fixed order`() {
        assertEquals(
            PcControlGate.INSECURE_SESSION,
            PcControlAuthorizationPolicy.gate(false, secure = false, guest = true, hasActiveControl = true),
        )
        assertEquals(
            PcControlGate.GUEST_FORBIDDEN,
            PcControlAuthorizationPolicy.gate(true, secure = true, guest = true, hasActiveControl = true),
        )
        assertEquals(
            PcControlGate.SWITCH_OFF,
            PcControlAuthorizationPolicy.gate(false, secure = true, guest = false, hasActiveControl = false),
        )
        assertEquals(
            PcControlGate.CONTROL_BUSY,
            PcControlAuthorizationPolicy.gate(true, secure = true, guest = false, hasActiveControl = true),
        )
        assertEquals(
            PcControlGate.PROMPT,
            PcControlAuthorizationPolicy.gate(true, secure = true, guest = false, hasActiveControl = false),
        )
    }

    @Test
    fun `only prompt gate can create dialog`() {
        assertTrue(PcControlAuthorizationPolicy.canShowPrompt(PcControlGate.PROMPT))
        listOf(
            PcControlGate.SWITCH_OFF,
            PcControlGate.INSECURE_SESSION,
            PcControlGate.GUEST_FORBIDDEN,
            PcControlGate.CONTROL_BUSY,
        ).forEach { gate ->
            assertFalse(PcControlAuthorizationPolicy.canShowPrompt(gate))
            assertTrue(PcControlAuthorizationPolicy.blockedMessage(gate).isNotEmpty())
        }
    }

    @Test
    fun `countdown reaches zero after thirty ticks`() {
        val countdown = PcControlCountdown(30)
        repeat(30) { assertEquals(30 - it - 1, countdown.tick()) }
        assertTrue(countdown.expired())
        assertEquals(0, countdown.tick())
    }

    @Test
    fun `copy shows requester source scope and countdown`() {
        assertEquals("「王工的 Pixel」请求控制这台电脑", PcControlCopy.headline(request))
        assertEquals("来源：192.168.1.23 · 手机", PcControlCopy.source(request))
        assertEquals("可执行：点击、拖拽、返回键", PcControlCopy.scope(request))
        assertEquals("30 秒后自动拒绝", PcControlCopy.countdown(30))
        assertEquals("允许控制", PcControlCopy.allow())
        assertEquals("拒绝", PcControlCopy.deny())
    }

    @Test
    fun `dialog defaults to deny and allow returns allow`() {
        Assume.assumeFalse("无桌面环境跳过 Swing 弹窗构造", GraphicsEnvironment.isHeadless())
        val denyDialog = onEdt { PcControlAuthorizationDialog(null, request) }
        assertEquals("拒绝", denyDialog.denyButton.text)
        assertEquals(30, denyDialog.remainingSeconds())
        assertTrue(denyDialog.rootPane.defaultButton === denyDialog.denyButton)
        onEdt { denyDialog.denyButton.doClick() }
        assertEquals(PcControlDecision.DENY, denyDialog.decision)

        val allowDialog = onEdt { PcControlAuthorizationDialog(null, request) }
        onEdt { allowDialog.allowButton.doClick() }
        assertEquals(PcControlDecision.ALLOW, allowDialog.decision)
    }

    private fun <T> onEdt(block: () -> T): T {
        var result: T? = null
        var error: Throwable? = null
        SwingUtilities.invokeAndWait {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            }
        }
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
