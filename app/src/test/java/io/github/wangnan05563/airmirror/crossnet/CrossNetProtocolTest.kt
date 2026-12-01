package io.github.wangnan05563.airmirror.crossnet

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class CrossNetProtocolTest {

    @Test
    fun `MATCH 不带会话 id 也能回环 码哈希只有 8 字节`() {
        val hash = CrossNetProtocol.codeHash("123456")
        assertEquals(CrossNetProtocol.CODE_HASH_BYTES, hash.size)
        val message = CrossNetProtocol.Message(
            type = CrossNetProtocol.Type.MATCH,
            role = CrossNetProtocol.Role.SENDER,
            codeHash = hash,
        )
        val decoded = CrossNetProtocol.decode(CrossNetProtocol.encode(message))
        assertEquals(message, decoded)
        assertArrayEquals(hash, decoded.codeHash)
    }

    @Test
    fun `MATCHED 必须带会话 id 候选按原顺序回环`() {
        val session = CrossNetProtocol.newSessionId()
        assertEquals(32, session.length)
        assertTrue(session.all { it in '0'..'9' || it in 'a'..'f' })
        val candidates = listOf(
            CrossNetProtocol.Candidate("192.168.1.5", 41523, CrossNetProtocol.CandidateKind.HOST, 0),
            CrossNetProtocol.Candidate("203.0.113.9", 51234, CrossNetProtocol.CandidateKind.SRFLX, 1),
        )
        val message = CrossNetProtocol.Message(
            type = CrossNetProtocol.Type.CANDIDATES,
            role = CrossNetProtocol.Role.RECEIVER,
            sessionId = session,
            candidates = candidates,
        )
        val decoded = CrossNetProtocol.decode(CrossNetProtocol.encode(message))
        assertEquals(message, decoded)
        assertEquals(candidates, decoded.candidates)
    }

    @Test
    fun `ABORT 带原因码 其它消息不带原因`() {
        val message = CrossNetProtocol.Message(
            type = CrossNetProtocol.Type.ABORT,
            role = CrossNetProtocol.Role.RECEIVER,
            sessionId = CrossNetProtocol.newSessionId(),
            reason = FailureReason.SYMMETRIC_NAT,
        )
        assertEquals(FailureReason.SYMMETRIC_NAT, CrossNetProtocol.decode(CrossNetProtocol.encode(message)).reason)
        assertNull(
            CrossNetProtocol.decode(
                CrossNetProtocol.encode(
                    CrossNetProtocol.Message(
                        CrossNetProtocol.Type.READY,
                        CrossNetProtocol.Role.SENDER,
                        CrossNetProtocol.newSessionId(),
                    ),
                ),
            ).reason,
        )
    }

    @Test
    fun `非 MATCH 消息缺会话 id 直接拒绝`() {
        val message = CrossNetProtocol.Message(
            type = CrossNetProtocol.Type.CANDIDATES,
            role = CrossNetProtocol.Role.SENDER,
        )
        try {
            CrossNetProtocol.encode(message)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("session"))
        }
    }

    @Test
    fun `坏 magic 版本与非法候选地址都拒绝`() {
        val good = CrossNetProtocol.encode(
            CrossNetProtocol.Message(
                type = CrossNetProtocol.Type.MATCH,
                role = CrossNetProtocol.Role.SENDER,
                codeHash = CrossNetProtocol.codeHash("123456"),
            ),
        )
        val badMagic = good.copyOf()
        badMagic[0] = 0x00
        try {
            CrossNetProtocol.decode(badMagic)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("magic"))
        }
        val badVersion = good.copyOf()
        badVersion[4] = 2
        try {
            CrossNetProtocol.decode(badVersion)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("version"))
        }
        try {
            CrossNetProtocol.Candidate("not-an-ip", 41523)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            Unit
        }
        try {
            CrossNetProtocol.Candidate("192.168.1.5", 0)
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            Unit
        }
    }

    @Test
    fun `候选数量上限 8 条`() {
        val many = (1..9).map {
            CrossNetProtocol.Candidate("192.168.1.$it", 41523)
        }
        try {
            CrossNetProtocol.encode(
                CrossNetProtocol.Message(
                    CrossNetProtocol.Type.CANDIDATES,
                    CrossNetProtocol.Role.SENDER,
                    CrossNetProtocol.newSessionId(),
                    candidates = many,
                ),
            )
            throw AssertionError("expected IllegalArgumentException")
        } catch (expected: IllegalArgumentException) {
            assertTrue(expected.message.orEmpty().contains("candidates"))
        }
    }

    @Test
    fun `打洞包回环 错密钥与坏包都解不开`() {
        val session = CrossNetProtocol.newSessionId()
        val key = PunchWire.newKey("123456", session)
        val packet = PunchWire.encode(session, CrossNetProtocol.Role.SENDER, false, key)
        val decoded = PunchWire.decode(packet, key)
        assertNotNull(decoded)
        assertEquals(session, decoded!!.sessionId)
        assertEquals(CrossNetProtocol.Role.SENDER, decoded.role)
        assertFalse(decoded.ack)
        assertNull(PunchWire.decode(packet, PunchWire.newKey("654321", session)))
        assertNull(PunchWire.decode(packet.copyOf().also { it[4] = 2 }, key))
        assertNull(PunchWire.decode(packet.copyOf(packet.size - 1), key))
    }

    /**
     * T06828：探针密钥必须吃本会话的 sessionId。
     * 只用码派生的话，抓到任意一个探针就能拿 10^6 个码整表穷举，且这张表一次算完永久可用。
     */
    @Test
    fun `打洞密钥按会话独立 换会话即解不开`() {
        val left = CrossNetProtocol.newSessionId()
        val right = CrossNetProtocol.newSessionId()
        val packet = PunchWire.encode(left, CrossNetProtocol.Role.SENDER, false, PunchWire.newKey("123456", left))
        assertNotNull(PunchWire.decode(packet, PunchWire.newKey("123456", left)))
        assertNull(PunchWire.decode(packet, PunchWire.newKey("123456", right)))
    }

    /**
     * T06829：探针令牌必须吃时效档位。
     * 打洞靠同一个包反复发才撞得开 NAT，所以这里不能像媒体帧那样按密文身份去重；
     * 改成按档位生效：容差窗口内原样重放仍然算数，越窗即作废。
     */
    @Test
    fun `打洞令牌绑时效档位 越窗的重放包作废`() {
        val session = CrossNetProtocol.newSessionId()
        val key = PunchWire.newKey("123456", session)
        val slot = 777_777L
        val packet = PunchWire.encode(session, CrossNetProtocol.Role.SENDER, false, key, slot)

        for (offset in -PunchWire.SLOT_TOLERANCE..PunchWire.SLOT_TOLERANCE) {
            val decoded = PunchWire.decode(packet, key, slot + offset)
            assertNotNull("档位差 $offset 在容差内应放行", decoded)
            assertEquals(slot, decoded!!.slot)
        }
        assertNull(PunchWire.decode(packet, key, slot + PunchWire.SLOT_TOLERANCE + 1))
        assertNull(PunchWire.decode(packet, key, slot - PunchWire.SLOT_TOLERANCE - 1))
    }

    @Test
    fun `同档位内重复探针字节一致 换档即换令牌`() {
        val session = CrossNetProtocol.newSessionId()
        val key = PunchWire.newKey("123456", session)
        val same = PunchWire.encode(session, CrossNetProtocol.Role.SENDER, false, key, 10L)
        assertEquals(same.toList(), PunchWire.encode(session, CrossNetProtocol.Role.SENDER, false, key, 10L).toList())
        assertNotEquals(same.toList(), PunchWire.encode(session, CrossNetProtocol.Role.SENDER, false, key, 11L).toList())
        assertNotEquals(same.toList(), PunchWire.encode(session, CrossNetProtocol.Role.SENDER, true, key, 10L).toList())
        assertEquals(PunchWire.PACKET_SIZE, same.size)
    }

    @Test
    fun `时效档位按秒推进 负数向下取整`() {
        assertEquals(0L, PunchWire.currentSlot(0L))
        assertEquals(1L, PunchWire.currentSlot(PunchWire.SLOT_SECONDS * 1000L))
        assertEquals(PunchWire.SLOT_SECONDS - 1L, PunchWire.currentSlot(PunchWire.SLOT_SECONDS * 1000L * PunchWire.SLOT_SECONDS - 1L))
        assertEquals(-1L, PunchWire.currentSlot(-1L))
    }

    @Test
    fun `同网段判定与分流`() {
        assertTrue(Subnet.sameSubnet("192.168.1.5", "192.168.1.9", 24))
        assertFalse(Subnet.sameSubnet("192.168.1.5", "192.168.2.9", 24))
        assertTrue(Subnet.sameSubnet("10.0.0.5", "10.0.0.9", 8))
        assertFalse(Subnet.sameSubnet("10.1.0.5", "172.16.0.9", 8))
        // /28 下 .5 与 .20 不在同一段，避免把跨网误判成同网
        assertFalse(Subnet.sameSubnet("192.168.1.5", "192.168.1.20", 28))
        assertFalse(Subnet.sameSubnet("not-an-ip", "192.168.1.5", 24))
        assertEquals(CrossNetPlanner.Route.LOCAL_DIRECT, CrossNetPlanner.route("192.168.1.5", "192.168.1.9"))
        assertEquals(CrossNetPlanner.Route.SIGNALING, CrossNetPlanner.route("192.168.1.5", "192.168.2.9"))
    }

    @Test
    fun `码哈希只随投屏码变化`() {
        assertArrayEquals(CrossNetProtocol.codeHash("123456"), CrossNetProtocol.codeHash("123456"))
        assertFalse(CrossNetProtocol.codeHash("123456").contentEquals(CrossNetProtocol.codeHash("123457")))
    }

    /**
     * T06828 项②：旧口径是 `SHA-256("AMCX-CODE/v1|码")` 前 8 字节，10^6 个码一次哈希就能建表。
     * 新口径必须是慢派生，且明确不再是裸哈希 —— 信令服务被拖库时，拿这张表反推投屏码要付 10^6 × 轮数。
     */
    @Test
    fun `码哈希不是裸SHA256`() {
        val legacy = MessageDigest.getInstance("SHA-256")
            .digest("AMCX-CODE/v1|123456".toByteArray(Charsets.UTF_8))
            .copyOf(CrossNetProtocol.CODE_HASH_BYTES)
        assertFalse(
            "码哈希仍走单次 SHA-256，信令侧可整表穷举",
            CrossNetProtocol.codeHash("123456").contentEquals(legacy),
        )
    }
}
