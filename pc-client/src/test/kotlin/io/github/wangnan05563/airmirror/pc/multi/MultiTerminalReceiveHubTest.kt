package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.PcConnection
import io.github.wangnan05563.airmirror.pc.receiver.PcPairingCode
import io.github.wangnan05563.airmirror.protocol.Auth
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** T09212：多终端入站 Hub 并发接受两台被控端，逐台握手并隔离控制路由。 */
class MultiTerminalReceiveHubTest {

    @Test
    fun acceptsTwoConcurrentControlledDevicesAndRoutesControlPerDevice() {
        val codes = PcPairingCode()
        val code = codes.code()
        val incoming = ConcurrentHashMap<String, AmrcTerminalTransport>()
        val descriptors = ConcurrentHashMap<String, TerminalDescriptor>()
        val connected = CountDownLatch(2)
        val control = ConcurrentHashMap<String, ByteArray>()
        val controlLatch = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<String>()
        val hub = MultiTerminalReceiveHub(
            port = 0,
            deviceName = "PC-Multi-Test",
            codes = codes,
            onIncoming = { descriptor, transport ->
                descriptors[descriptor.deviceId] = descriptor
                incoming[descriptor.deviceId] = transport
                connected.countDown()
            },
            onError = { errors += it },
            onPeerControl = { deviceId, payload ->
                control[deviceId] = payload
                controlLatch.countDown()
            },
        )
        assertTrue("hub should start", hub.start())
        val sockets = ArrayList<Socket>()
        val connections = ArrayList<PcConnection>()
        try {
            for (i in 1..2) {
                val socket = Socket("127.0.0.1", hub.listeningPort)
                socket.soTimeout = 5_000
                sockets += socket
                val conn = PcConnection(socket)
                conn.connectAsClient(
                    deviceName = "Phone-$i",
                    capabilities = Handshake.Capability.CONTROL_P2A or Handshake.Capability.VIDEO_H264,
                )
                val auth = conn.authorize("dev-hub-$i", code, timeoutMs = 5_000)
                assertTrue("auth device $i should pass: ${auth.reason}", auth.accepted)
                connections += conn
            }
            assertTrue("both devices should enter hub", connected.await(3, TimeUnit.SECONDS))
            assertEquals(setOf("dev-hub-1", "dev-hub-2"), incoming.keys)
            incoming.values.forEach { transport ->
                assertTrue(transport.peerCapabilities and Handshake.Capability.CONTROL_P2A != 0)
                assertTrue("encrypted handshake must report secure", transport.secure)
            }
            for (descriptor in descriptors.values) {
                // 入站终端必须标 INBOUND（PC 不可回拨），且加密会话不得被误标明文受限。
                assertEquals(TerminalSource.INBOUND, descriptor.source)
                assertTrue("inbound entry must be treated as inbound-only", descriptor.source == TerminalSource.INBOUND)
                assertEquals(TerminalSecurity.SECURE, descriptor.security)
            }

            connections[1].send(Protocol.Frame(Protocol.Type.CONTROL, payload = "route-to-dev-2".toByteArray()))
            assertTrue(controlLatch.await(3, TimeUnit.SECONDS))
            assertEquals("route-to-dev-2", String(control.getValue("dev-hub-2")))
            assertTrue("control for dev-2 must not leak to dev-1", !control.containsKey("dev-hub-1"))

            val transport2 = incoming.getValue("dev-hub-2")
            transport2.applyQuality(StreamQuality(640, 360, 10))
            Thread.sleep(150)
            assertNotNull(transport2)
        } finally {
            incoming.values.forEach { runCatching { it.close() } }
            connections.forEach { runCatching { it.close() } }
            sockets.forEach { runCatching { it.close() } }
            hub.close()
        }
        assertTrue("unexpected hub errors: $errors", errors.none { it.contains("终端握手失败") })
    }

