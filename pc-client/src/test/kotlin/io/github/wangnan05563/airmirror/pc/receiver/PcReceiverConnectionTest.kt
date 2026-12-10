package io.github.wangnan05563.airmirror.pc.receiver

import io.github.wangnan05563.airmirror.pc.PcConnection
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * PC 接收端与既有 PC 发送端在同机回环上跑真实私有通道：
 * 这条链路一旦漂移，Android→PC 的真机验收就是白测，所以握手/加密/上限/拒绝都用真帧验证，不打桩。
 */
class PcReceiverConnectionTest {

    private class Server(val socket: ServerSocket, val codes: PcPairingCode) : AutoCloseable {
        val session = AtomicReference<PcReceiverConnection.Session?>()
        val failure = AtomicReference<Throwable?>()
        val frames = java.util.concurrent.ConcurrentLinkedQueue<Protocol.Frame>()
        val ready = CountDownLatch(1)
        val authed = CountDownLatch(1)
        private var worker: Thread? = null

        /** 服务端线程自己持续收帧入队：测试线程不再和它抢同一条 socket。 */
        fun start() {
            worker = Thread {
                try {
                    ready.countDown()
                    socket.accept().use { accepted ->
                        accepted.soTimeout = 8_000
                        val c = PcReceiverConnection(accepted)
                        session.set(c.acceptSession("PC-Test", codes, RECEIVING_CAPS))
                        // 与 PcReceiveEngine 同一位置：AUTH 通过后立刻在发端 1.5 秒窗内下发上限帧
                        c.send(Protocol.Frame(Protocol.Type.CONTROL, payload = PcReceiveEngine.encode(PcReceiveEngine.Ceiling())))
                        authed.countDown()
                        while (true) {
                            val frame = try {
                                c.receive()
                            } catch (_: Throwable) {
                                null
                            } ?: break
                            frames.add(frame)
                            if (frame.type == Protocol.Type.BYE) break
                        }
                    }
                } catch (t: Throwable) {
                    failure.set(t)
                    authed.countDown()
                }
            }.apply { isDaemon = true; start() }
            assertTrue("server thread did not start", ready.await(2, TimeUnit.SECONDS))
        }

        fun awaitAuth(timeoutMs: Long = 5_000L): Boolean = authed.await(timeoutMs, TimeUnit.MILLISECONDS)

        fun awaitFrames(count: Int, timeoutMs: Long = 5_000L): List<Protocol.Frame> {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (frames.size < count && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
            }
            return frames.toList()
        }

        override fun close() {
            // 只收 worker：监听 socket 由测试体的 ServerSocket.use 统一关，
            // 否则 repeatedWrongCodesLockTheListener 第二次连接会拿到 Connection refused。
            worker?.join(3_000)
        }
    }

