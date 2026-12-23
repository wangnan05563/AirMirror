package io.github.wangnan05563.airmirror.pairing

/**
 * 私有通道上的授权门禁（PRD 14.4「未授权设备无法直接上屏」+ FR-03）。
 *
 * T09230 起，6 位投屏码与扫码令牌首次校验通过后会连同发送端公钥写入可信列表（permanent=true），
 * 同一设备后续空凭据 + 公钥验签即可免确认直连；PIN 仍是一次性临时授权。
 * 发送端在 HELLO 之后必须交一个凭据：6 位投屏码、扫码令牌，或者什么都不交
 * （此时按设备指纹/公钥查可信列表，查不到就走大屏确认）。判定本身不含任何 IO。
 *
 * T06827 起多一个 [deviceKey]：调用方（ReceiverSession）已经用本次握手的临时公钥验过发送端的
 * 持有证明，把**验签通过**的长期公钥（十六进制）递进来。传空即「这一端没证明自己是它」。
 * 验签本身不在这里做——门禁只吃结论，保持可测。
 */
class AuthGate(
    private val trust: TrustRegistry,
    private val code: CastCode,
    private val pin: PinCode? = null,
    private val accessMode: () -> AccessMode = { AccessMode.CONFIRM },
) {
    enum class Refused {
        INVALID_CODE,
        ALREADY_USED,
        TOO_MANY_ATTEMPTS,
        NOT_TRUSTED,
        SESSION_BUSY,
        PIN_REQUIRED,
        PIN_WRONG,
        PIN_LOCKED,
        TRUSTED_ONLY,
    }

    sealed interface Verdict {
        data class Authorized(val deviceName: String, val permanent: Boolean) : Verdict

        /** 需要大屏确认；[autoAllowAt] 为自动放行上限时刻。空凭据会话（未递有效凭据）一律不带自动允许，必须由大屏显式确认（T04496）。[deviceKey] 是这次连接验签通过的长期公钥，确认时随记录一起落盘（T06827）。 */
        data class PendingPrompt(
            val deviceId: String,
            val deviceName: String,
            val autoAllowAt: Long,
            val deviceKey: String = "",
        ) : Verdict

        /**
         * 凭据有效但已有别的设备在投屏（PRD FS-09 步骤 4）：可向当前发送端申请接管，
         * 而不是直接拒绝。未通过凭据的设备只会拿到 [Rejected] + [Refused.SESSION_BUSY]。
         */
        data class TakeoverRequired(
            val deviceId: String,
            val deviceName: String,
            val permanent: Boolean,
        ) : Verdict

        data class Rejected(val reason: Refused, val secondsLeft: Int) : Verdict
    }

    /** 用户在屏幕上点了「允许」或 5 秒无操作后由界面代为调用；[deviceKey] 是这条连接验签通过的公钥。 */
    fun confirm(
        deviceId: String,
        deviceName: String,
        permanent: Boolean = true,
        deviceKey: String = "",
    ): Verdict.Authorized {
        trust.allow(deviceId, deviceName, permanent, deviceKey)
        trust.acquireSession(deviceId)
        return Verdict.Authorized(deviceName, permanent)
    }

    fun decline(deviceId: String) = trust.deny(deviceId)

    /**
     * 当前发送端允许接管后，把活动会话从旧设备换到 [deviceId]。
     * 旧会话必须先释放；仍被占用时返回 null，调用方保留原会话。
     */
    fun promote(deviceId: String, deviceName: String, permanent: Boolean): Verdict.Authorized? =
        if (trust.acquireSession(deviceId)) Verdict.Authorized(deviceName, permanent) else null

    fun authorize(
        deviceId: String,
        deviceName: String,
        credential: String,
        peer: String = "",
        deviceKey: String = "",
    ): Verdict {
        val id = deviceId.ifBlank { "unknown" }
        val cred = credential.trim()
        // T09201：拒绝后不设静默期，同一设备再次连接直接回到正常授权门禁（未知设备重新弹确认）。
        val decision = trust.decide(id, deviceKey)
        when (accessMode()) {
            AccessMode.TRUSTED_ONLY -> {
                // 仅信任设备：连 6 位码/扫码令牌也不放行，避免“换个凭据就绕开白名单”。
                return if (decision.verdict == TrustRegistry.Verdict.TRUSTED) {
                    admit(id, deviceName, permanent = true)
                } else {
                    Verdict.Rejected(Refused.TRUSTED_ONLY, 0)
                }
            }
            AccessMode.PIN -> {
                // 可信设备仍免确认；未知设备只认 4 位 PIN，6 位码与扫码令牌不能绕过 PIN。
                if (decision.verdict == TrustRegistry.Verdict.TRUSTED) {
                    return admit(id, deviceName, permanent = true)
                }
                return authorizeByPin(id, deviceName, cred, peer, deviceKey)
            }
            AccessMode.CONFIRM -> Unit
        }
        if (cred.isNotEmpty()) return authorizeByCode(id, deviceName, cred, deviceKey)
        if (decision.verdict == TrustRegistry.Verdict.TRUSTED) return admit(id, deviceName, permanent = true)
        val held = trust.active()
        if (held != null && held != id) return Verdict.Rejected(Refused.SESSION_BUSY, 0)
        // 走到这里的会话都没有递过有效凭据（有效凭据已在上方 CastCode 分支即时放行）：
        // 按 T04496 裁决选项1，空凭据一律不自动放行，必须由大屏显式确认。5 秒/无人表态的超时
        // 由 ReceiverSession.awaitDecision 退回拒绝（decline），不再把匿名同网设备永久写入可信列表。
        return Verdict.PendingPrompt(id, deviceName, Long.MAX_VALUE, deviceKey)
    }

    /** PIN 模式下的未知设备：只认 4 位 PIN，成功是一次性会话，不写可信列表。 */
    private fun authorizeByPin(
        id: String,
        deviceName: String,
        cred: String,
        peer: String,
        deviceKey: String,
    ): Verdict {
        val subject = pin ?: return Verdict.Rejected(Refused.PIN_REQUIRED, 0)
        if (cred.isEmpty() || !cred.matches(FOUR_DIGITS)) {
            return Verdict.Rejected(Refused.PIN_REQUIRED, 0)
        }
        return when (val outcome = subject.submit(cred, peer)) {
            PinCode.Outcome.Accepted -> {
                trust.allow(id, deviceName, permanent = false, deviceKey)
                admit(id, deviceName, permanent = false)
            }
            is PinCode.Outcome.Locked -> Verdict.Rejected(Refused.PIN_LOCKED, outcome.secondsLeft)
            is PinCode.Outcome.Rejected -> Verdict.Rejected(Refused.PIN_WRONG, 0)
        }
    }

    /** 一次性凭据：6 位码或 16 位令牌，命中即放行但只记本次会话，不写可信列表。 */
    private fun authorizeByCode(
        id: String,
        deviceName: String,
        cred: String,
        deviceKey: String,
    ): Verdict {
        val outcome = when {
            cred.matches(SIX_DIGITS) -> code.submit(cred)
            cred.matches(HEX_TOKEN) -> code.submitToken(cred)
            // 既不是 6 位码也不是 16 位令牌：属输入不合法，按「没输完」处理，不烧校验次数
            else -> return Verdict.Rejected(Refused.INVALID_CODE, 0)
        }
        return when (outcome) {
            CastCode.Outcome.Expired -> Verdict.Rejected(Refused.ALREADY_USED, 0)
            is CastCode.Outcome.Locked -> Verdict.Rejected(Refused.TOO_MANY_ATTEMPTS, outcome.secondsLeft)
            is CastCode.Outcome.Rejected -> if (outcome.remainingAttempts == 0) {
                Verdict.Rejected(Refused.TOO_MANY_ATTEMPTS, 60)
            } else {
                Verdict.Rejected(Refused.INVALID_CODE, 0)
            }
            CastCode.Outcome.Accepted -> {
                // 投屏码/扫码令牌首次授权后写入可信列表（并绑定本次验签通过的设备公钥），
                // 后续同一台设备可免码直连；用户可在接收端「信任列表」中随时撤销。
                trust.allow(id, deviceName, permanent = true, deviceKey)
                admit(id, deviceName, permanent = true)
            }
        }
    }

    /** 占会话成功就授权，被别的设备占着就要求用户在大屏上确认接管。 */
    private fun admit(id: String, deviceName: String, permanent: Boolean): Verdict =
        if (trust.acquireSession(id)) {
            Verdict.Authorized(deviceName, permanent)
        } else {
            Verdict.TakeoverRequired(id, deviceName, permanent)
        }

    private companion object {
        val SIX_DIGITS = Regex("^\\d{6}$")
        val FOUR_DIGITS = Regex("^\\d{4}$")
        val HEX_TOKEN = Regex("^[0-9a-f]{16}$")
    }
}
