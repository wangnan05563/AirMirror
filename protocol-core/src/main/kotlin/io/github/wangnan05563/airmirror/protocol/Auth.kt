package io.github.wangnan05563.airmirror.protocol

import io.github.wangnan05563.airmirror.pairing.PairingLink

/**
 * AUTH / AUTH_RESULT 帧的载荷编解码：`k=v&k=v`，值按 [PairingLink] 的转义口径。
 */
object Auth {
    private const val KEY_ID = "id"
    private const val KEY_CRED = "cred"
    private const val KEY_RESUME = "resume"
    private const val KEY_PUB = "pk"
    private const val KEY_PROOF = "sg"
    private const val KEY_OK = "ok"
    private const val KEY_REASON = "reason"

    /** [resume] 为真表示断线后凭设备标识续会（PRD FS-10），不再消耗投屏码。 */
    class Request(
        val deviceId: String,
        val credential: String,
        val resume: Boolean = false,
        /** 发送端长期身份的公钥（十六进制 SPKI）；不带表示这一端还不认识身份锚（T06827） */
        val deviceKey: String = "",
        /** 用 [deviceKey] 对应私钥对本次握手转录的签名（十六进制）；不带表示没有持有证明 */
        val proof: String = "",
    ) {
        /** 解码侧只做形状检查：真不真是签名要在有临时公钥的地方验，这里不装懂。 */
        fun identity(): Pair<ByteArray, ByteArray>? {
            val key = DeviceIdentity.fromHex(deviceKey) ?: return null
            val signature = DeviceIdentity.fromHex(this.proof) ?: return null
            return key to signature
        }
    }

    class Result(val accepted: Boolean, val reason: String)

    /**
     * [identity] 是发送端的长期密钥：传入时这一条 AUTH 自带公钥与持有证明，
     * 让接收端能把 deviceId 认成一个具体的设备，而不是一句自报的话（T06827）。
     * 两端临时公钥由 [challenge] 给：没有可绑的转录（老对端、没交换 keyShare）就递 null，这一条按无身份发出。
     */
    fun request(
        deviceId: String,
        credential: String,
        resume: Boolean = false,
        identity: DeviceIdentity.Key? = null,
        challenge: ByteArray? = null,
    ): ByteArray {
        val base = "$KEY_ID=${PairingLink.escape(deviceId)}&$KEY_CRED=${PairingLink.escape(credential)}"
        val anchored =
            if (identity != null && challenge != null) {
                "&$KEY_PUB=${DeviceIdentity.toHex(identity.publicSpki)}" +
                    "&$KEY_PROOF=${DeviceIdentity.toHex(DeviceIdentity.sign(identity, challenge))}"
            } else {
                ""
            }
        val resumeFlag = if (resume) "&$KEY_RESUME=1" else ""
        return (base + resumeFlag + anchored).toByteArray(Charsets.UTF_8)
    }

    fun result(accepted: Boolean, reason: String = ""): ByteArray =
        "$KEY_OK=${if (accepted) 1 else 0}&$KEY_REASON=${PairingLink.escape(reason)}".toByteArray(Charsets.UTF_8)

    fun parseRequest(payload: ByteArray): Request =
        Request(
            field(payload, KEY_ID),
            field(payload, KEY_CRED),
            field(payload, KEY_RESUME) == "1",
            field(payload, KEY_PUB),
            field(payload, KEY_PROOF),
        )

    fun parseResult(payload: ByteArray): Result =
        Result(field(payload, KEY_OK) == "1", field(payload, KEY_REASON))

    private fun field(payload: ByteArray, key: String): String {
        val text = String(payload, Charsets.UTF_8)
        for (part in text.split('&')) {
            if (part.substringBefore('=') == key) return PairingLink.unescape(part.substringAfter('=', ""))
        }
        return ""
    }
}
