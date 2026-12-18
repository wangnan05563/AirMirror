package io.github.wangnan05563.airmirror.protocol

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

/**
 * 握手载荷编解码。双方交换版本区间与能力位，按 [Version.negotiate] 取最高公共版本。
 */
object Handshake {
    object Capability {
        const val VIDEO_H264 = 1 shl 0
        const val AUDIO_AAC = 1 shl 1
        const val TOUCH_INPUT = 1 shl 2

        /**
         * 双向控制能力位（PRD v1.2 §10.3.1）：只有双方都显式声明才允许对应方向的控制。
         * [TOUCH_INPUT] 是旧版兼容位，不能单独作为控制授权依据。
         */
        const val CONTROL_A2P = 1 shl 3
        const val CONTROL_P2A = 1 shl 4

        /**
         * 文件任务能力位（FR-16）：表示本端**支持文件任务**，不代表允许对端访问本端文件。
         * 与控制位完全独立——控制已授权不会带出这个位，反之亦然。
         */
        const val FILE_TRANSFER = 1 shl 5

        /**
         * 文件访问能力位（FR-16）：表示本端已允许对端访问本端共享文件。
         * 只有被访问文件的一端需要声明；PC 作为访问方只声明 [FILE_TRANSFER]，不声明本值。
         * 会话中途关闭开关时不改已发出的握手，但每次文件请求都会再查实时授权。
         */
        const val FILE_ACCESS = 1 shl 6

        /**
         * 文本输入能力位（FR-17）：表示本端**支持**接收对端文本注入，不代表已授权。
         * 与控制位、文件位完全独立——控制已授权不会带出这个位。
         */
        const val TEXT_INPUT = 1 shl 7

        /**
         * 剪贴板同步能力位（FR-17）：表示本端**支持**接收对端剪贴板内容，不代表已授权。
         * 授权位置是发送剪贴板内容的一端；被控端只写不读，不读取系统剪贴板。
         */
        const val CLIPBOARD_SYNC = 1 shl 8

        /**
         * 四期多安卓控制可选同步状态能力位（FR-28 / PRD §6.2）：
         * 被控端声明后，PC 才会发送 `CONTROL sync_state` 更新读屏描述与同步状态；
         * 未声明的老端保持现有单设备提示条，且必须按未知 op 忽略而不报错。
         */
        const val MULTI_SYNC_V1 = 1 shl 9

        /** 旧版安全集合：不包含控制位，避免未实现注入链路的端误报“可被控制”。 */
        const val ALL = VIDEO_H264 or AUDIO_AAC or TOUCH_INPUT

        /** 控制位集合，便于按会话条件拼装声明。 */
        const val CONTROL = CONTROL_A2P or CONTROL_P2A

        /** 本协议已定义的全部能力位（含控制位、文件位、文本/剪贴板与多设备同步位）；仅用于解析/测试，不要直接当生产声明。 */
        const val KNOWN = ALL or CONTROL or FILE_TRANSFER or FILE_ACCESS or TEXT_INPUT or CLIPBOARD_SYNC or MULTI_SYNC_V1
    }

