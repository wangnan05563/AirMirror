package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.ControlCooldown
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T08579：A2P 被控路由的状态迁移、拒绝原因与注入门禁。 */
class PcControlRouterTest {

    private var now = 1_000_000L

    private fun cooldownRouter(): PcControlRouter =
        PcControlRouter(cooldown = ControlCooldown(clock = { now }))

    private fun request(
        requestId: String = "req-0123456789abcdef",
        nonce: String = "nonce-0123456789ab",
    ) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_REQUEST,
        direction = ControlPacketCodec.Direction.A2P,
        role = ControlPacketCodec.Role.CONTROLLER,
        from = "平板",
        sid = "sid-0123456789abcdef",
        requestId = requestId,
        nonce = nonce,
        controllerType = ControlPacketCodec.ControllerType.TABLET,
    )

    private fun input(requestId: String) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_INPUT,
        direction = ControlPacketCodec.Direction.A2P,
        requestId = requestId,
        seq = 1,
        kind = ControlPacketCodec.InputKind.TAP,
        action = ControlPacketCodec.InputAction.DOWN,
        x = 0.5,
        y = 0.5,
        btn = "left",
    )

    private fun p2aRequest(
        requestId: String = "req-9999999999999999",
        nonce: String = "nonce-999999999999",
    ) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_REQUEST,
        direction = ControlPacketCodec.Direction.P2A,
        role = ControlPacketCodec.Role.CONTROLLER,
        from = "PC",
        sid = "sid-9999999999999999",
        requestId = requestId,
        nonce = nonce,
        controllerType = ControlPacketCodec.ControllerType.DESKTOP,
    )

    private fun p2aInput(requestId: String) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_INPUT,
        direction = ControlPacketCodec.Direction.P2A,
        requestId = requestId,
        seq = 1,
        kind = ControlPacketCodec.InputKind.TAP,
        action = ControlPacketCodec.InputAction.DOWN,
        x = 0.5,
        y = 0.5,
        btn = "left",
    )

    private fun stop(requestId: String) = ControlPacketCodec.Packet(
        op = ControlPacketCodec.OP_STOP,
        direction = ControlPacketCodec.Direction.A2P,
        requestId = requestId,
        reason = "user",
    )

    @Test
    fun `request prompts and allow activates injection`() {
        val router = PcControlRouter()
        val decision = router.onRequest(request(), secure = true)
        assertTrue(decision is PcControlRouter.Decision.Prompt)
        val prompt = decision as PcControlRouter.Decision.Prompt
        assertEquals("平板", prompt.requesterName)

        // REQUESTED 阶段只占用会话，不允许注入
        assertFalse(router.acceptInput(input(prompt.requestId)))
        assertTrue(router.hasActiveControl())

        val completed = router.complete(prompt.requestId, prompt.nonce, allow = true)
        assertTrue(completed.activated)
        assertEquals(true, completed.reply.allow)
        assertEquals("ok", completed.reply.reason)
        assertTrue(router.acceptInput(input(prompt.requestId)))
    }

    @Test
    fun `insecure session is rejected before prompt`() {
        val router = PcControlRouter()
        val decision = router.onRequest(request(), secure = false)
        assertTrue(decision is PcControlRouter.Decision.Rejected)
        assertEquals(
            "insecure_session",
            (decision as PcControlRouter.Decision.Rejected).reply.reason,
        )
        assertFalse(router.hasActiveControl())
    }

    @Test
    fun `second request reports busy without overwriting the first`() {
        val router = PcControlRouter()
        val first = router.onRequest(request(), secure = true) as PcControlRouter.Decision.Prompt
        val second = router.onRequest(
            request("req-ffffffffffffffff", "nonce-ffffffffffff"),
            secure = true,
        )
        assertTrue(second is PcControlRouter.Decision.Rejected)
        assertEquals("control_busy", (second as PcControlRouter.Decision.Rejected).reply.reason)
        // 第一个请求仍可继续授权
        assertTrue(router.complete(first.requestId, first.nonce, allow = true).activated)
    }

    @Test
    fun `p2a request during active a2p reports direction conflict without disturbing first`() {
        val router = PcControlRouter()
        val first = router.onRequest(request(), secure = true) as PcControlRouter.Decision.Prompt
        router.complete(first.requestId, first.nonce, allow = true)

        val conflict = router.onRequest(p2aRequest(), secure = true)
        assertTrue(conflict is PcControlRouter.Decision.Rejected)
        assertEquals("control_direction_conflict", (conflict as PcControlRouter.Decision.Rejected).reply.reason)
        assertEquals(ControlPacketCodec.Direction.P2A, conflict.reply.direction)
        // 原 A2P 控制器仍可注入，P2A 输入不能借道注入。
        assertTrue(router.acceptInput(input(first.requestId)))
        assertFalse(router.acceptInput(p2aInput(first.requestId)))
        assertTrue(router.hasActiveControl())
    }

    @Test
    fun `p2a request when idle stays unsupported bad payload`() {
        val router = PcControlRouter()
        val decision = router.onRequest(p2aRequest(), secure = true)
        assertTrue(decision is PcControlRouter.Decision.Rejected)
        assertEquals("bad_payload", (decision as PcControlRouter.Decision.Rejected).reply.reason)
        assertFalse(router.hasActiveControl())
    }

    @Test
    fun `deny clears control and later input stays blocked`() {
        val router = PcControlRouter()
        val prompt = router.onRequest(request(), secure = true) as PcControlRouter.Decision.Prompt
        val completed = router.complete(prompt.requestId, prompt.nonce, allow = false)
        assertFalse(completed.activated)
        assertEquals("denied", completed.reply.reason)
        assertFalse(router.hasActiveControl())
        assertFalse(router.acceptInput(input(prompt.requestId)))
    }

    @Test
    fun `stop releases and blocks further input`() {
        val router = PcControlRouter()
        val prompt = router.onRequest(request(), secure = true) as PcControlRouter.Decision.Prompt
        router.complete(prompt.requestId, prompt.nonce, allow = true)

        assertEquals(prompt.requestId, router.onStop(stop(prompt.requestId)))
        assertFalse(router.acceptInput(input(prompt.requestId)))
        assertFalse(router.hasActiveControl())
    }

    @Test
    fun `replayed request id is stale`() {
        val router = PcControlRouter()
        val prompt = router.onRequest(request(), secure = true) as PcControlRouter.Decision.Prompt
        router.complete(prompt.requestId, prompt.nonce, allow = false)

        val replay = router.onRequest(request(), secure = true)
        assertTrue(replay is PcControlRouter.Decision.Rejected)
        assertEquals("stale_request", (replay as PcControlRouter.Decision.Rejected).reply.reason)
    }

    @Test
    fun `deny starts cooldown and rejects a new request with retry seconds`() {
        now = 2_000_000L
        val router = cooldownRouter()
        val first = router.onRequest(
            request("req-1111111111111111", "nonce-111111111111"),
            secure = true,
        ) as PcControlRouter.Decision.Prompt
        router.complete(first.requestId, first.nonce, allow = false)
        assertEquals(60, router.cooldownRemainingSeconds())

        val second = router.onRequest(
            request("req-2222222222222222", "nonce-222222222222"),
            secure = true,
        )
        assertTrue(second is PcControlRouter.Decision.Rejected)
        assertEquals(
            "rate_limited:60",
            (second as PcControlRouter.Decision.Rejected).reply.reason,
        )

        now += 60_001
        val third = router.onRequest(
            request("req-3333333333333333", "nonce-333333333333"),
            secure = true,
        )
        assertTrue(third is PcControlRouter.Decision.Prompt)
    }

    @Test
    fun `third consecutive denial extends cooldown to ten minutes`() {
        now = 3_000_000L
        val router = cooldownRouter()
        repeat(3) { index ->
            val prompt = router.onRequest(
                request(
                    "req-${(index + 4).toString().repeat(16)}",
                    "nonce-${(index + 4).toString().repeat(12)}",
                ),
                secure = true,
            ) as PcControlRouter.Decision.Prompt
            router.complete(prompt.requestId, prompt.nonce, allow = false)
            if (index < 2) now += 60_001
        }
        assertEquals(600, router.cooldownRemainingSeconds())
    }

    @Test
    fun `allow clears prior denial cooldown`() {
        now = 4_000_000L
        val router = cooldownRouter()
        val first = router.onRequest(
            request("req-aaaaaaaaaaaaaaaa", "nonce-aaaaaaaaaaaa"),
            secure = true,
        ) as PcControlRouter.Decision.Prompt
        router.complete(first.requestId, first.nonce, allow = false)
        now += 60_001

        val second = router.onRequest(
            request("req-bbbbbbbbbbbbbbbb", "nonce-bbbbbbbbbbbb"),
            secure = true,
        ) as PcControlRouter.Decision.Prompt
        router.complete(second.requestId, second.nonce, allow = true)
        assertEquals(0, router.cooldownRemainingSeconds())
    }

    @Test
    fun `release stops the occupied session`() {
        val router = PcControlRouter()
        val prompt = router.onRequest(request(), secure = true) as PcControlRouter.Decision.Prompt
        router.complete(prompt.requestId, prompt.nonce, allow = true)

        assertEquals(prompt.requestId, router.release())
        assertFalse(router.hasActiveControl())
        assertFalse(router.acceptInput(input(prompt.requestId)))
    }

    @Test
    fun `reconnect can start a new request after release`() {
        val router = PcControlRouter()
        val first = router.onRequest(request(), secure = true) as PcControlRouter.Decision.Prompt
        router.complete(first.requestId, first.nonce, allow = true)
        router.release()

        // 断线重连后必须重新授权：新 requestId 可再次进入 Prompt，旧 ID 仍被拒绝。
        val second = router.onRequest(
            request("req-2222222222222222", "nonce-222222222222"),
            secure = true,
        )
        assertTrue(second is PcControlRouter.Decision.Prompt)
        val replay = router.onRequest(request(), secure = true)
        assertTrue(replay is PcControlRouter.Decision.Rejected)
        assertEquals("control_busy", (replay as PcControlRouter.Decision.Rejected).reply.reason)
    }
}
