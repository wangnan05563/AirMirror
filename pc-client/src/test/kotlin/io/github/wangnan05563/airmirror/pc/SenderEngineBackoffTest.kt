package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.Auth
import io.github.wangnan05563.airmirror.protocol.Handshake
import io.github.wangnan05563.airmirror.protocol.KeyExchange
import io.github.wangnan05563.airmirror.protocol.MediaCipher
import io.github.wangnan05563.airmirror.protocol.Protocol
import io.github.wangnan05563.airmirror.protocol.Version
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T06893：接收端静默窗期间的重连节奏。
 *
 * 复现实测（AVD，2026-12-02）证明发送端进程并不会「9 次后永久退出」，真实缺陷是
 * 恒定 3 秒死循环把限流静默窗打成网络断，既无退避也无可诊断原因。
 */
class SenderEngineBackoffTest {

    @Test
    fun shedBackoffGrowsThenCaps() {
        assertEquals(3_000L, SenderEngine.reconnectDelayMs(1))
        assertEquals(6_000L, SenderEngine.reconnectDelayMs(2))
        assertEquals(12_000L, SenderEngine.reconnectDelayMs(3))
        assertEquals(15_000L, SenderEngine.reconnectDelayMs(4))
        assertEquals("退避必须封顶，不能无限指数增长", 15_000L, SenderEngine.reconnectDelayMs(30))
    }

    @Test
    fun nonShedFailureKeepsBaseInterval() {
        assertEquals("网络断不是限流，不该退避", 3_000L, SenderEngine.reconnectDelayMs(0))
    }

    @Test
    fun senderBacksOffWhenReceiverClosesDuringHandshake() {
        val server = ServerSocket(0)
        val statuses = CopyOnWriteArrayList<String>()
        val acceptor = Thread {
            runCatching {
                while (!server.isClosed) {
                    // 连上就关：这是接收端限流（静默窗）在发送端侧的唯一可见形态
                    runCatching { server.accept().close() }
                }
            }
        }.apply { isDaemon = true; start() }

        val sender = SenderEngine(
            SenderEngine.Config("127.0.0.1", server.localPort, "246813", "PC-Backoff", 320, 180, 5),
            onStatus = { statuses += it },
        )
        try {
            sender.start()
            // 3s + 6s 之后第三次被挡下才会打出退避提示，留 12 秒观察窗
            val deadline = System.currentTimeMillis() + 12_000
            while (System.currentTimeMillis() < deadline && statuses.none { it.contains("疑似被接收端限流") }) {
                Thread.sleep(500)
            }
            sender.stop()
            val seen = statuses.mapNotNull { Regex("(\\d+) 秒后重连").find(it)?.groupValues?.get(1)?.toLongOrNull() }
            assertTrue("应至少记录到两次重连间隔：$statuses", seen.size >= 2)
            assertTrue("被静默窗连续挡下后必须出现大于 3 秒的退避，实测=$seen", seen.maxOrNull()!! > 3L)
            assertTrue(
                "退避后必须说清是限流而不是网络断：$statuses",
                statuses.any { it.contains("疑似被接收端限流") },
            )
        } finally {
            runCatching { server.close() }
            acceptor.join(2_000)
        }
    }

    /**
     * 原单前提「预算用尽后永久放弃」的正面否证：静默窗期间被连续挡下，
     * 窗口一过发送端必须自己重新握手并拿到授权，不需要人工重启。
     */
    @Test
    fun recoversByItselfOnceReceiverStopsShedding() {
        val code = "135790"
        val server = ServerSocket(0)
        val authed = CountDownLatch(1)
        val holdSession = CountDownLatch(1)
        val failure = AtomicReference<Throwable>()
        val statuses = CopyOnWriteArrayList<String>()
        var shedRounds = 0

        val receiver = Thread {
            try {
                while (shedRounds < 2) {
                    shedRounds++
                    server.accept().use { socket ->
                        // 读掉 HELLO 却不回执：接收端静默窗在发送端侧的唯一可见形状
                        runCatching { Protocol.read(socket.getInputStream(), Protocol.HANDSHAKE_MAX_PAYLOAD) }
                    }
                }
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
                                "ShedRecoveryTV",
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
                    authed.countDown()
                    // 会话保持到用例收尾，避免断言前多出一条「连接中断」干扰退避序列
                    holdSession.await(15, TimeUnit.SECONDS)
                }
            } catch (t: Throwable) {
                failure.set(t)
            }
        }.apply { isDaemon = true; start() }

        val sender = SenderEngine(
            SenderEngine.Config("127.0.0.1", server.localPort, code, "PC-Recover", 320, 180, 5),
            onStatus = { statuses += it },
        )
        try {
            sender.start()
            assertTrue("静默窗结束后发送端必须自行恢复授权，状态=$statuses",
                authed.await(25, TimeUnit.SECONDS))
            val delays = statuses.mapNotNull { Regex("(\\d+) 秒后重连").find(it)?.groupValues?.get(1)?.toLongOrNull() }
            assertTrue("静默窗内应看到递增退避：$delays", delays.size >= 2)
            assertEquals("前两次退避必须是 3s、6s：$delays", listOf(3L, 6L), delays.take(2))
            assertTrue("恢复后必须重新完成握手：$statuses", statuses.any { it.contains("握手成功") })
        } finally {
            holdSession.countDown()
            sender.stop()
            runCatching { server.close() }
            receiver.join(3_000)
        }
        failure.get()?.let { throw it }
    }
}
