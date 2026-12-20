package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.PcConnection
import io.github.wangnan05563.airmirror.pc.receiver.PcPairingCode
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
        val connected = CountDownLatch(2)
        val control = ConcurrentHashMap<String, ByteArray>()
        val controlLatch = CountDownLatch(1)
        val errors = CopyOnWriteArrayList<String>()
        val hub = MultiTerminalReceiveHub(
            port = 0,
            deviceName = "PC-Multi-Test",
            codes = codes,
            onIncoming = { descriptor, transport ->
                incoming[descriptor.deviceId] = transport
                connected.countDown()
            },
            onError = { errors += it },
        )
        hub.onPeerControl = { deviceId, payload ->
            control[deviceId] = payload
            controlLatch.countDown()
        }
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
}