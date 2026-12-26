package io.github.wangnan05563.airmirror.pc.usb

/**
 * T09278：`adb devices -l` 与 `adb shell getprop` 的纯文本解析，不碰进程与网络，便于单测锁口径。
 */
enum class AdbDeviceState(val raw: String, val label: String) {
    DEVICE("device", "已连接"),
    UNAUTHORIZED("unauthorized", "未授权 USB 调试"),
    OFFLINE("offline", "离线"),
    NO_PERMISSIONS("no permissions", "无 USB 访问权限"),
    AUTHORIZING("authorizing", "等待授权"),
    RECOVERY("recovery", "Recovery 模式"),
    SIDELOAD("sideload", "Sideload 模式"),
    BOOTLOADER("bootloader", "Fastboot 模式"),
    UNKNOWN("", "未知状态"),
    ;

    companion object {
        fun of(raw: String): AdbDeviceState {
            val value = raw.trim().lowercase()
            return entries.firstOrNull { it.raw == value && it != UNKNOWN } ?: UNKNOWN
        }
    }
}

/** `adb devices -l` 的一行：USB 设备或 adb 网络设备（无线调试 / adb connect）。 */
data class AdbDevice(
    val serial: String,
    val state: AdbDeviceState,
    val model: String = "",
    val product: String = "",
    val device: String = "",
    val transportId: String = "",
    val usb: String = "",
) {
    /** `192.168.1.5:5555`、`adb-xxx._adb-tls-connect._tcp` 这类不是 USB 线连接的设备。 */
    val isNetwork: Boolean get() = serial.contains(':') || serial.startsWith("adb-")

    val displayModel: String get() = model.ifBlank { serial }
}

/** 主机侧对一台 USB 设备的识别结果：厂商、型号、系统版本与是否具备 USB 投屏条件。 */
data class UsbDeviceDescriptor(
    val serial: String,
    val vendor: String,
    val model: String,
    val system: String,
    val castingCapable: Boolean,
    val unsupportedReason: String = "",
) {
    val displayName: String
        get() = when {
            vendor.isBlank() -> model.ifBlank { serial }
            model.isBlank() -> vendor
            model.startsWith(vendor, ignoreCase = true) -> model
            else -> "$vendor $model"
        }
}

object AdbDeviceParser {

    /**
     * 解析 `adb devices -l`。忽略守护进程启动提示（`* daemon ...`）、表头与 adb 报错行；
     * `no permissions (...)` 这种带空格的复合状态也按一台设备收进来，交给上层提示用户处理。
     */
    fun parseDevices(output: String): List<AdbDevice> {
        val result = ArrayList<AdbDevice>()
        for (rawLine in output.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("*")) continue
            if (line.startsWith("List of devices attached", ignoreCase = true)) continue
            if (line.startsWith("adb:", ignoreCase = true) || line.startsWith("error:", ignoreCase = true)) continue
            if (line.startsWith("cannot ") || line.startsWith("failed ")) continue
            val tokens = line.split(WHITESPACE)
            if (tokens.size < 2) continue
            val serial = tokens[0]
            val noPermissions = tokens.size >= 3 && tokens[1] == "no" && tokens[2] == "permissions"
            val stateRaw = if (noPermissions) "no permissions" else tokens[1]
            val state = AdbDeviceState.of(stateRaw)
            val restStart = if (noPermissions) 3 else 2
            val extras = HashMap<String, String>()
            for (token in tokens.drop(restStart)) {
                val idx = token.indexOf(':')
                if (idx > 0) extras[token.substring(0, idx)] = token.substring(idx + 1)
            }
            val model = extras["model"].orEmpty().replace('_', ' ').trim()
            result += AdbDevice(
                serial = serial,
                state = state,
                model = model,
                product = extras["product"].orEmpty(),
                device = extras["device"].orEmpty(),
                transportId = extras["transport_id"].orEmpty(),
                usb = extras["usb"].orEmpty(),
            )
        }
        return result
    }

    /** 解析 `adb shell getprop` 的 `[key]: [value]` 输出。 */
    fun parseProperties(output: String): Map<String, String> {
        val map = HashMap<String, String>()
        for (rawLine in output.lineSequence()) {
            val match = PROP_LINE.find(rawLine.trim()) ?: continue
            map[match.groupValues[1]] = match.groupValues[2]
        }
        return map
    }

    /**
     * 由 `getprop` 与 `pm path` 结果生成设备描述。
     * 不支持 USB 投屏的情形给明确原因（TV/盒子不能当发送端、未安装 AirMirror），而不是笼统失败。
     */
    fun describe(device: AdbDevice, props: Map<String, String>, airMirrorInstalled: Boolean): UsbDeviceDescriptor {
        val rawVendor = props["ro.product.manufacturer"].orEmpty().trim()
        val vendor = rawVendor.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        val model = props["ro.product.model"].orEmpty().trim().ifBlank { device.model.ifBlank { device.serial } }
        val release = props["ro.build.version.release"].orEmpty().trim()
        val sdk = props["ro.build.version.sdk"].orEmpty().trim()
        val system = when {
            release.isNotBlank() && sdk.isNotBlank() -> "Android $release (API $sdk)"
            release.isNotBlank() -> "Android $release"
            sdk.isNotBlank() -> "Android (API $sdk)"
            else -> "Android"
        }
        val characteristics = props["ro.build.characteristics"].orEmpty().lowercase()
            .split(',').map { it.trim() }.toSet()
        val unsupportedReason = when {
            "tv" in characteristics -> "Android TV / 盒子仅作为接收端，不能作为投屏发送端"
            !airMirrorInstalled -> "手机未安装 AirMirror"
            else -> ""
        }
        return UsbDeviceDescriptor(
            serial = device.serial,
            vendor = vendor,
            model = model,
            system = system,
            castingCapable = unsupportedReason.isEmpty(),
            unsupportedReason = unsupportedReason,
        )
    }

    private val WHITESPACE = Regex("\\s+")
    private val PROP_LINE = Regex("^\\[([^\\]]+)]:\\s*\\[(.*)]\\s*$")
}