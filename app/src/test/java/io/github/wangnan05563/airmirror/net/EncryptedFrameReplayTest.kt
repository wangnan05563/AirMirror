package io.github.wangnan05563.airmirror.net

import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.KeyExchange
import io.github.wangnan05563.airmirror.protocol.MediaCipher
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T06829 加密帧重放（接收侧）。
 *
 * 判重点在 [StreamConnection.receive]，所以这里绕开 ReceiverSession（它要 Context、要真开媒体端口），
 * 由测试自己走完握手拿到会话密钥，再把**线上原始字节**直接喂进去 —— 只有这样才回放得出「同一条密文」，
 * 而那是重放攻击的真实形态。
 */
class EncryptedFrameReplayTest {

    private val loopback = InetAddress.getByName("127.0.0.1")

    /** 一条已完成握手的会话：服务端连接 + 能把原始字节写上线的发送口。 */
    private class Link(
        val server: StreamConnection,
        private val clientSocket: Socket,
        private val fromClient: MediaCipher,
    ) {
        /** 按发送端口径封装：先拿明文帧过 AEAD，再打上加密位上线。 */
        fun wireBytes(type: Protocol.Type, payload: ByteArray, pts: Long, flags: Int = 0): ByteArray {
            val plain = Protocol.Frame(type, flags = flags, ptsUs = pts, payload = payload)
            val sealed = fromClient.seal(plain)
            val bytes = ByteArrayOutputStream()
            Protocol.write(bytes, plain.copy(flags = plain.flags or Protocol.Flags.ENCRYPTED, payload = sealed))
            return bytes.toByteArray()
        }

        /** 裸写一帧（不打加密位），用于对照明文帧的既有守卫。 */
        fun pushRaw(frame: Protocol.Frame) {
            val out = clientSocket.getOutputStream()
            Protocol.write(out, frame)
            out.flush()
        }

        fun push(bytes: ByteArray) {
            val out = clientSocket.getOutputStream()
            out.write(bytes)
            out.flush()
        }

        fun close() {
            runCatching { clientSocket.close() }
            runCatching { server.close() }
        }
    }

    private fun link(): Link {
        val listener = ServerSocket(0, 1, loopback)
        val client = Socket(loopback, listener.localPort)
        val server = StreamConnection(listener.accept())
        listener.close()
        client.tcpNoDelay = true
        server.setReadTimeout(5_000)

        val clientKey = KeyExchange.generate()
        val serverKey = KeyExchange.generate()
        val hello = Handshake.Hello(
            Version.MIN_SUPPORTED,
            Version.CURRENT,
            Handshake.Capability.ALL,
            "PC",
            clientKey.publicSpki,
            null,
        )
        // 不能套 use：关掉输出流等于关掉整条 socket，后面再也发不出帧
        Protocol.write(client.getOutputStream(), Protocol.Frame(Protocol.Type.HELLO, payload = hello.encode()))
        client.getOutputStream().flush()
        server.acceptAsServer("大屏", Handshake.Capability.ALL, key = serverKey, credentials = emptyList())
        val ack = Handshake.HelloAck.decode(Protocol.read(client.getInputStream(), Protocol.HANDSHAKE_MAX_PAYLOAD)!!.payload)
        val peerPublic = ack.keyShare ?: error("服务端应回临时公钥并启用端到端加密")
        val secret = KeyExchange.sharedSecret(clientKey.privateKey, KeyExchange.decodePublic(peerPublic))
        val keys = KeyExchange.sessionKeys(secret, clientKey.publicSpki, peerPublic, ack.chosenVersion, null)
        return Link(server, client, MediaCipher(keys.clientToServer))
    }

    @Test
    fun `回放同一条已捕获的加密视频帧不会重复生效`() {
        val link = link()
        try {
            assertTrue("端到端加密必须已建立", link.server.secure)
            val frame = link.wireBytes(Protocol.Type.VIDEO, byteArrayOf(0, 0, 0, 1, 65, 7), pts = 1_000_000L, flags = Protocol.Flags.KEY_FRAME)
            link.push(frame)
            link.push(frame)

            val first = link.server.receive() ?: error("首帧应送达")
            assertEquals(Protocol.Type.VIDEO, first.type)
            assertArrayEquals(byteArrayOf(0, 0, 0, 1, 65, 7), first.payload)

            // 中间人只多塞了一份副本：后面正常帧照旧送达，说明被跳过的只有重复帧，会话没被踢
            link.push(link.wireBytes(Protocol.Type.CONTROL, "pause".toByteArray(Charsets.UTF_8), pts = 0L))
            val next = link.server.receive() ?: error("会话不应因一帧重放而断开")
            assertEquals(Protocol.Type.CONTROL, next.type)
            assertEquals("pause", String(next.payload, Charsets.UTF_8))
        } finally {
            link.close()
        }
    }

    @Test
    fun `控制帧回放同样丢弃_重复暂停不会生效两次`() {
        val link = link()
        try {
            val pause = link.wireBytes(Protocol.Type.CONTROL, "pause".toByteArray(Charsets.UTF_8), pts = 42L)
            link.push(pause)
            link.push(pause)
            link.push(pause)
            val types = List(2) {
                link.server.receive()!!.also { link.push(link.wireBytes(Protocol.Type.CONTROL, "seek:9".toByteArray(Charsets.UTF_8), pts = it.ptsUs + 1)) }
            }
            assertEquals(listOf(Protocol.Type.CONTROL, Protocol.Type.CONTROL), types.map { it.type })
            assertEquals("pause", String(types[0].payload, Charsets.UTF_8))
            assertEquals("seek:9", String(types[1].payload, Charsets.UTF_8))
        } finally {
            link.close()
        }
    }

    @Test
    fun `发送端重传同一明文照常放行`() {
        val link = link()
        try {
            val payload = byteArrayOf(0, 0, 0, 1, 41, 9)
            val first = link.wireBytes(Protocol.Type.VIDEO, payload, pts = 500L)
            val second = link.wireBytes(Protocol.Type.VIDEO, payload, pts = 500L)
            assertNotEquals("每帧 IV 随机，重传不该产出同一条密文", first.toList(), second.toList())
            link.push(first)
            link.push(second)
            assertEquals(Protocol.Type.VIDEO, link.server.receive()?.type)
            assertEquals(Protocol.Type.VIDEO, link.server.receive()?.type)
        } finally {
            link.close()
        }
    }

    @Test
    fun `加密会话里的明文媒体帧仍按协议异常断开`() {
        val link = link()
        try {
            link.pushRaw(Protocol.Frame(Protocol.Type.VIDEO, payload = byteArrayOf(1, 2, 3)))
            assertThrows(Protocol.ProtocolException::class.java) { link.server.receive() }
        } finally {
            link.close()
        }
    }
}