    data class Hello(
        val minVersion: Int,
        val maxVersion: Int,
        val capabilities: Int,
        val deviceName: String,
        /** 本端临时公钥（SPKI DER）；不带表示这一版还不做端到端加密，见 [KeyExchange] */
        val keyShare: ByteArray? = null,
        /** 用投屏码对 [keyShare] 的签名（[CodeAnchor] 身份锚）；不带表示这一端没有码，老接收端也读不懂它 */
        val proof: ByteArray? = null,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Hello) return false
            return minVersion == other.minVersion && maxVersion == other.maxVersion &&
                capabilities == other.capabilities && deviceName == other.deviceName &&
                sameKeyShare(keyShare, other.keyShare) && sameKeyShare(proof, other.proof)
        }

        override fun hashCode(): Int {
            var result = minVersion
            result = 31 * result + maxVersion
            result = 31 * result + capabilities
            result = 31 * result + deviceName.hashCode()
            result = 31 * result + (keyShare?.contentHashCode() ?: 0)
            result = 31 * result + (proof?.contentHashCode() ?: 0)
            return result
        }

        fun encode(): ByteArray = ByteArrayOutputStream().use { bytes ->
            val out = java.io.DataOutputStream(bytes)
            out.writeShort(minVersion)
            out.writeShort(maxVersion)
            out.writeInt(capabilities)
            val name = deviceName.toByteArray(Charsets.UTF_8)
            out.writeShort(name.size)
            out.write(name)
            // 公钥与校验值都追加在末尾：老接收端读到名字就返回，多余字节直接忽略，所以老版本照旧能握手
            keyShare?.let {
                out.writeShort(it.size)
                out.write(it)
                proof?.let { tag ->
                    out.writeShort(tag.size)
                    out.write(tag)
                }
            }
            out.flush()
            bytes.toByteArray()
        }

        companion object {
            fun decode(payload: ByteArray): Hello {
                val input = java.io.DataInputStream(ByteArrayInputStream(payload))
                val min = input.readUnsignedShort()
                val max = input.readUnsignedShort()
                val caps = input.readInt()
                val nameLength = input.readUnsignedShort()
                require(nameLength <= input.available()) { "truncated device name" }
                val nameBytes = ByteArray(nameLength)
                input.readFully(nameBytes)
                val share = keyShare(input)
                return Hello(min, max, caps, String(nameBytes, Charsets.UTF_8), share, if (share == null) null else anchorProof(input))
            }
        }
    }

    /** 名字之后还留着两字节以上才认为带公钥；长度非法一律当作「这一端不懂加密」。 */
    private fun keyShare(input: java.io.DataInputStream): ByteArray? {
        if (input.available() < 2) return null
        val length = input.readUnsignedShort()
        if (length !in 1..KeyExchange.MAX_PUBLIC_KEY || length > input.available()) return null
        val key = ByteArray(length)
        input.readFully(key)
        return key
    }

    /** 公钥之后的两字节+载荷：没有公钥就不可能有校验值，老端的载荷到这里就是尽头。 */
    private fun anchorProof(input: java.io.DataInputStream): ByteArray? {
        if (input.available() < 2) return null
        val length = input.readUnsignedShort()
        if (length !in 1..CodeAnchor.MAX_PROOF || length > input.available()) return null
        val proof = ByteArray(length)
        input.readFully(proof)
        return proof
    }

    data class HelloAck(
        val chosenVersion: Int,
        val capabilities: Int,
        val deviceName: String,
        /** 接收端自己的临时公钥；不带表示这一版还不做端到端加密 */
        val keyShare: ByteArray? = null,
        /** 用同一个投屏码对双方公钥的签名（[CodeAnchor]）；不带表示大屏没有可对的码或对面是老端 */
        val proof: ByteArray? = null,
        /**
         * 服务端自身的完整能力位（不与客户端 HELLO 求交）。
         *
         * [capabilities] 是双方交集，适合判断“双方都支持”的媒体/控制能力；但 FILE_ACCESS
         * 表示服务端单方面的文件访问授权，PC 作为访问方不会声明它，求交后永远为 0。
         * 该字段单独携带服务端原始能力，供访问方判断文件授权。老端不发送时为 0。
         */
        val serverCapabilities: Int = 0,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is HelloAck) return false
            return chosenVersion == other.chosenVersion && capabilities == other.capabilities &&
                deviceName == other.deviceName && sameKeyShare(keyShare, other.keyShare) &&
                sameKeyShare(proof, other.proof) && serverCapabilities == other.serverCapabilities
        }

        override fun hashCode(): Int {
            var result = chosenVersion
            result = 31 * result + capabilities
            result = 31 * result + deviceName.hashCode()
            result = 31 * result + (keyShare?.contentHashCode() ?: 0)
            result = 31 * result + (proof?.contentHashCode() ?: 0)
            result = 31 * result + serverCapabilities
            return result
        }

        fun encode(): ByteArray = ByteArrayOutputStream().use { bytes ->
            val out = java.io.DataOutputStream(bytes)
            out.writeShort(chosenVersion)
            out.writeInt(capabilities)
            val name = deviceName.toByteArray(Charsets.UTF_8)
            out.writeShort(name.size)
            out.write(name)
            keyShare?.let {
                out.writeShort(it.size)
                out.write(it)
                // 即使没有码锚签名也要写零长度占位：否则解码端会把后面的
                // serverCapabilities 头两字节误读成 proof 长度。
                val tag = proof
                if (tag == null) {
                    out.writeShort(0)
                } else {
                    out.writeShort(tag.size)
                    out.write(tag)
                }
            }
            // 老端不认这个尾部字段会直接忽略；只有非零才写，保持老会话字节不变。
            if (serverCapabilities != 0) out.writeInt(serverCapabilities)
            out.flush()
            bytes.toByteArray()
        }

        companion object {
            fun decode(payload: ByteArray): HelloAck {
                val input = java.io.DataInputStream(ByteArrayInputStream(payload))
                val version = input.readUnsignedShort()
                val caps = input.readInt()
                val nameLength = input.readUnsignedShort()
                require(nameLength <= input.available()) { "truncated device name" }
                val nameBytes = ByteArray(nameLength)
                input.readFully(nameBytes)
                val share = keyShare(input)
                val proof = if (share == null) null else anchorProof(input)
                val serverCaps = if (input.available() >= 4) input.readInt() else 0
                return HelloAck(
                    version,
                    caps,
                    String(nameBytes, Charsets.UTF_8),
                    share,
                    proof,
                    serverCaps,
                )
            }
        }
    }

    private fun sameKeyShare(a: ByteArray?, b: ByteArray?): Boolean =
        a == null && b == null || a != null && b != null && a.contentEquals(b)

    class HandshakeException(message: String) : java.io.IOException(message)

    /** 服务端视角：收到 HELLO 后决定回什么。 */
    fun accept(
        hello: Hello,
        deviceName: String,
        /** 本端本次会话实际可提供的能力；默认只报旧版安全集合，控制位必须由调用方按条件显式加入。 */
        supportedCapabilities: Int = Capability.ALL,
    ): HelloAck {
        val chosen = Version.negotiate(
            clientMin = hello.minVersion,
            clientMax = hello.maxVersion,
            serverMin = Version.MIN_SUPPORTED,
            serverMax = Version.CURRENT,
        ) ?: throw HandshakeException(
            "no common protocol version: client=${hello.minVersion}..${hello.maxVersion}, " +
                "server=${Version.MIN_SUPPORTED}..${Version.CURRENT}",
        )
        return HelloAck(chosen, supportedCapabilities and hello.capabilities, deviceName)
    }
}