    @Test
    fun plaintextInboundSessionIsMarkedRestricted() {
        val codes = PcPairingCode()
        val code = codes.code()
        val incoming = ConcurrentHashMap<String, AmrcTerminalTransport>()
        val descriptors = ConcurrentHashMap<String, TerminalDescriptor>()
        val connected = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<String>()
        val hub = MultiTerminalReceiveHub(
            port = 0,
            deviceName = "PC-Multi-Plain-Test",
            codes = codes,
            onIncoming = { descriptor, transport ->
                descriptors[descriptor.deviceId] = descriptor
                incoming[descriptor.deviceId] = transport
                connected.countDown()
            },
            onError = { errors += it },
        )
        assertTrue("hub should start", hub.start())
        try {
            Socket("127.0.0.1", hub.listeningPort).use { socket ->
                socket.soTimeout = 5_000
                val input = BufferedInputStream(socket.getInputStream())
                val output = BufferedOutputStream(socket.getOutputStream())
                // 老端/未交换公钥的 HELLO：不带 keyShare，握手后退化为明文会话。
                val hello = Handshake.Hello(
                    Version.MIN_SUPPORTED,
                    Version.CURRENT,
                    Handshake.Capability.CONTROL_P2A or Handshake.Capability.VIDEO_H264,
                    "Phone-Legacy",
                    null,
                    null,
                )
                Protocol.write(output, Protocol.Frame(Protocol.Type.HELLO, payload = hello.encode()))
                val ack = Protocol.read(input, Protocol.HANDSHAKE_MAX_PAYLOAD)
                assertNotNull("hub must answer HELLO", ack)
                assertEquals(Protocol.Type.HELLO_ACK, ack!!.type)

                Protocol.write(output, Protocol.Frame(Protocol.Type.AUTH, payload = Auth.request("dev-plain-1", code)))
                val result = Protocol.read(input)
                assertNotNull("hub must answer AUTH", result)
                assertEquals(Protocol.Type.AUTH_RESULT, result!!.type)
                assertTrue("plaintext auth should be accepted: ${String(result.payload)}", Auth.parseResult(result.payload).accepted)

                assertTrue("plaintext inbound should reach hub", connected.await(3, TimeUnit.SECONDS))
                val descriptor = descriptors.getValue("dev-plain-1")
                assertEquals(TerminalSource.INBOUND, descriptor.source)
                assertTrue("plaintext session must be restricted: ${descriptor.security}", descriptor.security.plaintext)
                assertTrue(descriptor.security.restricted)
                assertFalse("plaintext transport must not claim secure", incoming.getValue("dev-plain-1").secure)
                Thread.sleep(100)
            }
        } finally {
            incoming.values.forEach { runCatching { it.close() } }
            hub.close()
        }
        assertTrue("unexpected hub errors: $errors", errors.none { it.contains("终端握手失败") })
    }

    @Test
    fun closeAbortsHalfOpenHandshakeSockets() {
        val errors = CopyOnWriteArrayList<String>()
        val hub = MultiTerminalReceiveHub(
            port = 0,
            deviceName = "PC-Multi-Close-Test",
            onIncoming = { _, _ -> },
            onError = { errors += it },
        )
        assertTrue("hub should start", hub.start())
        Socket("127.0.0.1", hub.listeningPort).use { socket ->
            socket.soTimeout = 3_000
            // 连上但不发 HELLO：Hub 侧线程阻塞在握手（soTimeout 30s）。
            Thread.sleep(100)
            hub.close()
            val started = System.currentTimeMillis()
            val read = try {
                socket.getInputStream().read()
            } catch (_: Exception) {
                -1
            }
            assertEquals("hub.close 必须主动关掉握手中的 socket", -1, read)
            assertTrue("close must not wait for the 30s handshake timeout", System.currentTimeMillis() - started < 2_000)
        }
        assertTrue("closing hub should not report handshake failures: $errors", errors.none { it.contains("终端握手失败") })
    }
}