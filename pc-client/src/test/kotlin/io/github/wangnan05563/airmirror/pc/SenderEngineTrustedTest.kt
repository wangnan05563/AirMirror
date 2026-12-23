package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.Auth
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.KeyExchange
import io.github.wangnan05563.airmirror.protocol.MediaCipher
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** 免码直连：空凭据只在 allowEmptyCredential 打开时发送；被拒后停止循环并通知 GUI。 */
class SenderEngineTrustedTest {

    @Test
    fun emptyCredentialWaitsWhenNotAllowed() {
        val server = ServerSocket(0)
        val statuses = CopyOnWriteArrayList<String>()
        val sender = SenderEngine(
            SenderEngine.Config("127.0.0.1", server.localPort, "", "PC-Test", 320, 180, 5),
            onStatus = { statuses += it },
        )
        try {
            sender.start()
            Thread.sleep(500)
            assertTrue("statuses=$statuses", statuses.any { it.contains("等待新的投屏码") })
            server.soTimeout = 300
            var accepted = false
            try {
                server.accept().use { accepted = true }
            } catch (_: SocketTimeoutException) {
                // 预期：不发起连接
            }
            assertFalse("不应空码撞击接收端", accepted)
        } finally {
            sender.stop()
            server.close()
        }
    }

    @Test
    fun emptyCredentialSendsEmptyAuthAndStopsOnRejection() {
        val server = ServerSocket(0)
        val statuses = CopyOnWriteArrayList<String>()
        val stopped = CountDownLatch(1)
        val stoppedMessage = AtomicReference("")
        val seenCredential = AtomicReference<String?>(null)
        val failure = AtomicReference<Throwable>()

        val receiver = Thread {
            try {
                server.accept().use { socket ->
                    val serverKey = KeyExchange.generate()
                    val hello = Handshake.Hello.decode(
                        Protocol.read(socket.getInputStream(), Protocol.HANDSHAKE_MAX_PAYLOAD)!!.payload,
                    )
                    Protocol.write(
                        socket.getOutputStream(),
                        Protocol.Frame(
                            Protocol.Type.HELLO_ACK,
                            payload = Handshake.HelloAck(
                                Version.CURRENT,
                                Handshake.Capability.VIDEO_H264,
                                "TrustedPhone",
                                serverKey.publicSpki,
                                null,
                            ).encode(),
                        ),
                    )
                    val secret = KeyExchange.sharedSecret(
                        serverKey.privateKey,
                        KeyExchange.decodePublic(hello.keyShare!!),
                    )
                    val keys = KeyExchange.sessionKeys(
                        secret,
                        hello.keyShare!!,
                        serverKey.publicSpki,
                        Version.CURRENT,
                        null,
                    )
                    val readCipher = MediaCipher(keys.clientToServer)
                    val writeCipher = MediaCipher(keys.serverToClient)
                    val authFrame = Protocol.read(socket.getInputStream())!!
                    val request = Auth.parseRequest(
                        authFrame.copy(
                            flags = authFrame.flags and Protocol.Flags.ENCRYPTED.inv(),
                            payload = readCipher.open(authFrame),
                        ).payload,
                    )
                    seenCredential.set(request.credential)
                    val resultFrame = Protocol.Frame(
                        Protocol.Type.AUTH_RESULT,
                        payload = Auth.result(false, "trust_not_found"),
                    )
                    Protocol.write(
                        socket.getOutputStream(),
                        resultFrame.copy(
                            flags = Protocol.Flags.ENCRYPTED,
                            payload = writeCipher.seal(resultFrame),
                        ),
                    )
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }.apply { isDaemon = true; start() }

        val sender = SenderEngine(
            SenderEngine.Config(
                host = "127.0.0.1",
                port = server.localPort,
                code = "",
                deviceName = "PC-Test",
                width = 320,
                height = 180,
                fps = 5,
                allowEmptyCredential = true,
            ),
            onStatus = { statuses += it },
            onStopped = {
                stoppedMessage.set(it)
                stopped.countDown()
            },
        )
        try {
            sender.start()
            assertTrue("sender did not stop: $statuses", stopped.await(10, TimeUnit.SECONDS))
            assertEquals("", seenCredential.get())
            assertTrue("stopped=${stoppedMessage.get()}", stoppedMessage.get().contains("免码直连被拒"))
            assertTrue("statuses=$statuses", statuses.any { it.contains("trust_not_found") })
        } finally {
            sender.stop()
            server.close()
            receiver.join(2000)
        }
        failure.get()?.let { throw it }
    }
}