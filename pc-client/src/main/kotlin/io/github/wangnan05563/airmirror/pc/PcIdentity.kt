package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.DeviceIdentity
import java.io.File
import java.util.UUID

/** PC 设备标识：持久化到 %APPDATA%\AirMirrorPC\device-id，断线续会/信任记录靠它。 */
object PcIdentity {
    fun deviceId(): String {
        val dir = File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "AirMirrorPC")
        val file = File(dir, "device-id")
        runCatching {
            if (file.isFile) {
                val saved = file.readText().trim()
                if (saved.isNotEmpty()) return saved
            }
            dir.mkdirs()
            val id = UUID.randomUUID().toString()
            file.writeText(id)
            return id
        }
        return "pc-" + UUID.randomUUID().toString().take(8)
    }

    /**
     * PC 的长期身份密钥（T06827）：落在 device-id 旁边的 `device-key`，格式 `私钥十六进制:公钥十六进制`。
     * deviceId 是可以被复制、被念出来的一句话，这把私钥才是「这台机器」本身；两者一起丢才算冒充成功。
     * 文件损坏或读不动时重新生成一把——宁可让大屏多问一次确认，也不要拿一份解释不了的数据当身份。
     */
    fun deviceIdentity(dir: File = defaultDir()): DeviceIdentity.Key {
        val file = File(dir, "device-key")
        runCatching {
            if (file.isFile) {
                val parts = file.readText().trim().split(':')
                val priv = parts.getOrNull(0)?.let(DeviceIdentity::fromHex)
                val pub = parts.getOrNull(1)?.let(DeviceIdentity::fromHex)
                if (priv != null && pub != null) return DeviceIdentity.Key(priv, pub)
            }
        }
        val fresh = DeviceIdentity.generate()
        runCatching {
            dir.mkdirs()
            file.writeText(DeviceIdentity.toHex(fresh.privatePkcs8) + ":" + DeviceIdentity.toHex(fresh.publicSpki))
        }
        return fresh
    }

    fun devicePublicKeyHex(dir: File = defaultDir()): String = DeviceIdentity.toHex(deviceIdentity(dir).publicSpki)

    private fun defaultDir(): File =
        File(System.getenv("APPDATA") ?: System.getProperty("user.home"), "AirMirrorPC")
}
