package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.Auth
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.KeyExchange
import io.github.wangnan05563.airmirror.protocol.MediaCipher
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class PcConnectionTest {

    @Test
    fun handshakeAndAuthUseSameWireProtocol() {
        val server = ServerSocket(0)
        val failure = AtomicReference<Throwable>()
        val ready = CountDownLatch(1)
        val code = "123456"
        val serverThread = Thread {
            try {
                ready.countDown()
                val socket = server.accept()
                socket.use {
                    val serverKey = KeyExchange.generate()
                    val hello = Handshake.Hello.decode(
                        Protocol.read(it.getInputStream(), Protocol.HANDSHAKE_MAX_PAYLOAD)!!.payload,
                    )
                    assertTrue(hello.keyShare != null)
                    // T06828：发送端不再把码的签名写进 HELLO 明文，接收端也就没有可回执的判别式
                    assertNull("HELLO 明文不得出现码派生物", hello.proof)
                    val ack = Handshake.HelloAck(
                        Version.CURRENT,
                        Handshake.Capability.VIDEO_H264,
                        "FakeTV",
                        serverKey.publicSpki,
                        null,
                    )
                    Protocol.write(
                        it.getOutputStream(),
                        Protocol.Frame(Protocol.Type.HELLO_ACK, payload = ack.encode()),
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
                    val authFrame = Protocol.read(it.getInputStream())!!
                    val plain = authFrame.copy(
                        flags = authFrame.flags and Protocol.Flags.ENCRYPTED.inv(),
                        payload = readCipher.open(authFrame),
                    )
                    val request = Auth.parseRequest(plain.payload)
                    assertEquals("pc-test", request.deviceId)
                    assertEquals(code, request.credential)
                    val resultFrame = Protocol.Frame(Protocol.Type.AUTH_RESULT, payload = Auth.result(true))
                    Protocol.write(
                        it.getOutputStream(),
                        resultFrame.copy(
                            flags = Protocol.Flags.ENCRYPTED,
                            payload = writeCipher.seal(resultFrame),
                        ),
                    )
                    ready.await(1, TimeUnit.SECONDS)
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }.apply { start() }

        ready.await(2, TimeUnit.SECONDS)
        Socket("127.0.0.1", server.localPort).use { socket ->
            val conn = PcConnection(socket)
            val ack = conn.connectAsClient("PC-Test", Handshake.Capability.VIDEO_H264)
            assertEquals("FakeTV", ack.deviceName)
            assertTrue("ECDH should enable encryption", conn.secure)
            val result = conn.authorize("pc-test", code, timeoutMs = 2000)
            assertTrue(result.accepted)
            conn.send(Protocol.Frame(Protocol.Type.VIDEO, payload = byteArrayOf(1, 2, 3)))
        }
        serverThread.join(3000)
        server.close()
        failure.get()?.let { throw it }
    }

    /**
     * T06829 发送端侧：中间人把大屏发来的一条加密帧原样再塞一遍，
     * 发送端只能收到一次，且不能因为多了一份副本就把会话判死。
     */
    @Test
    fun replayedEncryptedFrameIsDroppedOnTheSenderSide() {
        val server = ServerSocket(0)
        val ackRef = AtomicReference<Handshake.HelloAck>()
        val connRef = AtomicReference<PcConnection>()
        val failure = AtomicReference<Throwable>()
        val clientThread = Thread {
            try {
                val socket = Socket("127.0.0.1", server.localPort)
                val conn = PcConnection(socket)
                connRef.set(conn)
                ackRef.set(conn.connectAsClient("PC-Test", Handshake.Capability.VIDEO_H264))
            } catch (t: Throwable) {
                failure.set(t)
            }
        }.apply { start() }

        try {
            val tv = server.accept()
            server.close()
            val serverKey = KeyExchange.generate()
            val hello = Handshake.Hello.decode(
                Protocol.read(tv.getInputStream(), Protocol.HANDSHAKE_MAX_PAYLOAD)!!.payload,
            )
            val keys = KeyExchange.sessionKeys(
                KeyExchange.sharedSecret(serverKey.privateKey, KeyExchange.decodePublic(hello.keyShare!!)),
                hello.keyShare!!,
                serverKey.publicSpki,
                Version.CURRENT,
                null,
            )
            Protocol.write(
                tv.getOutputStream(),
                Protocol.Frame(
                    Protocol.Type.HELLO_ACK,
                    payload = Handshake.HelloAck(
                        Version.CURRENT,
                        Handshake.Capability.VIDEO_H264,
                        "FakeTV",
                        serverKey.publicSpki,
                        null,
                    ).encode(),
                ),
            )
            clientThread.join(3_000)
            failure.get()?.let { throw it }
            assertEquals("FakeTV", ackRef.get()?.deviceName)
            val conn = connRef.get()!!
            assertTrue("端到端加密必须已建立", conn.secure)
            conn.setReadTimeout(3_000)

            val fromServer = MediaCipher(keys.serverToClient)
            fun wire(type: Protocol.Type, text: String): ByteArray {
                val plain = Protocol.Frame(type, payload = text.toByteArray(Charsets.UTF_8))
                val sealed = fromServer.seal(plain)
                val bytes = java.io.ByteArrayOutputStream()
                Protocol.write(bytes, plain.copy(flags = plain.flags or Protocol.Flags.ENCRYPTED, payload = sealed))
                return bytes.toByteArray()
            }
            val bye = wire(Protocol.Type.BYE, "stop")
            // 不用 use：关闭输出流等于关掉这条会话，第二次写就只剩 SocketException
            val tvOut = tv.getOutputStream()
            tvOut.write(bye)
            tvOut.write(bye)
            tvOut.flush()

            assertEquals(Protocol.Type.BYE, conn.receive()?.type)
            // 副本被跳过后，会话仍能正常收下一帧
            tvOut.write(wire(Protocol.Type.CONTROL, "resume"))
            tvOut.flush()
            val next = conn.receive() ?: error("重放副本不应断开会话")
            assertEquals(Protocol.Type.CONTROL, next.type)
            assertEquals("resume", String(next.payload, Charsets.UTF_8))
            tv.close()
        } finally {
            clientThread.join(3_000)
            server.close()
        }
    }
}
