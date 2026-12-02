package io.github.wangnan05563.airmirror.pairing

import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import androidx.annotation.RequiresApi
import io.github.wangnan05563.airmirror.privacy.Redactor
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * T06832：PIN 快照落盘前过一层 AES/GCM，密钥取自 AndroidKeyStore 且不可导出。
 *
 * 工单原建议「存 HMAC/派生值」，但电视待连接页要跨重启把同一个 PIN 显示出来，摘要不可逆
 * 就没有可展示的原值。可解又不能让读到 xml 的人算出 PIN，只剩密文这一条路：密钥导出不了，
 * 磁盘上就只剩十六进制密文。
 *
 * 失效口径：密钥丢失（换签名、恢复出厂、备份迁移）解不开 → 上层按坏表处理并换新 PIN；
 * 密钥拿不到（API < 23）时 [seal] 返回空串 → 调用方不落盘，宁可不持久化也不写明文。
 */
class PinVault(private val key: () -> SecretKey?) {

    /** 明文快照 → 密文；无密钥或加密失败返回空串，调用方据此放弃落盘。 */
    fun seal(plain: String): String {
        if (plain.isEmpty()) return ""
        val secret = key() ?: return ""
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            // AndroidKeyStore 默认要求随机 IV：加密时不能自带 IV，否则 init 直接抛
            // InvalidAlgorithmParameterException。让 KeyStore 生成，再把 cipher.iv 存进密文头。
            cipher.init(Cipher.ENCRYPT_MODE, secret)
            val iv = cipher.iv
            toHex(iv + cipher.doFinal(plain.toByteArray(Charsets.UTF_8)))
        }.getOrDefault("")
    }

    /** 密文 → 明文快照；解不开返回 null。v1 明文头原样透传，用于老数据迁移。 */
    fun open(blob: String): String? {
        if (blob.isEmpty()) return null
        if (blob.startsWith(PinStateCodec.HEADER)) return blob
        val secret = key() ?: return null
        val bytes = runCatching { fromHex(blob) }.getOrNull() ?: return null
        if (bytes.size <= IV_LENGTH) return null
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(TAG_BITS, bytes, 0, IV_LENGTH))
            String(cipher.doFinal(bytes, IV_LENGTH, bytes.size - IV_LENGTH), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        /** 生产用的默认实现：密钥只存在于 AndroidKeyStore；不同用途用不同别名，互不影响。 */
        fun androidKeystore(alias: String = PinMasterKey.DEFAULT_ALIAS): PinVault =
            PinVault { PinMasterKey.get(alias) }

        private const val IV_LENGTH = 12
        private const val TAG_BITS = 128
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val HEX = "0123456789abcdef"

        internal fun toHex(bytes: ByteArray): String = buildString(bytes.size * 2) {
            for (byte in bytes) {
                append(HEX[(byte.toInt() shr 4) and 0x0f])
                append(HEX[byte.toInt() and 0x0f])
            }
        }

        internal fun fromHex(text: String): ByteArray {
            require(text.length % 2 == 0) { "密文长度必须是偶数个十六进制字符" }
            return ByteArray(text.length / 2) { index ->
                val high = Character.digit(text[index * 2], 16)
                val low = Character.digit(text[index * 2 + 1], 16)
                require(high >= 0 && low >= 0) { "密文含非十六进制字符" }
                ((high shl 4) or low).toByte()
            }
        }
    }
}

/** AndroidKeyStore 里的 PIN 主密钥：首次用到时生成，之后只从密钥库里取，永不导出。 */
object PinMasterKey {
    private const val TAG = "AirMirrorPinVault"
    internal const val DEFAULT_ALIAS = "airmirror-pin-master-key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"

    fun get(alias: String = DEFAULT_ALIAS): SecretKey? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        return runCatching {
            val store = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            (store.getKey(alias, null) as? SecretKey) ?: generate(alias)
        }.onFailure { Log.w(TAG, "keystore key unavailable alias=$alias: ${Redactor.throwable(it)}") }.getOrNull()
    }

    @RequiresApi(Build.VERSION_CODES.M)
    private fun generate(alias: String): SecretKey? {
        // 部分厂商 KeyStore 只接受 128 位 AES；256 失败时降一档，仍由系统密钥库托管。
        for (size in intArrayOf(256, 128)) {
            val key = runCatching {
                val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
                generator.init(
                    KeyGenParameterSpec.Builder(
                        alias,
                        KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                    )
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(size)
                        .build(),
                )
                generator.generateKey()
            }.onFailure { Log.w(TAG, "keystore generate failed alias=$alias size=$size: ${Redactor.throwable(it)}") }.getOrNull()
            if (key != null) return key
        }
        return null
    }
}
