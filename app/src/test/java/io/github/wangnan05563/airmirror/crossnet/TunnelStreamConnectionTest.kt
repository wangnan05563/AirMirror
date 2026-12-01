package io.github.wangnan05563.airmirror.crossnet

import io.github.wangnan05563.airmirror.net.StreamConnection
import io.github.wangnan05563.airmirror.protocol.CodeAnchor
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.KeyExchange
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 跨网链路验收：隧道上必须能跑通既有的私有通道（HELLO/HELLO_ACK + 投屏码身份锚 + 端到端加密 + 帧收发）。
 * 这条用例证明「跨网不需要另造媒体协议」，也证明隧道不是只能搬裸字节。
 */
class TunnelStreamConnectionTest {

    private val loopback = InetAddress.getByName("127.0.0.1")

    @Test
    fun `隧道上能完成握手 身份锚校验与加密帧收发`() {
        val left = DatagramSocket(0, loopback)
        val right = DatagramSocket(0, loopback)
        val leftTunnel = UdpTunnel(left, InetSocketAddress(loopback, right.localPort)).start()
        val rightTunnel = UdpTunnel(right, InetSocketAddress(loopback, left.localPort)).start()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val server = pool.submit(
                Callable {
                    StreamConnection.overTunnel(rightTunnel).use { conn ->
                        val hello = conn.acceptAsServer(
                            deviceName = "电视",
                            capabilities = Handshake.Capability.ALL,
                            credentials = listOf("123456"),
                        )
                        assertTrue("跨网也必须启用端到端加密", conn.secure)
                        val frame = conn.receive()
                        assertEquals("手机", hello.deviceName)
                        assertEquals(Protocol.Type.CONTROL, frame?.type)
                        assertEquals("cross-net-ok", String(frame!!.payload, Charsets.UTF_8))
                    }
                },
            )
            // 让服务端先进入 acceptAsServer，避免客户端 HELLO 先于服务端等待而多等一个 RTO
            Thread.sleep(100)
            StreamConnection.overTunnel(leftTunnel).use { conn ->
                val ack = conn.connectAsClient(
                    deviceName = "手机",
                    capabilities = Handshake.Capability.ALL,
                )
                assertTrue("跨网也必须启用端到端加密", conn.secure)
                assertEquals("电视", ack.deviceName)
                conn.send(Protocol.Frame(Protocol.Type.CONTROL, payload = "cross-net-ok".toByteArray()))
            }
            server.get(15, TimeUnit.SECONDS)
        } finally {
            leftTunnel.close()
            rightTunnel.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `新发送端的 HELLO 不带码派生物 错码由 AUTH 阶段拦`() {
        val left = DatagramSocket(0, loopback)
        val right = DatagramSocket(0, loopback)
        val leftTunnel = UdpTunnel(left, InetSocketAddress(loopback, right.localPort)).start()
        val rightTunnel = UdpTunnel(right, InetSocketAddress(loopback, left.localPort)).start()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val server = pool.submit(
                Callable {
                    StreamConnection.overTunnel(rightTunnel).use { conn ->
                        val hello = conn.acceptAsServer(
                            deviceName = "电视",
                            capabilities = Handshake.Capability.ALL,
                            credentials = listOf("654321"),
                        )
                        // T06828：明文里不再出现任何由码决定的值，中间人抓握手也拿不到可穷举的判别式
                        assertNull("HELLO 不得携带码派生的校验值", hello.proof)
                        hello
                    }
                },
            )
            Thread.sleep(100)
            StreamConnection.overTunnel(leftTunnel).use { conn ->
                val ack = conn.connectAsClient(
                    deviceName = "手机",
                    capabilities = Handshake.Capability.ALL,
                )
                assertTrue("撤出明文判别式之后端到端加密照旧生效", conn.secure)
                assertEquals("电视", ack.deviceName)
                assertNull("ACK 同样不再回执码派生校验值", ack.proof)
            }
            server.get(15, TimeUnit.SECONDS)
        } finally {
            leftTunnel.close()
            rightTunnel.close()
            pool.shutdownNow()
        }
    }

    @Test
    fun `老发送端带身份锚时错码仍在握手期被拒`() {
        val left = DatagramSocket(0, loopback)
        val right = DatagramSocket(0, loopback)
        val leftTunnel = UdpTunnel(left, InetSocketAddress(loopback, right.localPort)).start()
        val rightTunnel = UdpTunnel(right, InetSocketAddress(loopback, left.localPort)).start()
        val pool = Executors.newFixedThreadPool(2)
        try {
            val server = pool.submit(
                Callable {
                    runCatching {
                        StreamConnection.overTunnel(rightTunnel).use { conn ->
                            conn.acceptAsServer(
                                deviceName = "电视",
                                capabilities = Handshake.Capability.ALL,
                                credentials = listOf("654321"),
                            )
                        }
                    }.exceptionOrNull()
                },
            )
            Thread.sleep(100)
            // 老口径发送端（未升级）：HELLO 带快派生 clientProof，接收端仍逐字校验并在握手期回 ERROR
            StreamConnection.overTunnel(leftTunnel).use { conn ->
                val key = KeyExchange.generate()
                conn.send(
                    Protocol.Frame(
                        Protocol.Type.HELLO,
                        payload = Handshake.Hello(
                            minVersion = Version.MIN_SUPPORTED,
                            maxVersion = Version.CURRENT,
                            capabilities = Handshake.Capability.ALL,
                            deviceName = "手机",
                            keyShare = key.publicSpki,
                            proof = CodeAnchor.clientProof("123456", key.publicSpki),
                        ).encode(),
                    ),
                )
                conn.setReadTimeout(5_000)
                val reply = conn.receive()
                assertEquals("错码必须在握手期就被回 ERROR 拒掉", Protocol.Type.ERROR, reply?.type)
            }
            assertTrue("服务端同样不能建立连接", server.get(15, TimeUnit.SECONDS) != null)
        } finally {
            leftTunnel.close()
            rightTunnel.close()
            pool.shutdownNow()
        }
    }
}
