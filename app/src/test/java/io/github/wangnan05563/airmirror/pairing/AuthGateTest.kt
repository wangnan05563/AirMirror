package io.github.wangnan05563.airmirror.pairing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 授权门禁：把「投屏码 / 扫码令牌 / 可信列表」三条路径与「同一时刻单会话」「拒绝后静默」
 * 的约束收在一个可测的判定层里（PRD FR-03 + 14.4「未授权设备无法直接上屏」）。
 * T06827：可信免确认只认「这次连接验签通过的公钥与记录一致」，只偷到 deviceId 的设备回落到大屏确认。
 */
class AuthGateTest {

    private var clock = 1_000_000L
    private lateinit var trust: TrustRegistry
    private lateinit var code: CastCode
    private val keyA = "a1".repeat(33)
    private val keyB = "b2".repeat(33)

    private fun gate(autoAllowMillis: Long = 5_000L, vararg codes: Int): AuthGate {
        var index = 0
        code = CastCode(
            now = { clock },
            random = {
                val value = if (index < codes.size) codes[index] else codes[codes.size - 1]
                index++
                value
            },
        )
        trust = TrustRegistry(now = { clock }, autoAllowMillis = autoAllowMillis)
        return AuthGate(trust, code)
    }

    @Test
    fun anUnknownDeviceWithoutCredentialMustBeConfirmedExplicitlyAndNeverAutoAllowed() {
        // T04496 选项1：空凭据的未知设备不再被 5 秒自动放行，必须大屏显式确认；
        // 超时由 ReceiverSession.awaitDecision 退回拒绝，而不是把匿名设备永久写入可信列表。
        val subject = gate(codes = intArrayOf(123_456))
        val verdict = subject.authorize("phone-a", "小明的手机", "") as AuthGate.Verdict.PendingPrompt
        assertEquals(Long.MAX_VALUE, verdict.autoAllowAt)
    }

    @Test
    fun autoAllowNeverFiresForAnAnonymousDeviceEvenWhenEnabled() {
        // 默认 autoAllowMillis=5000 开启时，自动允许也只对递过有效凭据的会话生效；
        // 空凭据设备无论开关如何都不自动放行（T04496 选项1）。
        val subject = gate(autoAllowMillis = 5_000L, codes = intArrayOf(123_456))
        val verdict = subject.authorize("anon", "陌生设备", "") as AuthGate.Verdict.PendingPrompt
        assertEquals(Long.MAX_VALUE, verdict.autoAllowAt)
        // 对照：递了正确投屏码且带设备公钥即时授权，并写入可信列表供后续免码重连
        assertTrue(
            subject.authorize("pad", "p", "123456", deviceKey = keyA) is AuthGate.Verdict.Authorized,
        )
        assertTrue(trust.trusted().any { it.fingerprint == "pad" && it.anchored })
    }

    @Test
    fun aCredentialWithoutDeviceKeyOnlyAuthorizesTheCurrentSessionAndWritesNoTrustRecord() {
        val subject = gate(codes = intArrayOf(123_456))
        assertEquals(
            AuthGate.Verdict.Authorized("临时设备", permanent = false),
            subject.authorize("phone-temp", "临时设备", "123456"),
        )
        assertTrue("无公钥凭据不得写入可信列表", trust.trusted().isEmpty())
        // 本次会话结束后空凭据必须重新走大屏确认，不能借临时授权自动免码。
        trust.releaseSession("phone-temp")
        assertTrue(subject.authorize("phone-temp", "临时设备", "") is AuthGate.Verdict.PendingPrompt)
    }

    @Test
    fun aCredentialWithDifferentKeyDoesNotSilentlyOverwriteAnchoredKey() {
        val subject = gate(codes = intArrayOf(123_456))
        subject.confirm("phone-a", "小明的手机", deviceKey = keyA)
        trust.releaseSession("phone-a")
        val verdict = subject.authorize("phone-a", "小明的手机", "123456", deviceKey = keyB) as AuthGate.Verdict.PendingPrompt
        assertEquals(Long.MAX_VALUE, verdict.autoAllowAt)
        assertEquals(keyB, verdict.deviceKey)
        assertEquals("凭据通过也不能自动覆盖已锚定公钥", keyA, trust.anchoredKey("phone-a"))
        subject.confirm(verdict.deviceId, verdict.deviceName, deviceKey = verdict.deviceKey)
        assertEquals(keyB, trust.anchoredKey("phone-a"))
    }

    @Test
    fun turningAutoAllowOffKeepsThePromptPendingUntilSomeoneAnswers() {
        val subject = gate(autoAllowMillis = 0L, codes = intArrayOf(123_456))
        val verdict = subject.authorize("phone-a", "n", "") as AuthGate.Verdict.PendingPrompt
        assertEquals(Long.MAX_VALUE, verdict.autoAllowAt)
    }

