package io.github.wangnan05563.airmirror.crossnet

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UdpPuncherTest {

    private fun socket(): DatagramSocket = DatagramSocket(0, InetAddress.getByName("127.0.0.1"))

    @Test
    fun `两个端点在环回口上互打成功`() {
        val left = socket()
        val right = socket()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val session = CrossNetProtocol.newSessionId()
            val leftPuncher = UdpPuncher(left, session, CrossNetProtocol.Role.SENDER, "123456")
            val rightPuncher = UdpPuncher(right, session, CrossNetProtocol.Role.RECEIVER, "123456")
            val leftPeers = listOf(CrossNetProtocol.Candidate("127.0.0.1", right.localPort))
            val rightPeers = listOf(CrossNetProtocol.Candidate("127.0.0.1", left.localPort))
            val results = pool.invokeAll(
                listOf(
                    Callable { leftPuncher.punch(leftPeers, timeoutMs = 3_000, intervalMs = 20) },
                    Callable { rightPuncher.punch(rightPeers, timeoutMs = 3_000, intervalMs = 20) },
                ),
            ).map { it.get(10, TimeUnit.SECONDS) }

            assertTrue("发起端应打通", results[0].connected)
            assertTrue("接收端应打通", results[1].connected)
            assertTrue(results[0].probes >= 1)
            assertEquals("127.0.0.1", results[0].peer!!.address.hostAddress)
            assertTrue(results[0].peer!!.port > 0)
        } finally {
            left.close()
            right.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `投屏码不一致时探针被丢弃`() {
        val left = socket()
        val right = socket()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val session = CrossNetProtocol.newSessionId()
            val leftPuncher = UdpPuncher(left, session, CrossNetProtocol.Role.SENDER, "123456")
            val rightPuncher = UdpPuncher(right, session, CrossNetProtocol.Role.RECEIVER, "000000")
            val leftPeers = listOf(CrossNetProtocol.Candidate("127.0.0.1", right.localPort))
            val rightPeers = listOf(CrossNetProtocol.Candidate("127.0.0.1", left.localPort))
            val results = pool.invokeAll(
                listOf(
                    Callable { leftPuncher.punch(leftPeers, timeoutMs = 200, intervalMs = 20) },
                    Callable { rightPuncher.punch(rightPeers, timeoutMs = 200, intervalMs = 20) },
                ),
            ).map { it.get(5, TimeUnit.SECONDS) }

            assertFalse(results[0].connected)
            assertFalse(results[1].connected)
        } finally {
            left.close()
            right.close()
            pool.shutdownNow()
        }
    }

    /**
     * T06829 时效：抓到一个旧探针不能再把洞「打」开。
     * 正向对照用同一条包只差档位，证明失败确实来自时效判定，不是包根本没送到。
     */
    @Test
    fun `窗口内的探针能打通 越窗的同一条探针打不通`() {
        val victim = socket()
        val peer = socket()
        val session = CrossNetProtocol.newSessionId()
        val key = PunchWire.newKey("123456", session)

        fun punchWith(probe: ByteArray): UdpPuncher.Result {
            peer.send(DatagramPacket(probe, probe.size, InetAddress.getByName("127.0.0.1"), victim.localPort))
            return UdpPuncher(victim, session, CrossNetProtocol.Role.RECEIVER, "123456")
                .punch(listOf(CrossNetProtocol.Candidate("127.0.0.1", peer.localPort)), timeoutMs = 1_500, intervalMs = 20)
        }

        val fresh = PunchWire.encode(session, CrossNetProtocol.Role.SENDER, false, key)
        assertTrue("对端刚发的探针必须能打通", punchWith(fresh).connected)

        val stale = PunchWire.encode(
            session,
            CrossNetProtocol.Role.SENDER,
            false,
            key,
            PunchWire.currentSlot() - PunchWire.SLOT_TOLERANCE - 2,
        )
        assertEquals("只差时效档位，包长不变", fresh.size, stale.size)
        val result = punchWith(stale)
        assertFalse("抓到越窗的旧探针不能凭空把洞打通", result.connected)
        assertEquals(null, result.peer)
    }

    @Test
    fun `对端不回应时按超时返回失败`() {
        val left = socket()
        val silent = socket()
        try {
            val session = CrossNetProtocol.newSessionId()
            val puncher = UdpPuncher(left, session, CrossNetProtocol.Role.SENDER, "123456")
            val start = System.currentTimeMillis()
            val result = puncher.punch(
                listOf(CrossNetProtocol.Candidate("127.0.0.1", silent.localPort)),
                timeoutMs = 200,
                intervalMs = 20,
            )
            assertFalse(result.connected)
            assertTrue(result.elapsedMs >= 150)
            assertTrue(result.probes >= 1)
            assertEquals("没有对端时不能凭空给出 peer", null, result.peer)
            val elapsed = System.currentTimeMillis() - start
            assertTrue("打洞超时必须按传入值收口，不能无限等待", elapsed < 2_000)
        } finally {
            left.close()
            silent.close()
        }
    }
}
