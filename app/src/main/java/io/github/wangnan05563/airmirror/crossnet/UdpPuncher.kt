package io.github.wangnan05563.airmirror.crossnet

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException

/**
 * UDP 打洞执行器（PRD FS-04 第 4 步）。
 *
 * 两端都向对方的候选地址发包：只要有一侧的包到达，就说明 NAT 上已经开了洞，
 * 收到探针的一方回 ACK 并立即认为通道可用（对方能打到我们，我们也能按来源地址打回去）。
 * 单个 socket 上完成全部收发，避免「探测端口」和「媒体端口」被拆成两条不同的 NAT 映射。
 *
 * 必须在后台线程调用（阻塞式 socket）；调用方负责在结束后关闭 socket。
 * 不使用 41523 媒体端口：发现/打洞与媒体分端口，避免被 8.9 的防滥用闸门记成无效握手。
 */
class UdpPuncher(
    private val socket: DatagramSocket,
    private val sessionId: String,
    private val role: CrossNetProtocol.Role,
    private val credential: String,
    private val now: () -> Long = System::currentTimeMillis,
) {
    data class Result(
        val connected: Boolean,
        val peer: InetSocketAddress?,
        val probes: Int,
        val elapsedMs: Long,
    )

    fun punch(
        peers: List<CrossNetProtocol.Candidate>,
        timeoutMs: Long = 15_000,
        intervalMs: Long = 500,
    ): Result {
        require(peers.isNotEmpty()) { "no punch candidates" }
        require(timeoutMs > 0) { "punch timeout must be positive" }
        require(intervalMs > 0) { "punch interval must be positive" }
        // 密钥一次慢派生（~10 万轮 PBKDF2），探针与 ACK 复用：既不让打洞包变成 CPU 放大器，
        // 也让「码 + 本次 sessionId」的判别式无法跨会话预计算（T06828）。
        // 派生必须在计时之前：否则调用方给的窗口会被 PBKDF2 吃掉，
        // 机器一忙就出现「探针明明到了却没能在超时前读到」（T06832 门禁实测）。
        val key = PunchWire.newKey(credential, sessionId)
        val start = now()
        val deadline = start + timeoutMs
        var lastRound: Long? = null
        var sent = 0

        while (now() < deadline) {
            val current = now()
            if (lastRound == null || current - lastRound >= intervalMs) {
                // 每轮按当前时效档位重发（T06829）：一轮 HMAC 的代价可以忽略，
                // 却让抓到的旧探针越过窗口就打不开洞，而「同一档位内重复发」仍然是原样
                val probe = PunchWire.encode(sessionId, role, false, key, PunchWire.currentSlot(current))
                peers.forEach { candidate ->
                    val packet = runCatching {
                        DatagramPacket(
                            probe,
                            probe.size,
                            InetAddress.getByName(candidate.address),
                            candidate.port,
                        )
                    }.getOrNull() ?: return@forEach
                    runCatching { socket.send(packet) }.onSuccess { sent++ }
                }
                lastRound = current
            }

            val remaining = maxOf(1L, deadline - now())
            val wait = minOf(intervalMs, remaining)
            socket.soTimeout = wait.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
            try {
                val buffer = ByteArray(PunchWire.PACKET_SIZE)
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val reply = PunchWire.decode(packet.data.copyOf(packet.length), key, PunchWire.currentSlot(now())) ?: continue
                if (reply.sessionId != sessionId || reply.role == role) continue
                if (!reply.ack) {
                    val ack = PunchWire.encode(sessionId, role, true, key, PunchWire.currentSlot(now()))
                    runCatching {
                        socket.send(DatagramPacket(ack, ack.size, packet.address, packet.port))
                    }
                }
                return Result(true, InetSocketAddress(packet.address, packet.port), sent, now() - start)
            } catch (e: SocketTimeoutException) {
                // 一个 interval 内没等到包，继续下一轮探测
            } catch (e: java.net.PortUnreachableException) {
                // 对方候选暂时不可达：ICMP 不可达不能被当成「打洞失败」，继续试下一轮
            }
        }
        return Result(false, null, sent, now() - start)
    }
}
