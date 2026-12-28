package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * 代码走查回归：H1（入站终端不可回拨）、H4（明文会话安全属性传递）、
 * M3（授权被拒落 AUTH_INVALID）、M8（同设备并发连接互斥）。
 */
class MultiTerminalReliabilityTest {

    private class FakeTransport : TerminalTransport {
        val sent = ArrayList<ByteArray>()
        var closed = false
        override fun send(bytes: ByteArray): Boolean {
            sent += bytes
            return true
        }
        override fun close() {
            closed = true
        }
    }

    @Test
    fun authRejectedMapsToAuthInvalidWithChineseReason() {
        val pool = TerminalPoolModel(prefsFile = null)
        pool.add(TerminalDescriptor(deviceId = "dev-auth", name = "Phone", host = "192.168.1.9", port = 41523))
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { throw AuthRejectedException("bad_code", "授权被拒：投屏码错误") },
        )
        val result = manager.connect("dev-auth")
        assertTrue(result is SessionConnectResult.Rejected)
        val missing = (result as SessionConnectResult.Rejected).missing
        assertEquals(listOf("授权被拒：投屏码错误"), missing)
        assertEquals(TerminalSessionState.AUTH_INVALID, pool.get("dev-auth")?.sessionState)
        assertEquals("授权被拒：投屏码错误", pool.get("dev-auth")?.lastMessage)
    }

    @Test
    fun inboundEntryIsNotDialedByGuard() {
        val pool = TerminalPoolModel(prefsFile = null)
        val added = pool.add(
            TerminalDescriptor(
                deviceId = "dev-in",
                name = "Phone Inbound",
                host = "192.168.1.20",
                port = 51234,
                source = TerminalSource.INBOUND,
            ),
        )
        assertTrue(added is AddTerminalResult.Added)
        val entry = (added as AddTerminalResult.Added).entry
        assertTrue("source=INBOUND must imply inboundOnly", entry.inboundOnly)

        val factoryCalls = AtomicInteger()
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = {
                factoryCalls.incrementAndGet()
                FakeTransport()
            },
            connectGuard = { e ->
                if (e.inboundOnly) "该终端由手机端发起连接，PC 无法反向回拨；请在手机端重新发起投屏或等待自动重连" else null
            },
        )
        val result = manager.connect("dev-in")
        assertTrue(result is SessionConnectResult.Rejected)
        assertTrue((result as SessionConnectResult.Rejected).missing.single().contains("无法反向回拨"))
        assertEquals("guard must reject before dialing a temporary peer port", 0, factoryCalls.get())
        // connectAll 同样快速失败，不空等 5s 连接超时
        val all = manager.connectAll()
        assertTrue(all["dev-in"] is SessionConnectResult.Rejected)
        assertEquals(0, factoryCalls.get())
    }

    @Test
    fun updateSecurityRestrictsPlaintextAndDemotesActiveSession() {
        val pool = TerminalPoolModel(prefsFile = null)
        pool.add(TerminalDescriptor(deviceId = "dev-sec", name = "Phone", host = "192.168.1.30", port = 41523))
        val transport = FakeTransport()
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = { transport },
            newRequestId = { "req-sec-0123456789abcdef" },
            newNonce = { "nonce-0123456789abcdef" },
        )
        assertEquals(SessionConnectResult.Connected, manager.connect("dev-sec"))
        assertTrue(manager.requestControl("dev-sec"))
        val allow = ControlPacketCodec.Packet(
            op = ControlPacketCodec.OP_RESULT,
            direction = ControlPacketCodec.Direction.P2A,
            requestId = "req-sec-0123456789abcdef",
            nonce = "nonce-0123456789abcdef",
            allow = true,
            reason = "ok",
        ).encode()
        assertTrue(manager.handleControlPayload("dev-sec", allow))
        assertEquals(TerminalSessionState.ACTIVE, pool.get("dev-sec")?.sessionState)

        // 握手结果变为明文受限：立刻回落 READ_ONLY 并拒绝控制
        assertTrue(pool.updateSecurity("dev-sec", TerminalSecurity(plaintext = true)))
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-sec")?.sessionState)
        assertTrue(pool.get("dev-sec")!!.security.restricted)
        assertFalse(pool.get("dev-sec")!!.controllable)
        // 相同属性重复写入是幂等的
        assertFalse(pool.updateSecurity("dev-sec", TerminalSecurity(plaintext = true)))
    }

    @Test
    fun concurrentConnectForSameDeviceCreatesSingleTransport() {
        val pool = TerminalPoolModel(prefsFile = null)
        pool.add(TerminalDescriptor(deviceId = "dev-race", name = "Phone", host = "192.168.1.40", port = 41523))
        val factoryCalls = AtomicInteger()
        val factoryEntered = CountDownLatch(1)
        val releaseFactory = CountDownLatch(1)
        val manager = TerminalSessionManager(
            pool = pool,
            transportFactory = {
                factoryCalls.incrementAndGet()
                factoryEntered.countDown()
                releaseFactory.await(3, TimeUnit.SECONDS)
                FakeTransport()
            },
        )
        val results = java.util.concurrent.ConcurrentHashMap<Int, SessionConnectResult>()
        val t1 = Thread { results[0] = manager.connect("dev-race") }.apply { isDaemon = true; start() }
        assertTrue("first connect should reach transportFactory", factoryEntered.await(2, TimeUnit.SECONDS))
        val t2 = Thread { results[1] = manager.connect("dev-race") }.apply { isDaemon = true; start() }
        Thread.sleep(150)
        assertEquals("second connect must wait for the per-device lock", 1, factoryCalls.get())
        assertTrue(t2.isAlive)
        releaseFactory.countDown()
        t1.join(3_000)
        t2.join(3_000)
        assertEquals(SessionConnectResult.Connected, results[0])
        assertEquals(SessionConnectResult.Connected, results[1])
        assertEquals("same device must not build two transports", 1, factoryCalls.get())
        assertEquals(TerminalSessionState.READ_ONLY, pool.get("dev-race")?.sessionState)
    }
}