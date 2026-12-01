package io.github.wangnan05563.airmirror.net

import io.github.wangnan05563.airmirror.protocol.CodeAnchor
import io.github.wangnan05563.airmirror.protocol.DeviceIdentity
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.KeyExchange
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * 一条真 TCP 连接上的加密协商：两端都升级就加密，任一端没升级就整条会话保持明文。
 * PRD 14.5「新旧端可协商降级」在这里判定 —— 加密不是开关，是握手谈出来的。
 */
class SecureLinkTest {

    private class Link(val server: StreamConnection, val client: StreamConnection)

    private class ClearLink(
        val server: StreamConnection,
        val client: StreamConnection,
        val hello: Handshake.Hello,
        val ack: Handshake.HelloAck,
    )

    private fun negotiated(clientKey: KeyExchange.Ephemeral?, serverKey: KeyExchange.Ephemeral?): Link {
        val serverSocket = ServerSocket(0)
        val accepted = AtomicReference<StreamConnection>()
        val failure = AtomicReference<Throwable>()
        val ready = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            try {
                accepted.set(StreamConnection(serverSocket.accept()))
                accepted.get().acceptAsServer("电视", Handshake.Capability.ALL, serverKey)
            } catch (e: Throwable) {
                failure.set(e)
            } finally {
                ready.countDown()
            }
        }
        val client = StreamConnection(Socket("127.0.0.1", serverSocket.localPort))
        client.connectAsClient("手机", Handshake.Capability.ALL, clientKey)
        ready.await()
        serverThread.join(2_000)
        serverSocket.close()
        failure.get()?.let { throw it }
        return Link(accepted.get() ?: throw IllegalStateException("server handshake never finished"), client)
    }

    @Test
    fun upgradedEndsEncryptBothWays() {
        val link = negotiated(KeyExchange.generate(), KeyExchange.generate())
        assertTrue(link.client.secure)
        assertTrue(link.server.secure)

        val config = byteArrayOf(0, 0, 0, 1, 67, 30, 120, 50)
        link.client.send(Protocol.Frame(Protocol.Type.VIDEO, flags = Protocol.Flags.CONFIG, ptsUs = 1_000L, payload = config))
        val received = link.server.receive()!!
        assertEquals(Protocol.Type.VIDEO, received.type)
        assertEquals("解出来的帧不该带着加密位", Protocol.Flags.CONFIG, received.flags)
        assertEquals(1_000L, received.ptsUs)
        assertEquals(config.toList(), received.payload.toList())

        link.server.send(Protocol.Frame(Protocol.Type.CONTROL, payload = "tier=720p30".toByteArray()))
        assertEquals("tier=720p30", String(link.client.receive()!!.payload, Charsets.UTF_8))
    }

    @Test
    fun legacySenderKeepsTheWholeSessionInClear() {
        val link = negotiated(clientKey = null, serverKey = KeyExchange.generate())
        assertFalse(link.client.secure)
        assertFalse(link.server.secure)
        link.client.send(Protocol.Frame(Protocol.Type.AUTH, payload = "id=dev&cred=123456".toByteArray()))
        assertEquals("id=dev&cred=123456", String(link.server.receive()!!.payload, Charsets.UTF_8))
    }

    @Test
    fun receiverWithoutKeySupportKeepsTheWholeSessionInClear() {
        val link = negotiated(clientKey = KeyExchange.generate(), serverKey = null)
        assertFalse(link.client.secure)
        assertFalse(link.server.secure)
        link.client.send(Protocol.Frame(Protocol.Type.VIDEO, payload = ByteArray(64) { it.toByte() }))
        assertEquals(64, link.server.receive()!!.payload.size)
    }

    @Test
    fun encryptedFrameOnAnUnencryptedSessionIsRefused() {
        // 对端没递公钥却送来密文帧：要么是在骗我们，要么是中段被动过，不能当明文交给解码器
        val link = negotiated(clientKey = null, serverKey = KeyExchange.generate())
        link.client.send(Protocol.Frame(Protocol.Type.VIDEO, flags = Protocol.Flags.ENCRYPTED, ptsUs = 5L, payload = ByteArray(40)))
        assertThrows(Protocol.ProtocolException::class.java) { link.server.receive() }
    }

    @Test
    fun plainFrameStillFlowsOnAnEncryptedSession() {
        // 握手类帧的明文是协议的一部分：它们要在密钥建立之前发出（或握手失败时回 ERROR）。
        // 只放行这一类，媒体与控制帧不放行——见下面的注入用例。
        val link = negotiated(KeyExchange.generate(), KeyExchange.generate())
        link.client.send(Protocol.Frame(Protocol.Type.HELLO, payload = "not really a hello".toByteArray()))
        assertEquals("not really a hello", String(link.server.receive()!!.payload, Charsets.UTF_8))
    }

    /**
     * 加密会话里出现明文媒体/控制/BYE 帧只有一种解释：线路被人插了帧。
     * 收下就等于允许中间人伪造画面、假暂停或假结束，所以必须当场断开而不是降级成明文。
     */
    @Test
    fun plainMediaControlAndByeOnAnEncryptedSessionAreRefused() {
        for (type in listOf(Protocol.Type.VIDEO, Protocol.Type.AUDIO, Protocol.Type.CONTROL, Protocol.Type.BYE, Protocol.Type.PING)) {
            val error = assertThrows(
                "明文 $type 应被拒绝",
                Protocol.ProtocolException::class.java,
            ) { injectPlainFrameOnEncryptedSession(type) }
            assertTrue("拒绝原因要指明帧类型：" + error.message, error.message.orEmpty().contains(type.name))
        }
    }

    /** 手工握手后在原始 socket 上直接写一帧明文，绕开客户端 send 的自动加密（模拟中间人注入）。 */
    private fun injectPlainFrameOnEncryptedSession(type: Protocol.Type) {
        val serverSocket = ServerSocket(0)
        val accepted = AtomicReference<StreamConnection>()
        val failure = AtomicReference<Throwable>()
        val ready = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            try {
                accepted.set(StreamConnection(serverSocket.accept()))
                accepted.get().acceptAsServer("电视", Handshake.Capability.ALL, KeyExchange.generate())
            } catch (e: Throwable) {
                failure.set(e)
            } finally {
                ready.countDown()
            }
        }
        try {
            Socket("127.0.0.1", serverSocket.localPort).use { socket ->
                val clientKey = KeyExchange.generate()
                val hello = Handshake.Hello(
                    Version.MIN_SUPPORTED,
                    Version.CURRENT,
                    Handshake.Capability.ALL,
                    "手机",
                    clientKey.publicSpki,
                )
                Protocol.write(socket.getOutputStream(), Protocol.Frame(Protocol.Type.HELLO, payload = hello.encode()))
                assertEquals(Protocol.Type.HELLO_ACK, Protocol.read(socket.getInputStream())!!.type)
                ready.await()
                serverThread.join(2_000)
                failure.get()?.let { throw it }
                val server = accepted.get() ?: throw IllegalStateException("server handshake never finished")
                assertTrue("这条连接必须是加密会话", server.secure)
                Protocol.write(
                    socket.getOutputStream(),
                    Protocol.Frame(type, flags = Protocol.Flags.KEY_FRAME, ptsUs = 1L, payload = ByteArray(32)),
                )
                server.receive()
            }
        } finally {
            serverSocket.close()
        }
    }

    /**
     * 与 [negotiated] 同构，但大屏侧受理候选码（当前码 + 宽限期内的上一组）。
     * T06828 之后发送端不再把码的签名写进 HELLO 明文，所以这里把两端握手结果一起留着断言：
     * `proof` 是 HELLO/HELLO_ACK 里唯一由码决定的字段，它为 null 就等于线上没有可穷举的判别式。
     */
    private fun negotiatedWithServerCode(serverCredential: String): ClearLink {
        val serverSocket = ServerSocket(0)
        val accepted = AtomicReference<StreamConnection>()
        val hello = AtomicReference<Handshake.Hello>()
        val failure = AtomicReference<Throwable>()
        val ready = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            try {
                accepted.set(StreamConnection(serverSocket.accept()))
                hello.set(
                    accepted.get().acceptAsServer(
                        "电视",
                        Handshake.Capability.ALL,
                        KeyExchange.generate(),
                        listOf(serverCredential),
                    ),
                )
            } catch (e: Throwable) {
                failure.set(e)
            } finally {
                ready.countDown()
            }
        }
        try {
            val client = StreamConnection(Socket("127.0.0.1", serverSocket.localPort))
            val ack = client.connectAsClient("手机", Handshake.Capability.ALL, KeyExchange.generate())
            ready.await()
            serverThread.join(2_000)
            failure.get()?.let { throw it }
            return ClearLink(
                accepted.get() ?: throw IllegalStateException("server handshake never finished"),
                client,
                hello.get() ?: throw IllegalStateException("hello never captured"),
                ack,
            )
        } finally {
            serverSocket.close()
        }
    }

    @Test
    fun aCodedConnectionStillEncryptsBothWays() {
        // 投屏码是常态：判别式撤出明文之后，两端必须仍能协商出加密会话并互解帧（校验点移到 AUTH 帧）
        val link = negotiatedWithServerCode("123456")
        assertNull("HELLO 明文不得带码派生的判别式", link.hello.proof)
        assertNull("HELLO_ACK 不得回执码派生的判别式", link.ack.proof)
        assertTrue(link.client.secure)
        assertTrue(link.server.secure)
        link.client.send(Protocol.Frame(Protocol.Type.CONTROL, payload = "audio=1".toByteArray()))
        assertEquals("audio=1", String(link.server.receive()!!.payload, Charsets.UTF_8))
        link.server.send(Protocol.Frame(Protocol.Type.CONTROL, payload = "tier=1080p60".toByteArray()))
        assertEquals("tier=1080p60", String(link.client.receive()!!.payload, Charsets.UTF_8))
    }

    @Test
    fun aLegacySenderWithTheWrongCodeIsStillRefusedDuringHandshake() {
        // 线上仍有未升级的发送端把快派生签名放在 HELLO：接收端对它照旧在握手期拒，绝不先建一条「可解密的假连接」
        val serverSocket = ServerSocket(0)
        val failure = AtomicReference<Throwable>()
        val ready = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            try {
                StreamConnection(serverSocket.accept())
                    .acceptAsServer("电视", Handshake.Capability.ALL, KeyExchange.generate(), listOf("654321"))
            } catch (e: Throwable) {
                failure.set(e)
            } finally {
                ready.countDown()
            }
        }
        val senderKey = KeyExchange.generate()
        val legacyHello = Handshake.Hello(
            Version.MIN_SUPPORTED,
            Version.CURRENT,
            Handshake.Capability.ALL,
            "手机",
            senderKey.publicSpki,
            CodeAnchor.clientProof("123456", senderKey.publicSpki),
        )
        Socket("127.0.0.1", serverSocket.localPort).use { socket ->
            Protocol.write(socket.getOutputStream(), Protocol.Frame(Protocol.Type.HELLO, payload = legacyHello.encode()))
            socket.soTimeout = 2_000
            val reply = Protocol.read(socket.getInputStream())
            assertEquals(Protocol.Type.ERROR, reply!!.type)
            assertEquals(CodeAnchor.REFUSED, String(reply.payload, Charsets.UTF_8))
        }
        ready.await()
        serverSocket.close()
        assertTrue("服务端同样不能建立连接", failure.get() is Handshake.HandshakeException)
    }

    @Test
    fun aReplacedPublicKeyIsRefusedEvenWithTheRightCode() {
        // 任务要的「替换公钥」变异用例：中间人递自己的公钥，却只能转抄原公钥的签名
        val serverSocket = ServerSocket(0)
        val failure = AtomicReference<Throwable>()
        val ready = CountDownLatch(1)
        val serverThread = thread(isDaemon = true) {
            try {
                StreamConnection(serverSocket.accept())
                    .acceptAsServer("电视", Handshake.Capability.ALL, KeyExchange.generate(), listOf("123456"))
            } catch (e: Throwable) {
                failure.set(e)
            } finally {
                ready.countDown()
            }
        }
        val honest = KeyExchange.generate()
        val mitm = KeyExchange.generate()
        val forged = Handshake.Hello(
            Version.MIN_SUPPORTED,
            Version.CURRENT,
            Handshake.Capability.ALL,
            "中间人",
            mitm.publicSpki,
            CodeAnchor.clientProof("123456", honest.publicSpki),
        )
        Socket("127.0.0.1", serverSocket.localPort).use { socket ->
            Protocol.write(socket.getOutputStream(), Protocol.Frame(Protocol.Type.HELLO, payload = forged.encode()))
            socket.soTimeout = 2_000
            val reply = Protocol.read(socket.getInputStream())
            assertEquals(Protocol.Type.ERROR, reply!!.type)
            assertEquals(CodeAnchor.REFUSED, String(reply.payload, Charsets.UTF_8))
        }
        ready.await()
        serverSocket.close()
        assertTrue("服务端也必须把这条连接判成失败", failure.get() is Handshake.HandshakeException)
    }

    /**
     * T06827：身份签名的挑战值来自这条连接自己的握手转录。
     * 两端定序不同但必须算出同一个值，否则发送端签、接收端验不上，正常配对会被挡死。
     */
    @Test
    fun bothEndsDeriveTheSameIdentityChallengeForThisConnection() {
        val link = negotiated(KeyExchange.generate(), KeyExchange.generate())
        val client = link.client.identityChallenge("phone-a")
        val server = link.server.identityChallenge("phone-a")
        assertTrue("两端都要算出挑战值", client != null && server != null)
        assertTrue("两端必须算出同一个 32 字节转录", client!!.contentEquals(server!!))
        assertEquals(32, server.size)
        // 换 deviceId 就是另一个挑战：抄来的签名不能顶给第二个设备号
        assertFalse(client.contentEquals(link.server.identityChallenge("phone-b")!!))
        // 换一条连接（临时公钥不同）也是另一个挑战：旧 AUTH 重放到新连接验不过
        val another = negotiated(KeyExchange.generate(), KeyExchange.generate())
        assertFalse(client.contentEquals(another.server.identityChallenge("phone-a")!!))
    }

    @Test
    fun identityProofFollowsTheRealHandshakeTranscript() {
        val link = negotiated(KeyExchange.generate(), KeyExchange.generate())
        val key = DeviceIdentity.generate()
        val challenge = link.client.identityChallenge("phone-a")!!
        val proof = DeviceIdentity.sign(key, challenge)
        assertTrue("接收端拿登记的公钥 + 自己的转录必须验得过", DeviceIdentity.verify(key.publicSpki, link.server.identityChallenge("phone-a")!!, proof))
        // 中间人只偷到 deviceId 与这条 AUTH：换到别的连接就废
        val other = negotiated(KeyExchange.generate(), KeyExchange.generate())
        assertFalse(DeviceIdentity.verify(key.publicSpki, other.server.identityChallenge("phone-a")!!, proof))
        // 冒充者用自己的私钥签同一条转录，已锚定公钥验不过
        assertFalse(DeviceIdentity.verify(key.publicSpki, challenge, DeviceIdentity.sign(DeviceIdentity.generate(), challenge)))
    }

    @Test
    fun aLegacyConnectionHasNoTranscriptToAnchorIdentityTo() {
        // 老对端不交换公钥：拿不到挑战，发送端只能按「无身份」发 AUTH，接收端退回大屏确认而不是默认放行
        val link = negotiated(clientKey = null, serverKey = KeyExchange.generate())
        assertNull(link.client.identityChallenge("phone-a"))
        assertNull(link.server.identityChallenge("phone-a"))
    }
}