    @Test
    fun validCodeHandshakesEncryptsAndDeliversCeiling() {
        val codes = PcPairingCode()
        val code = codes.code()
        ServerSocket(0).use { serverSocket ->
            val server = Server(serverSocket, codes)
            server.start()
            Socket("127.0.0.1", serverSocket.localPort).use { raw ->
                val conn = PcConnection(raw)
                val ack = conn.connectAsClient(
                    deviceName = "pixel-test",
                    capabilities = Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC,
                )
                assertEquals("PC-Test", ack.deviceName)
                assertEquals(Version.CURRENT, ack.chosenVersion)

                val auth = conn.authorize("device-1", code, timeoutMs = 5_000)
                assertTrue("auth should be accepted: ${auth.reason}", auth.accepted)

                // 上限帧在授权之后到发端 1.5 秒等待窗之内
                conn.setReadTimeout(3_000)
                val ceiling = conn.receive()
                assertNotNull("expected ceiling CONTROL", ceiling)
                assertEquals(Protocol.Type.CONTROL, ceiling!!.type)
                val text = String(ceiling.payload, Charsets.UTF_8)
                assertTrue("ceiling payload: $text", text.startsWith("w=1920&h=1080&fps=30&br=8000&tier="))
                assertTrue("must not declare H.265: $text", !text.contains("codec="))

                // 认证后的媒体帧必须走密文：明文/密文都能解说明角色写反了
                assertTrue("server did not finish auth", server.awaitAuth())
                conn.send(Protocol.Frame(Protocol.Type.VIDEO, flags = Protocol.Flags.KEY_FRAME, payload = byteArrayOf(5, 6, 7)))
                val frames = server.awaitFrames(1)
                assertEquals(1, frames.size)
                assertEquals(Protocol.Type.VIDEO, frames[0].type)
                assertTrue("frame must keep flags", frames[0].flags and Protocol.Flags.KEY_FRAME != 0)
                assertTrue(frames[0].payload.contentEquals(byteArrayOf(5, 6, 7)))

                conn.send(Protocol.Frame(Protocol.Type.BYE))
            }
            server.close()
            val established = requireNotNull(server.session.get()) { "session should be established" }
            assertEquals("pixel-test", established.peerName)
            assertEquals("device-1", established.deviceId)
            assertEquals(Version.CURRENT, established.protocolVersion)
            assertTrue("anchored session must be encrypted", established.anchored)
            assertEquals(
                Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC,
                established.capabilities,
            )
            server.failure.get()?.let { throw it }
        }
    }

    @Test
    fun wrongCodeIsRefusedAtAuth() {
        // T06828 起 HELLO 不再携带投屏码：码的持有证明只在加密通道内的 AUTH 里校验，
        // maxAttempts=1：一次 AUTH 失败就锁定，证明失败窗口也覆盖 AUTH 阶段。
        val codes = PcPairingCode(maxAttempts = 1)
        codes.code()
        ServerSocket(0).use { serverSocket ->
            val server = Server(serverSocket, codes)
            server.start()
            Socket("127.0.0.1", serverSocket.localPort).use { raw ->
                raw.soTimeout = 3_000
                val conn = PcConnection(raw)
                conn.connectAsClient("pixel-test", RECEIVING_CAPS)
                val result = conn.authorize("device-1", "000000", timeoutMs = 5_000)
                assertFalse("wrong pairing code must not be accepted: ${result.reason}", result.accepted)
                assertEquals("bad_code", result.reason)
            }
            server.close()
            if (server.session.get() != null) fail("session should not be established")
            assertTrue("AUTH 期拒绝必须计入失败窗口", codes.isLocked())
        }
    }

    @Test
    fun repeatedWrongCodesLockTheListener() {
        val codes = PcPairingCode(maxAttempts = 3)
        val good = codes.code()
        ServerSocket(0).use { serverSocket ->
            repeat(3) {
                val server = Server(serverSocket, codes)
                server.start()
                Socket("127.0.0.1", serverSocket.localPort).use { raw ->
                    raw.soTimeout = 3_000
                    val conn = PcConnection(raw)
                    conn.connectAsClient("attacker", RECEIVING_CAPS)
                    val result = conn.authorize("device-$it", "000000", timeoutMs = 5_000)
                    assertFalse("attempt $it should be refused", result.accepted)
                    assertEquals("bad_code", result.reason)
                }
                server.close()
            }
            assertTrue("3-attempt window should lock the port", codes.isLocked())

            val server = Server(serverSocket, codes)
            server.start()
            Socket("127.0.0.1", serverSocket.localPort).use { raw ->
                raw.soTimeout = 3_000
                // 锁定后连 HELLO 都不过：服务端在读 HELLO 后立刻回 ERROR("locked")
                try {
                    PcConnection(raw).connectAsClient("victim", RECEIVING_CAPS)
                    fail("locked port must refuse even the current code")
                } catch (e: Handshake.HandshakeException) {
                    assertEquals("locked", e.message)
                }
            }
            server.close()
            if (server.session.get() != null) fail("locked session must not be established")
        }
    }

    private companion object {
        const val RECEIVING_CAPS = Handshake.Capability.VIDEO_H264 or Handshake.Capability.AUDIO_AAC
    }
}
