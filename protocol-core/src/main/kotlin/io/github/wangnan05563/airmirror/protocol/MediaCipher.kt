package io.github.wangnan05563.airmirror.protocol

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 媒体帧载荷的 AES-256-GCM 加解密（PRD 8.9「局域网媒体流端到端加密」）。
 *
 * 线上格式：`iv(12) || 密文 || 认证标签(16)`，帧头照旧明文。帧头里的类型、pts 与
 * 关键帧/配置位作为 GCM 的附加认证数据一起进算法，所以中间人改不动「这一帧是什么、
 * 什么时间」——改一个比特就解不开。类型与长度本身仍然可见（PRD 只要求内容不可还原，
 * 要连帧形状都藏住得等 M3 中继那轮一起定口径）。
 *
 * 解不开就当场抛 [ProtocolException]：密钥错或帧被动过手脚时，两端不可能对齐，
 * 让会话断掉走 FS-10 恢复重握手，比继续喂垃圾给解码器诚实。
 *
 * ## 重放（T06829）
 * 改不动不等于只收到一次：中间人把**原样**捕获的一帧再塞回线上，AEAD 会照样解开，
 * 大屏就会把同一帧画面/同一条控制指令再消费一遍。所以接收侧还要判重放。
 *
 * 这里用「密文身份滑动窗口」而不是显式序号：IV 每帧随机且覆盖整帧认证，
 * 同一密钥下**没有两帧密文相同**，密文身份因此就是帧序号——首次出现放行、窗口内再次出现判重放。
 * 好处是不动线格式（已装机的老接收端不受影响），且与抗丢包天然兼容：
 * 不要求 pts 或序号单调，丢多少帧都不影响判决。
 * 窗口按帧数计（[REPLAY_WINDOW] 帧，30fps 约 2 分钟、60fps 约 1 分钟）：
 * 会话密钥每连接派生一次，跨会话的原样重放本来就解不开，窗口不需要覆盖到连接寿命之外。
 * 代价是每帧一次 SHA-256（相对 AES 可忽略）。将来若真要「更早发现乱序」，正解是随协议版本
 * 引入显式单调序号 + 窗口位图，而不是把序号塞进明文帧头。
 */
class MediaCipher(
    key: ByteArray,
    /** 防重放窗口长度（帧数）；仅测试会收窄它，线上用 [REPLAY_WINDOW]。 */
    private val replayWindow: Int = REPLAY_WINDOW,
) {
    private val keySpec = SecretKeySpec(key, "AES")
    private val random = SecureRandom()
    private val digest = MessageDigest.getInstance("SHA-256")

    /** 已放行的密文身份（取摘要前 8 字节）按插入顺序保留最近 [replayWindow] 条。 */
    private val seen = object : LinkedHashMap<Long, Boolean>(replayWindow * 2, 0.75f, false) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Boolean>?): Boolean =
            size > replayWindow
    }

    /** 发送端拿它给帧长上限留出余量 */
    val overhead: Int get() = OVERHEAD

    /**
     * 这一帧密文是否已在窗口内出现过（首次出现顺手登记，返回 false 表示放行）。
     * 只在 [open] 认证通过之后调用：未过 AEAD 的包进不了这张表，
     * 否则任何人拿随机字节就能把窗口刷满、把真帧的防重放能力挤掉。
     */
    fun isReplay(payload: ByteArray): Boolean = synchronized(this) {
        digest.reset()
        val id = ByteBuffer.wrap(digest.digest(payload)).long
        if (seen.containsKey(id)) return@synchronized true
        seen[id] = true
        false
    }

    fun seal(frame: Protocol.Frame): ByteArray {
        val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(associatedData(frame))
        val body = cipher.doFinal(frame.payload)
        return iv + body
    }

    fun open(frame: Protocol.Frame): ByteArray {
        if (frame.payload.size < OVERHEAD) throw Protocol.ProtocolException("encrypted payload too short: ${frame.payload.size}")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(
            Cipher.DECRYPT_MODE,
            keySpec,
            GCMParameterSpec(TAG_BITS, frame.payload, 0, IV_BYTES),
        )
        cipher.updateAAD(associatedData(frame, encryptedHeaderFlags(frame.flags)))
        return try {
            cipher.doFinal(frame.payload, IV_BYTES, frame.payload.size - IV_BYTES)
        } catch (e: Exception) {
            throw Protocol.ProtocolException("media frame did not decrypt: ${e.javaClass.simpleName}")
        }
    }

    /** 加密位自身不参与认证：它只是「这一帧是密文」的路标，两端本来就该一致。 */
    private fun encryptedHeaderFlags(flags: Int) = flags and Protocol.Flags.ENCRYPTED.inv()

    private fun associatedData(frame: Protocol.Frame, flags: Int = encryptedHeaderFlags(frame.flags)): ByteArray {
        val aad = ByteArray(11)
        aad[0] = frame.version.toByte()
        aad[1] = frame.type.code.toByte()
        aad[2] = flags.toByte()
        var pts = frame.ptsUs
        for (i in 10 downTo 3) {
            aad[i] = (pts and 0xFF).toByte()
            pts = pts shr 8
        }
        return aad
    }

    companion object {
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val OVERHEAD = IV_BYTES + TAG_BITS / 8

        /**
         * 防重放的密文窗口（帧数）。取摘要前 8 字节做键，4096 条下生日碰撞约 10^-13 量级，
         * 且撞车后果只是「丢一帧画面」——比为了省一次哈希把窗口做小、把可回放窗口做大划算。
         */
        const val REPLAY_WINDOW = 4096
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
