package io.github.wangnan05563.airmirror.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AUTH / AUTH_RESULT 载荷编解码：值里的 `=` 与 `&` 必须转义，
 * 否则发送端设备名就能伪造出额外字段或顶掉凭据。
 */
class AuthTest {

    @Test
    fun requestAndResultRoundTrip() {
        val request = Auth.parseRequest(Auth.request("am-1", "123456"))
        assertEquals("am-1", request.deviceId)
        assertEquals("123456", request.credential)

        val accepted = Auth.parseResult(Auth.result(true))
        assertTrue(accepted.accepted)
        assertEquals("", accepted.reason)

        val refused = Auth.parseResult(Auth.result(false, "投屏码不正确"))
        assertFalse(refused.accepted)
        assertEquals("投屏码不正确", refused.reason)
    }

    @Test
    fun separatorsInTheDeviceNameCannotSpoofExtraFields() {
        val request = Auth.parseRequest(Auth.request("id=evil&cred=1", ""))
        assertEquals("id=evil&cred=1", request.deviceId)
        assertEquals("", request.credential)
    }

    @Test
    fun anAbsentCredentialMeansTheTrustedListPath() {
        assertEquals("", Auth.parseRequest(Auth.request("am-1", "")).credential)
    }

    @Test
    fun resumeRequestsAreMarkedAndKeepTheDeviceId() {
        val request = Auth.parseRequest(Auth.request("am-1", "", resume = true))
        assertEquals("am-1", request.deviceId)
        assertEquals("", request.credential)
        assertTrue(request.resume)
    }

    @Test
    fun aNormalRequestIsNotAResume() {
        assertFalse(Auth.parseRequest(Auth.request("am-1", "123456")).resume)
    }

    @Test
    fun aPayloadWithoutTheExpectedKeysDecodesToBlanks() {
        val request = Auth.parseRequest("garbage".toByteArray(Charsets.UTF_8))
        assertEquals("", request.deviceId)
        assertEquals("", request.credential)
        assertFalse(Auth.parseResult("garbage".toByteArray(Charsets.UTF_8)).accepted)
    }

    /** T06827：AUTH 里的 `pk`/`sg` 两列是「我持有这台设备的私钥」的载体，缺一列就等于没带身份。 */
    @Test
    fun anIdentityBearingRequestCarriesAVerifiableProof() {
        val key = DeviceIdentity.generate()
        val challenge = DeviceIdentity.challenge("am-1", KeyExchange.generate().publicSpki, KeyExchange.generate().publicSpki)
        val request = Auth.parseRequest(Auth.request("am-1", "", resume = true, identity = key, challenge = challenge))

        assertTrue(request.resume)
        val identity = request.identity()
        assertNotNull("两列都要能解出来", identity)
        assertEquals(key.publicSpki.toList(), identity!!.first.toList())
        assertTrue("签名必须对得上本次转录", DeviceIdentity.verify(identity.first, challenge, identity.second))
    }

    @Test
    fun aRequestWithoutIdentityOrWithoutChallengeCarriesNoAnchor() {
        assertNull(Auth.parseRequest(Auth.request("am-1", "123456")).identity())
        // 老对端没交换 keyShare：拿不到挑战就按无身份发出，不能凭空签
        assertNull(Auth.parseRequest(Auth.request("am-1", "", identity = DeviceIdentity.generate(), challenge = null)).identity())
        assertNull(Auth.parseRequest(Auth.request("am-1", "", identity = null, challenge = ByteArray(32))).identity())
    }

    @Test
    fun aHalfIdentityIsNotAnIdentity() {
        val key = DeviceIdentity.generate()
        val withKey = String(Auth.request("am-1", "", identity = key, challenge = ByteArray(32)), Charsets.UTF_8)
        assertTrue(withKey.contains("&pk="))
        assertNull(Auth.parseRequest(withKey.substringBefore("&sg=").toByteArray(Charsets.UTF_8)).identity())
        val proofOnly = "id=am-1&cred=&sg=" + DeviceIdentity.toHex(DeviceIdentity.sign(key, ByteArray(32)))
        assertNull(Auth.parseRequest(proofOnly.toByteArray(Charsets.UTF_8)).identity())
        // 形状不对的十六进制（奇数位/非法字符）同样视为没带身份，交由验签层之前的形状检查兜住
        assertNull(Auth.parseRequest("id=am-1&cred=&pk=zz&sg=00".toByteArray(Charsets.UTF_8)).identity())
    }

    @Test
    fun aDeviceNameCannotInjectAnIdentityColumn() {
        val forged = "am-1&pk=00&sg=00"
        val request = Auth.parseRequest(Auth.request(forged, "123456"))
        assertEquals(forged, request.deviceId)
        assertNull("自报的 id 里塞不进 pk/sg 两列", request.identity())
    }
}
