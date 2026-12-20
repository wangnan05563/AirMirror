package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.receiver.PcPairingCode
import io.github.wangnan05563.airmirror.pc.receiver.PcReceiverConnection
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** T09212：真 socket 回环跑通独立 AMRC 握手/加密会话、控制收发与画质上限下发。 */
class AmrcTerminalTransportTest {

    @Test
    fun realSocketSessionRoutesControlAndQualityCeiling() {
        val codes = PcPairingCode()
        val code = codes.code()
        val serverControlSeen = ConcurrentLinkedQueue<ByteArray>()
        val clientControlSeen = ConcurrentLinkedQueue<ByteArray>()
        val clientControlLatch = CountDownLatch(1)
        val failure = AtomicReference<Throwable?>()
        val serverReady = CountDownLatch(1)

        ServerSocket(0).use { serverSocket ->
            val server = Thread({
                try {
                    serverReady.countDown()
                    serverSocket.accept().use { accepted ->
                        accepted.soTimeout = 8_000
                        val conn = PcReceiverConnection(accepted)
                        conn.acceptSession(
                            deviceName = "PC-Test",
                            codes = codes,
                            supportedCapabilities = Handshake.Capability.CONTROL_P2A or Handshake.Capability.VIDEO_H264,
                        )
                        conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = "server-control".toByteArray()))
                        while (true) {
                            val frame = try {
                                conn.receive()
                            } catch (_: Throwable) {
                                null
                            } ?: break
                            when (frame.type) {
                                Protocol.Type.CONTROL -> serverControlSeen += frame.payload
                                Protocol.Type.BYE -> break
                                else -> Unit
                            }
                        }
                    }
                } catch (t: Throwable) {
                    failure.set(t)
                }
            }, "amrc-transport-test-server").apply {
                isDaemon = true
                start()
            }
            assertTrue(serverReady.await(2, TimeUnit.SECONDS))

            val entry = TerminalEntry(
                deviceId = "dev-real-1",
                name = "Phone Real",
                host = "127.0.0.1",
                port = serverSocket.localPort,
            )
            val transport = AmrcTerminalTransport.connect(
                entry = entry,
                deviceName = "PC-Test-Client",
                credential = code,
                authTimeoutMs = 5_000,
                onControlPayload = { payload ->
                    clientControlSeen += payload
                    clientControlLatch.countDown()
                },
            )
            try {
                assertTrue(clientControlLatch.await(3, TimeUnit.SECONDS))
                assertEquals("server-control", String(clientControlSeen.first()))

                assertTrue(transport.send("client-control".toByteArray()))
                transport.applyQuality(StreamQuality(854, 480, 15))

                val deadline = System.currentTimeMillis() + 3_000
                while (serverControlSeen.size < 2 && System.currentTimeMillis() < deadline) {
                    Thread.sleep(20)
                }
                val payloads = serverControlSeen.map { String(it) }
                assertTrue("server should receive client control, got=$payloads", payloads.contains("client-control"))
                val ceiling = payloads.firstOrNull { it.startsWith("w=") }
                assertNotNull("server should receive quality ceiling, got=$payloads", ceiling)
                assertTrue(ceiling!!, ceiling.contains("w=854") && ceiling.contains("fps=15") && ceiling.contains("br=1800"))
            } finally {
                transport.close()
                server.join(2_000)
            }
            assertTrue("server failure: ${failure.get()}", failure.get() == null)
        }
    }
}