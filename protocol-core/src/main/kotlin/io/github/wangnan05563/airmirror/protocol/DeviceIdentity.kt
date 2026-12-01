package io.github.wangnan05563.airmirror.protocol

import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/**
 * 设备身份锚（T06827）：让「我是某台已信任设备」这句话从自报改成持有证明。
 *
 * 发送端装机时生成一把长期 P-256 密钥，配对那一刻大屏把公钥与 deviceId 一起记进可信列表；
 * 之后每次 AUTH 都要用这把私钥对**本次握手转录**签名。签名覆盖双方临时公钥，因此：
 * - 只偷到 deviceId（二维码截图、日志、备份）的人算不出签名，冒充不了已信任设备；
 * - 抓一条旧 AUTH 原样重放到新连接也没用，新连接的临时公钥不同，转录随之不同（同 [CodeAnchor] 口径）；
 * - 中间人换掉任何一端的公钥，转录就变了，签名立刻验不过。
 *
 * 私钥只在发送端本机，接收端只存公钥；这里不做密钥派生，密钥派生仍归 [KeyExchange] 管。
 */
object DeviceIdentity {
    const val CURVE = "secp256r1"

    /** 计算挑战值时写死的域分隔前缀，避免与其他 HMAC/签名用途串味。 */
    const val SCHEME = "AMRC-ID/v1"

    /** 公钥按十六进制进 AUTH 的 `k=v` 载荷，留出余量挡住离谱长度即可，不是协议上限。 */
    const val MAX_KEY_BYTES = KeyExchange.MAX_PUBLIC_KEY
    const val MAX_PROOF_BYTES = 96

    /** [publicSpki] 是要交给大屏登记的那份；私钥用完即弃不落地由调用方负责。 */
    class Key(val privatePkcs8: ByteArray, val publicSpki: ByteArray) {
        val privateKey: PrivateKey
            get() = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(privatePkcs8))
    }

    fun generate(): Key {
        val generator = KeyPairGenerator.getInstance("EC")
        generator.initialize(ECGenParameterSpec(CURVE))
        val pair = generator.generateKeyPair()
        return Key(pair.private.encoded, pair.public.encoded)
    }

    /**
     * 本次连接的身份挑战：把 deviceId 与这条连接的双方临时公钥一起哈希。
     * 两端各自算出的值必然相同，第三方既没有私钥也不知道临时私钥，伪造不出签名。
     */
    fun challenge(
        deviceId: String,
        clientPublicSpki: ByteArray,
        serverPublicSpki: ByteArray,
    ): ByteArray =
        MessageDigest.getInstance("SHA-256").digest(
            (
                "$SCHEME|$deviceId|" + toHex(clientPublicSpki) + "|" + toHex(serverPublicSpki)
                ).toByteArray(Charsets.UTF_8),
        )

    fun sign(key: Key, challenge: ByteArray): ByteArray {
        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initSign(key.privateKey)
        signature.update(challenge)
        return signature.sign()
    }

    /**
     * 恒不抛：对端递来的公钥与签名都是攻击者可控字节，畸形 DER 只会得到「验不过」，
     * 不能让它把会话线程炸成未预期异常。
     */
    fun verify(
        publicSpki: ByteArray,
        challenge: ByteArray,
        proof: ByteArray,
    ): Boolean = runCatching {
        if (publicSpki.isEmpty() || publicSpki.size > MAX_KEY_BYTES) return false
        if (proof.isEmpty() || proof.size > MAX_PROOF_BYTES) return false
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(KeyExchange.decodePublic(publicSpki))
        verifier.update(challenge)
        verifier.verify(proof)
    }.getOrDefault(false)

    fun toHex(bytes: ByteArray): String {
        val out = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            out.append(HEX[v shr 4]).append(HEX[v and 0x0F])
        }
        return out.toString()
    }

    /** 非法十六进制、奇数长度、空串都返回 null：调用方按「这一端没带身份」处理，不要抛。 */
    fun fromHex(text: String): ByteArray? {
        if (text.isEmpty() || text.length % 2 != 0) return null
        val out = ByteArray(text.length / 2)
        for (i in out.indices) {
            val high = Character.digit(text[i * 2], 16)
            val low = Character.digit(text[i * 2 + 1], 16)
            if (high < 0 || low < 0) return null
            out[i] = ((high shl 4) or low).toByte()
        }
        return out
    }

    private val HEX = "0123456789abcdef".toCharArray()
}