    @Test
    fun aTrustedDeviceConnectsWithoutAnyPrompt() {
        val subject = gate(codes = intArrayOf(123_456))
        subject.confirm("phone-a", "小明的手机", deviceKey = keyA)
        assertEquals(
            AuthGate.Verdict.Authorized("小明的手机", permanent = true),
            subject.authorize("phone-a", "小明的手机", "", deviceKey = keyA),
        )
    }

    @Test
    fun aStolenDeviceIdWithoutItsKeyFallsBackToTheBigScreenPrompt() {
        // T06827 复现脚本：已信任设备的 deviceId 从二维码截图/日志里漏出去，拿它直连不再免确认
        val subject = gate(codes = intArrayOf(123_456))
        subject.confirm("phone-a", "小明的手机", deviceKey = keyA)
        val verdict = subject.authorize("phone-a", "小明的手机", "") as AuthGate.Verdict.PendingPrompt
        assertEquals("", verdict.deviceKey)
    }

    @Test
    fun anotherSenderKeyUnderTheSameDeviceIdIsNotTheTrustedDevice() {
        val subject = gate(codes = intArrayOf(123_456))
        subject.confirm("phone-a", "小明的手机", deviceKey = keyA)
        val verdict = subject.authorize("phone-a", "小明的手机", "", deviceKey = keyB) as AuthGate.Verdict.PendingPrompt
        // 确认之后记住的是这次真正连上的那把公钥，原设备的旧记录被替换
        subject.confirm(verdict.deviceId, verdict.deviceName, deviceKey = verdict.deviceKey)
        assertTrue(subject.authorize("phone-a", "小明的手机", "", deviceKey = keyB) is AuthGate.Verdict.Authorized)
        assertTrue(subject.authorize("phone-a", "小明的手机", "", deviceKey = keyA) is AuthGate.Verdict.PendingPrompt)
    }

    @Test
    fun confirmingWithoutAnIdentityStillRecordsNoAnchor() {
        val subject = gate(codes = intArrayOf(123_456))
        subject.confirm("pad", "访客平板")
        assertTrue(trust.trusted().single().anchored.not())
        assertTrue(subject.authorize("pad", "访客平板", "") is AuthGate.Verdict.PendingPrompt)
    }

    @Test
    fun aCorrectCastCodeGrantsPersistentTrustAndAllowsKeyedReconnect() {
        val subject = gate(codes = intArrayOf(123_456))
        val key = "c3".repeat(33)
        assertEquals(
            AuthGate.Verdict.Authorized("小明的手机", permanent = true),
            subject.authorize("phone-b", "小明的手机", "123456", deviceKey = key),
        )
        val record = trust.trusted().single()
        assertEquals("phone-b", record.fingerprint)
        assertTrue(record.anchored)
        assertEquals("phone-b", trust.active())
        // 同一台设备（deviceKey 一致）后续空凭据可免确认直接授权
        assertEquals(
            AuthGate.Verdict.Authorized("小明的手机", permanent = true),
            subject.authorize("phone-b", "小明的手机", "", deviceKey = key),
        )
    }

    @Test
    fun aScannedTokenIsAcceptedOnceAndJoinsTheTrustedList() {
        val subject = gate(codes = intArrayOf(123_456))
        val token = code.token()
        assertEquals(
            AuthGate.Verdict.Authorized("平板", permanent = true),
            subject.authorize("pad", "平板", token, deviceKey = keyA),
        )
        assertTrue(trust.trusted().any { it.fingerprint == "pad" && it.anchored })
        assertEquals(
            AuthGate.Verdict.Rejected(AuthGate.Refused.ALREADY_USED, 0),
            subject.authorize("pad", "平板", token, deviceKey = keyA),
        )
    }

    @Test
    fun wrongCodesBurnAttemptsAndTheFifthLocksTheCode() {
        val subject = gate(codes = intArrayOf(123_456))
        repeat(4) {
            val rejected = subject.authorize("phone-d", "n", "000000") as AuthGate.Verdict.Rejected
            assertEquals(AuthGate.Refused.INVALID_CODE, rejected.reason)
        }
        val fifth = subject.authorize("phone-d", "n", "000000") as AuthGate.Verdict.Rejected
        assertEquals(AuthGate.Refused.TOO_MANY_ATTEMPTS, fifth.reason)
        assertEquals(60, fifth.secondsLeft)
        // 锁定期内连正确的码也不放行
        assertEquals(
            AuthGate.Refused.TOO_MANY_ATTEMPTS,
            (subject.authorize("phone-d", "n", "123456") as AuthGate.Verdict.Rejected).reason,
        )
        clock += 60_000
        assertTrue(subject.authorize("phone-d", "n", "") is AuthGate.Verdict.PendingPrompt)
    }

