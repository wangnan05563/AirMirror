package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class TerminalSessionTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class FakeTransport(private val failSend: Boolean = false) : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        var closed = false
        var closeCount = 0
        override fun send(bytes: ByteArray): Boolean {
            if (failSend) return false
            sent += bytes
            return true
        }
        override fun close() {
            closed = true
            closeCount++
        }
    }

    private fun allowPacket(requestId: String, allow: Boolean = true, reason: String = "ok"): ByteArray =
        ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = requestId,
            nonce = "nonce-0123456789ab",
            allow = allow,
            reason = reason,
        ).encode()

    private fun requestIdOf(transport: FakeTransport, index: Int = 0): String {
        val packet = ControlPacketCodec.decode(transport.sent[index])!!
        assertEquals(ControlPacketCodec.OP_REQUEST, packet.op)
        return packet.requestId
    }

    private fun TerminalPoolModel.addSix() {
        for (i in 1..6) {
            val result = add(
                TerminalDescriptor(
                    deviceId = "dev-$i",
                    name = "终端$i",
                    host = "192.168.1.$i",
                    port = 4000 + i,
                    androidVersion = "Android ${10 + i}",
                    source = TerminalSource.PAIRED,
                ),
            )
            assertTrue(result is AddTerminalResult.Added)
        }
    }

    @Test
    fun `preconditions list all five missing items in stable order`() {
        val none = TerminalPreconditions(
            apiLevel = 23,
            mediaProjectionReady = false,
            accessibilityServiceReady = false,
            foregroundServiceReady = false,
            secureSessionReady = false,
        )
        assertEquals(
            listOf("API 24+（当前 API 23）", "MediaProjection", "AccessibilityService", "前台服务", "安全会话"),
            none.missing,
        )
        assertFalse(none.ok)
        assertTrue(TerminalPreconditions.ALL_READY.ok)
        assertTrue(TerminalPreconditions.ALL_READY.missing.isEmpty())
        assertEquals(
            listOf("AccessibilityService"),
            TerminalPreconditions.ALL_READY.copy(accessibilityServiceReady = false).missing,
        )
    }

    @Test
    fun `session gates input until its own request arrives - per device authorization`() {
        val transport = FakeTransport()
        var seq = 0
        val session = P2ATerminalSession(
            deviceId = "dev-a",
            transport = transport,
            from = "PC-01",
            sid = "pc-sid",
            newRequestId = { "req-${++seq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowNs = { 0L },
            nowMs = { 1_000L },
        )

        // 未连接：输入一律拒绝且不发包
        assertFalse(session.tap(0.5, 0.5))
        assertTrue(transport.sent.isEmpty())

        assertEquals(SessionConnectResult.Connected, session.connect(TerminalPreconditions.ALL_READY))
        assertEquals(TerminalSessionState.READ_ONLY, session.state)
        assertFalse(session.tap(0.5, 0.5))
        assertTrue(transport.sent.isEmpty())

        assertTrue(session.requestControl())
        assertEquals(TerminalSessionState.REQUESTING, session.state)
        assertEquals(1, transport.sent.size)
        val requestId = requestIdOf(transport, 0)
        assertEquals(ControlPacketCodec.Direction.P2A, ControlPacketCodec.decode(transport.sent[0])!!.direction)
        assertEquals(ControlPacketCodec.ControllerType.DESKTOP, ControlPacketCodec.decode(transport.sent[0])!!.controllerType)

        // 其他 requestId 的 allow 一律不消费，不会把本设备拉进 ACTIVE
        val foreign = allowPacket("req-foreign-0123456789abc")
        assertFalse(session.handleControlPayload(foreign))
        assertEquals(TerminalSessionState.REQUESTING, session.state)
        assertEquals(1, transport.sent.size)

        // 本设备授权通过后才可输入
        assertTrue(session.handleControlPayload(allowPacket(requestId)))
        assertEquals(TerminalSessionState.ACTIVE, session.state)
        assertTrue(session.tap(0.25, 0.75))
        assertEquals(3, transport.sent.size)
        val down = ControlPacketCodec.decode(transport.sent[1])!!
        val up = ControlPacketCodec.decode(transport.sent[2])!!
        assertEquals(ControlPacketCodec.OP_INPUT, down.op)
        assertEquals(ControlPacketCodec.InputKind.TAP, down.kind)
        assertEquals(ControlPacketCodec.InputAction.DOWN, down.action)
        assertEquals(ControlPacketCodec.InputAction.UP, up.action)
        assertEquals(0.25, down.x!!, 0.0001)
        assertEquals(0.75, up.y!!, 0.0001)

        // 其他手势：长按 2 包、滚动 1 包、全局键 1 包
        assertTrue(session.longPress(0.4, 0.6))
        assertEquals(5, transport.sent.size)
        assertTrue(session.scroll(120))
        assertEquals(6, transport.sent.size)
        assertTrue(session.global(ControlPacketCodec.InputAction.HOME))
        assertEquals(7, transport.sent.size)
        assertFalse("releaseAll 无悬挂手势", session.releaseAll())
    }

    @Test
    fun `denied timeout stop and reconnect each return to read only with fresh request`() {
        val transport = FakeTransport()
        var seq = 0
        var nowMs = 1_000L
        val session = P2ATerminalSession(
            deviceId = "dev-b",
            transport = transport,
            newRequestId = { "req-${++seq}-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { nowMs },
        )
        assertTrue(session.connect(TerminalPreconditions.ALL_READY) is SessionConnectResult.Connected)

        // 被拒绝 → 回只读，不可输入
        assertTrue(session.requestControl())
        val rid1 = requestIdOf(transport, transport.sent.lastIndex)
        assertTrue(session.handleControlPayload(allowPacket(rid1, allow = false, reason = "user denied")))
        assertEquals(TerminalSessionState.READ_ONLY, session.state)
        assertFalse(session.tap(0.1, 0.1))

        // 超时 → 回只读，迟到 allow 不能拉起
        assertTrue(session.requestControl())
        val rid2 = requestIdOf(transport, transport.sent.lastIndex)
        assertNotEquals(rid1, rid2)
        nowMs += 35_000L + 1L
        assertTrue(session.checkTimeout(nowMs))
        assertEquals(TerminalSessionState.READ_ONLY, session.state)
        // 迟到的 allow 会被消费（返回 true）但绝不把状态拉回 ACTIVE
        assertTrue(session.handleControlPayload(allowPacket(rid2)))
        assertEquals(TerminalSessionState.READ_ONLY, session.state)
        assertFalse(session.tap(0.1, 0.1))

        // 重新请求 → 新 requestId → 授权 → ACTIVE → stop 回只读并发送 OP_STOP
        assertTrue(session.requestControl())
        val rid3 = requestIdOf(transport, transport.sent.lastIndex)
        assertNotEquals(rid2, rid3)
        assertTrue(session.handleControlPayload(allowPacket(rid3)))
        assertEquals(TerminalSessionState.ACTIVE, session.state)
        assertTrue(session.stop("user"))
        val stopPacket = ControlPacketCodec.decode(transport.sent.last())!!
        assertEquals(ControlPacketCodec.OP_STOP, stopPacket.op)
        assertEquals(rid3, stopPacket.requestId)
        assertEquals(TerminalSessionState.READ_ONLY, session.state)
        assertFalse("重复 stop 不再发包", session.stop("user"))

        // 再次授权后对端断开 → OFFLINE；重连回到只读，不自动恢复授权
        assertTrue(session.requestControl())
        val rid4 = requestIdOf(transport, transport.sent.lastIndex)
        assertTrue(session.handleControlPayload(allowPacket(rid4)))
        assertEquals(TerminalSessionState.ACTIVE, session.state)
        val sentBeforeDisconnect = transport.sent.size
        assertTrue(session.onPeerDisconnected("socket_lost"))
        assertEquals(TerminalSessionState.OFFLINE, session.state)
        assertFalse(session.tap(0.2, 0.2))
        assertEquals("对端断开不再发包", sentBeforeDisconnect, transport.sent.size)

        assertEquals(SessionConnectResult.Connected, session.connect(TerminalPreconditions.ALL_READY))
        assertEquals(TerminalSessionState.READ_ONLY, session.state)
        assertNull(session.controllerState)
        assertTrue(session.requestControl())
        val rid5 = requestIdOf(transport, transport.sent.lastIndex)
        assertNotEquals(rid4, rid5)
        assertEquals(TerminalSessionState.REQUESTING, session.state)
    }

    @Test
    fun `failed send rejects request and returns to read only without throwing`() {
        val transport = FakeTransport(failSend = true)
        val session = P2ATerminalSession(
            deviceId = "dev-c",
            transport = transport,
            newRequestId = { "req-0123456789abcdef" },
            newNonce = { "nonce-0123456789ab" },
        )
        assertEquals(SessionConnectResult.Connected, session.connect(TerminalPreconditions.ALL_READY))
        assertFalse(session.requestControl())
        assertEquals(TerminalSessionState.READ_ONLY, session.state)
        assertTrue(transport.sent.isEmpty())
    }

    @Test
    fun `missing precondition marks session offline and returns the missing items`() {
        val transport = FakeTransport()
        val session = P2ATerminalSession("dev-d", transport)
        val bad = TerminalPreconditions.ALL_READY.copy(foregroundServiceReady = false)
        val result = session.connect(bad)
        assertTrue(result is SessionConnectResult.Rejected)
        assertEquals(listOf("前台服务"), (result as SessionConnectResult.Rejected).missing)
        assertEquals(TerminalSessionState.OFFLINE, session.state)
        assertTrue(transport.sent.isEmpty())
        assertFalse(session.requestControl())
    }

    @Test
    fun `six independent sessions - one or two failures do not affect the rest - AC-01`() {
        val prefs = File(tmp.root, "terminals.json").toPath()
        val pool = TerminalPoolModel(prefsFile = prefs, nowMs = { 1_000L })
        pool.addSix()
        val transports = HashMap<String, FakeTransport>()

        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { entry ->
                if (entry.deviceId == "dev-5") throw IllegalStateException("socket refused")
                FakeTransport().also { transports[entry.deviceId] = it }
            },
            preconditionsProvider = { entry ->
                if (entry.deviceId == "dev-3") {
                    TerminalPreconditions.ALL_READY.copy(accessibilityServiceReady = false)
                } else {
                    TerminalPreconditions.ALL_READY
                }
            },
            newNonce = { "nonce-0123456789ab" },
            nowNs = { 0L },
            nowMs = { 1_000L },
        )

        val results = manager.connectAll()
        assertEquals(6, results.size)
        assertEquals(SessionConnectResult.Connected, results["dev-1"])
        assertEquals(SessionConnectResult.Connected, results["dev-2"])
        assertEquals(SessionConnectResult.Connected, results["dev-4"])
        assertEquals(SessionConnectResult.Connected, results["dev-6"])
        assertTrue(results["dev-3"] is SessionConnectResult.Rejected)
        assertEquals(listOf("AccessibilityService"), (results["dev-3"] as SessionConnectResult.Rejected).missing)
        assertTrue(results["dev-5"] is SessionConnectResult.Rejected)

        // 6 台仍在池中，4 台只读，2 台离线；失败不扩散
        assertEquals(6, pool.size())
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-1")?.sessionState)
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-2")?.sessionState)
        assertEquals(TerminalSessionState.OFFLINE, pool.get("dev-3")?.sessionState)
        assertTrue(pool.get("dev-3")?.lastMessage?.contains("AccessibilityService") == true)
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-4")?.sessionState)
        assertEquals(TerminalSessionState.OFFLINE, pool.get("dev-5")?.sessionState)
        assertTrue(pool.get("dev-5")?.lastMessage?.contains("socket refused") == true)
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-6")?.sessionState)

        val s1 = manager.session("dev-1")
        val s2 = manager.session("dev-2")
        val s4 = manager.session("dev-4")
        assertNotNull(s1)
        assertNotNull(s2)
        assertNotNull(s4)
        assertNotSame(s1, s2)
        assertNotSame(s1, s4)
        assertNull(manager.session("dev-5"))

        // 逐台授权：A 的授权不能给 B 使用
        assertTrue(manager.requestControl("dev-1"))
        assertTrue(manager.requestControl("dev-4"))
        val rid1 = requestIdOf(transports["dev-1"]!!)
        val rid4 = requestIdOf(transports["dev-4"]!!)
        assertNotEquals(rid1, rid4)
        assertEquals(TerminalSessionState.REQUESTING, pool.get("dev-1")?.sessionState)
        assertEquals(TerminalSessionState.REQUESTING, pool.get("dev-4")?.sessionState)

        assertFalse("A 的 result 不能授权 B", manager.handleControlPayload("dev-4", allowPacket(rid1)))
        assertEquals(TerminalSessionState.REQUESTING, pool.get("dev-4")?.sessionState)

        assertTrue(manager.handleControlPayload("dev-1", allowPacket(rid1)))
        assertEquals(TerminalSessionState.ACTIVE, pool.get("dev-1")?.sessionState)
        assertEquals(TerminalSessionState.REQUESTING, pool.get("dev-4")?.sessionState)
        assertTrue(manager.handleControlPayload("dev-4", allowPacket(rid4)))
        assertEquals(TerminalSessionState.ACTIVE, pool.get("dev-4")?.sessionState)

        // 输入各自走自己的 transport，互不串台
        val before1 = transports["dev-1"]!!.sent.size
        val before4 = transports["dev-4"]!!.sent.size
        assertTrue(s1!!.tap(0.1, 0.2))
        assertTrue(s4!!.tap(0.3, 0.4))
        assertEquals(before1 + 2, transports["dev-1"]!!.sent.size)
        assertEquals(before4 + 2, transports["dev-4"]!!.sent.size)

        // 对端断开只影响该终端
        assertTrue(manager.onPeerDisconnected("dev-1", "socket_lost"))
        assertEquals(TerminalSessionState.OFFLINE, pool.get("dev-1")?.sessionState)
        assertEquals(TerminalSessionState.ACTIVE, pool.get("dev-4")?.sessionState)
        assertTrue(manager.session("dev-4")!!.tap(0.5, 0.5))
        assertFalse(s1!!.tap(0.5, 0.5))

        manager.closeAll()
        assertTrue(transports["dev-1"]!!.closed)
        assertTrue(transports["dev-4"]!!.closed)
    }

    @Test
    fun `pool and session states stay aligned through connect and authorization transitions`() {
        val prefs = File(tmp.root, "terminals.json").toPath()
        val pool = TerminalPoolModel(prefsFile = prefs, nowMs = { 1_000L })
        pool.addSix()
        val transport = FakeTransport()
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { transport },
            newNonce = { "nonce-0123456789ab" },
            nowMs = { 1_000L },
        )
        assertEquals(SessionConnectResult.Connected, manager.connect("dev-1"))
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-1")?.sessionState)
        // 幂等重连不新建会话
        val session = manager.session("dev-1")
        assertEquals(SessionConnectResult.Connected, manager.connect("dev-1"))
        assertTrue(session === manager.session("dev-1"))

        assertTrue(manager.requestControl("dev-1"))
        assertEquals(TerminalSessionState.REQUESTING, pool.get("dev-1")?.sessionState)
        val rid = requestIdOf(transport)
        assertTrue(manager.handleControlPayload("dev-1", allowPacket(rid)))
        assertEquals(TerminalSessionState.ACTIVE, pool.get("dev-1")?.sessionState)

        // 停止后池状态回只读
        assertTrue(session!!.stop("user"))
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-1")?.sessionState)

        // 未知终端
        val missing = manager.connect("nope")
        assertTrue(missing is SessionConnectResult.Rejected)
        assertEquals(listOf("终端不存在：nope"), (missing as SessionConnectResult.Rejected).missing)
    }
}