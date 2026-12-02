package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.Auth
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.KeyExchange
import io.github.wangnan05563.airmirror.protocol.MediaCipher
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class SenderEngineReconnectTest {

    @Test
    fun reconnectsAfterReceiverDropsConnection() {
        val code = "135790"
        val server = ServerSocket(0)
        val secondAuthed = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val statuses = CopyOnWriteArrayList<String>()

        val receiver = Thread {
            try {
                repeat(2) { round ->
                    server.accept().use { socket ->
                        val serverKey = KeyExchange.generate()
                        val hello = Handshake.Hello.decode(
                            Protocol.read(socket.getInputStream(), Protocol.HANDSHAKE_MAX_PAYLOAD)!!.payload,
                        )
                        // T06828：新发送端的 HELLO 不带码派生判别式，假接收端也无锚可回执，密钥按无锚派生
                        Protocol.write(
                            socket.getOutputStream(),
                            Protocol.Frame(
                                Protocol.Type.HELLO_ACK,
                                payload = Handshake.HelloAck(
                                    Version.CURRENT,
                                    Handshake.Capability.VIDEO_H264,
                                    "ReconnectTV",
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
                        assertTrue(request.credential == code)
                        val resultFrame = Protocol.Frame(Protocol.Type.AUTH_RESULT, payload = Auth.result(true))
                        Protocol.write(
                            socket.getOutputStream(),
                            resultFrame.copy(
                                flags = Protocol.Flags.ENCRYPTED,
                                payload = writeCipher.seal(resultFrame),
                            ),
                        )
                        if (round == 1) secondAuthed.countDown()
                        // 第一轮授权后立即断开，验证发送端会在 3 秒后重连
                    }
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }.apply { isDaemon = true; start() }

        val sender = SenderEngine(
            SenderEngine.Config("127.0.0.1", server.localPort, code, "PC-Test", 320, 180, 5),
            onStatus = { statuses += it },
        )
        try {
            sender.start()
            assertTrue("sender did not reconnect", secondAuthed.await(15, TimeUnit.SECONDS))
            assertTrue("reconnect status missing: $statuses", statuses.any { it.contains("重连") })
        } finally {
            sender.stop()
            server.close()
            receiver.join(2000)
        }
        failure.get()?.let { throw it }
    }

    /** T06925：接收端静默窗跨过码有效期时，同一进程换码后应能继续授权。 */
    @Test
    fun reconnectUsesCodeFromProviderAfterChange() {
        val codes = AtomicReference("111111")
        val server = ServerSocket(0)
        val secondAuthed = CountDownLatch(2)
        val failure = AtomicReference<Throwable>()
        val seen = CopyOnWriteArrayList<String>()

        val receiver = Thread {
            try {
                repeat(2) { round ->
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
                                    "ReconnectTV",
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
                        seen += request.credential
                        val resultFrame = Protocol.Frame(Protocol.Type.AUTH_RESULT, payload = Auth.result(true))
                        Protocol.write(
                            socket.getOutputStream(),
                            resultFrame.copy(
                                flags = Protocol.Flags.ENCRYPTED,
                                payload = writeCipher.seal(resultFrame),
                            ),
                        )
                        secondAuthed.countDown()
                        if (round == 0) codes.set("222222")
                    }
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }.apply { isDaemon = true; start() }

        val sender = SenderEngine(
            SenderEngine.Config(
                "127.0.0.1", server.localPort, "111111", "PC-Test", 320, 180, 5,
                codeProvider = { codes.get() },
            ),
            onStatus = {},
        )
        try {
            sender.start()
            assertTrue("sender did not authorize twice", secondAuthed.await(15, TimeUnit.SECONDS))
            assertEquals(listOf("111111", "222222"), seen.toList())
        } finally {
            sender.stop()
            server.close()
            receiver.join(2000)
        }
        failure.get()?.let { throw it }
    }
}