    @Test
    fun malformedInputNeverBurnsAnAttempt() {
        val subject = gate(codes = intArrayOf(123_456))
        repeat(6) {
            assertEquals(
                AuthGate.Refused.INVALID_CODE,
                (subject.authorize("phone-e", "n", "42") as AuthGate.Verdict.Rejected).reason,
            )
        }
        assertTrue(subject.authorize("phone-e", "n", "123456") is AuthGate.Verdict.Authorized)
    }

    @Test
    fun aWellFormedButWrongTokenDoesBurnAttempts() {
        // 伪造得像扫码得来的令牌要计入限流，否则刷二维码可以无限试
        val subject = gate(codes = intArrayOf(123_456))
        val fake = "0123456789abcdef"
        repeat(4) {
            assertEquals(
                AuthGate.Refused.INVALID_CODE,
                (subject.authorize("pad", "p", fake) as AuthGate.Verdict.Rejected).reason,
            )
        }
        assertEquals(
            AuthGate.Refused.TOO_MANY_ATTEMPTS,
            (subject.authorize("pad", "p", fake) as AuthGate.Verdict.Rejected).reason,
        )
    }

    @Test
    fun onlyOneDeviceMayCastAtATimeAndTheSecondValidOneMayAskToTakeOver() {
        val subject = gate(codes = intArrayOf(123_456, 654_321))
        assertTrue(subject.authorize("phone-a", "a", "123456", deviceKey = keyA) is AuthGate.Verdict.Authorized)
        val verdict = subject.authorize("phone-b", "b", "654321", deviceKey = keyB) as AuthGate.Verdict.TakeoverRequired
        assertEquals("phone-b", verdict.deviceId)
        assertEquals("b", verdict.deviceName)
        assertEquals(true, verdict.permanent)
        // 原会话未释放前不允许强插
        assertEquals("phone-a", trust.active())
        assertEquals(null, subject.promote("phone-b", "b", permanent = true))
        trust.releaseSession("phone-a")
        assertEquals(
            AuthGate.Verdict.Authorized("b", permanent = true),
            subject.promote("phone-b", "b", permanent = true),
        )
        assertEquals("phone-b", trust.active())
    }

    @Test
    fun aTrustedDeviceCanRequestTakeoverToo() {
        val subject = gate(codes = intArrayOf(123_456))
        subject.confirm("phone-a", "a", deviceKey = keyA)
        subject.confirm("phone-b", "b", deviceKey = keyB)
        trust.acquireSession("phone-a")
        val verdict = subject.authorize("phone-b", "b", "", deviceKey = keyB) as AuthGate.Verdict.TakeoverRequired
        assertEquals(true, verdict.permanent)
        trust.releaseSession("phone-a")
        assertEquals(
            AuthGate.Verdict.Authorized("b", permanent = true),
            subject.promote("phone-b", "b", permanent = true),
        )
    }

    @Test
    fun anUnauthenticatedDeviceStillCannotAskToTakeOver() {
        val subject = gate(codes = intArrayOf(123_456))
        assertTrue(subject.authorize("phone-a", "a", "123456") is AuthGate.Verdict.Authorized)
        // 既没有有效凭据也不在可信列表：只能被拒，不能向当前发送端申请接管
        assertEquals(
            AuthGate.Refused.SESSION_BUSY,
            (subject.authorize("phone-c", "c", "") as AuthGate.Verdict.Rejected).reason,
        )
    }

    @Test
    fun aDeclinedDeviceIsPromptedAgainImmediately() {
        val subject = gate(codes = intArrayOf(123_456))
        subject.decline("phone-f")
        assertTrue(
            "T09201：拒绝后立即再次投屏应重新弹出授权确认",
            subject.authorize("phone-f", "f", "") is AuthGate.Verdict.PendingPrompt,
        )
    }

    @Test
    fun aDeclinedDeviceReconnectsThroughNormalCredentialFlow() {
        val subject = gate(codes = intArrayOf(123_456))
        subject.decline("phone-g")
        assertTrue(
            "拒绝不写入静默期，重新输入有效投屏码仍按一次性授权放行",
            subject.authorize("phone-g", "g", "123456") is AuthGate.Verdict.Authorized,
        )
    }

    @Test
    fun aDeviceWithoutAnIdIsStillTrackedSoThePromptCanAddressIt() {
        val subject = gate(codes = intArrayOf(123_456))
        val verdict = subject.authorize("", "陌生设备", "  ") as AuthGate.Verdict.PendingPrompt
        assertEquals("unknown", verdict.deviceId)
        assertEquals("陌生设备", verdict.deviceName)
    }
}
