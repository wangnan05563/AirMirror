package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T06827 身份锚原语：持有私钥才是「那台已信任设备」的证明。
 * 挑战必须绑定本次握手的双方临时公钥，否则偷到 deviceId 或抓一条旧 AUTH 重放就能冒充。
 */
class DeviceIdentityTest {

    private val deviceId = "pc-3f2a1b9c"

    /** 一次真实连接的三要素：发送端长期密钥、本次连接算出的挑战、登记在大屏上的公钥。 */
    private class Session(val key: DeviceIdentity.Key, val challenge: ByteArray) {
        val anchored: ByteArray get() = key.publicSpki
    }

    private fun session(id: String = deviceId): Session {
        val key = DeviceIdentity.generate()
        val client = KeyExchange.generate().publicSpki
        val server = KeyExchange.generate().publicSpki
        return Session(key, DeviceIdentity.challenge(id, client, server))
    }

    @Test
    fun honestSenderProofVerifiesOnTheReceiverSide() {
        val session = session()
        val proof = DeviceIdentity.sign(session.key, session.challenge)
        assertTrue("签名尺寸要塞得进 AUTH 载荷：${proof.size}B", proof.size <= DeviceIdentity.MAX_PROOF_BYTES)
        assertTrue(DeviceIdentity.verify(session.anchored, session.challenge, proof))
    }

    @Test
    fun generatedKeyIsAUsableP256PairWithinTheFrameLimit() {
        val key = DeviceIdentity.generate()
        assertTrue("SPKI 要能进握手帧：${key.publicSpki.size}B", key.publicSpki.size <= DeviceIdentity.MAX_KEY_BYTES)
        assertEquals("EC", KeyExchange.decodePublic(key.publicSpki).algorithm)
        // 重建私钥后仍能对同一挑战签出可验的签名（发送端持久化的是字节，不是对象）
        val rebuilt = DeviceIdentity.Key(key.privatePkcs8, key.publicSpki)
        val challenge = DeviceIdentity.challenge(deviceId, key.publicSpki, key.publicSpki)
        assertTrue(DeviceIdentity.verify(key.publicSpki, challenge, DeviceIdentity.sign(rebuilt, challenge)))
    }

    @Test
    fun challengeChangesWhenAnyParticipantChanges() {
        val client = KeyExchange.generate().publicSpki
        val server = KeyExchange.generate().publicSpki
        val base = DeviceIdentity.challenge(deviceId, client, server)
        assertEquals(32, base.size)
        assertNotEquals(base.toList(), DeviceIdentity.challenge("other-id", client, server).toList())
        assertNotEquals(base.toList(), DeviceIdentity.challenge(deviceId, KeyExchange.generate().publicSpki, server).toList())
        assertNotEquals(base.toList(), DeviceIdentity.challenge(deviceId, client, KeyExchange.generate().publicSpki).toList())
        // 两端各自算：定序一致就必然同值
        assertEquals(base.toList(), DeviceIdentity.challenge(deviceId, client, server).toList())
    }

    @Test
    fun replayingAnOldProofToANewConnectionIsRefused() {
        // 抓包重放：deviceId 与签名照抄，但新连接的临时公钥不同 → 挑战不同 → 验不过
        val session = session()
        val replay = DeviceIdentity.sign(session.key, session.challenge)
        assertTrue(DeviceIdentity.verify(session.anchored, session.challenge, replay))
        val fresh = session()
        assertNotEquals(session.challenge.toList(), fresh.challenge.toList())
        assertFalse("旧 AUTH 在新连接上必须验不过", DeviceIdentity.verify(session.anchored, fresh.challenge, replay))
    }

    @Test
    fun proofSignedForAnotherDeviceIdDoesNotClaimThisOne() {
        val session = session()
        val forOther = DeviceIdentity.sign(session.key, DeviceIdentity.challenge("victim-phone", session.anchored, session.anchored))
        assertFalse(DeviceIdentity.verify(session.anchored, session.challenge, forOther))
    }

    @Test
    fun anotherSendersKeyIsNotTheAnchoredDevice() {
        val trusted = session()
        val imposter = DeviceIdentity.generate()
        val proof = DeviceIdentity.sign(imposter, trusted.challenge)
        assertFalse("换了私钥就不能冒领已信任记录", DeviceIdentity.verify(trusted.anchored, trusted.challenge, proof))
        // 反向：大屏若误存了冒充者的公钥，原设备的签名同样验不过
        assertFalse(DeviceIdentity.verify(imposter.publicSpki, trusted.challenge, DeviceIdentity.sign(trusted.key, trusted.challenge)))
    }

    @Test
    fun verifyNeverThrowsOnAttackerControlledBytes() {
        val session = session()
        val good = DeviceIdentity.sign(session.key, session.challenge)
        assertFalse(DeviceIdentity.verify(ByteArray(0), session.challenge, good))
        assertFalse(DeviceIdentity.verify(ByteArray(4) { 7 }, session.challenge, good))
        assertFalse(DeviceIdentity.verify(ByteArray(DeviceIdentity.MAX_KEY_BYTES + 1), session.challenge, good))
        assertFalse(DeviceIdentity.verify(session.anchored, session.challenge, ByteArray(0)))
        assertFalse(DeviceIdentity.verify(session.anchored, session.challenge, ByteArray(DeviceIdentity.MAX_PROOF_BYTES + 1)))
        assertFalse(DeviceIdentity.verify(session.anchored, session.challenge, ByteArray(48) { 3 }))
        assertFalse(DeviceIdentity.verify(session.anchored, ByteArray(0), good))
        assertFalse(DeviceIdentity.verify(session.anchored, ByteArray(32) { 1 }, good))
    }

    @Test
    fun flippingOneProofByteBreaksVerification() {
        val session = session()
        val proof = DeviceIdentity.sign(session.key, session.challenge)
        val middle = proof.size / 2
        proof[middle] = (proof[middle].toInt() xor 0x01).toByte()
        assertFalse(DeviceIdentity.verify(session.anchored, session.challenge, proof))
    }

    @Test
    fun hexEncodingRoundTripsAndRejectsGarbage() {
        val bytes = ByteArray(91) { (it * 7 and 0xFF).toByte() }
        val hex = DeviceIdentity.toHex(bytes)
        assertEquals(182, hex.length)
        assertEquals(bytes.toList(), DeviceIdentity.fromHex(hex)?.toList())
        assertEquals("00ff10", DeviceIdentity.toHex(byteArrayOf(0, -1, 16)))
        assertNull(DeviceIdentity.fromHex(""))
        assertNull(DeviceIdentity.fromHex("abc"))
        assertNull(DeviceIdentity.fromHex("zz"))
        assertNull(DeviceIdentity.fromHex("a1b "))
    }
}
