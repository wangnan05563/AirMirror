package io.github.wangnan05563.airmirror.pc.multi

/** 屏幕方向（NFR-10 兼容性矩阵）。 */
enum class ScreenOrientation(val label: String) {
    PORTRAIT("竖屏"),
    LANDSCAPE("横屏"),
    UNKNOWN("未知"),
}

data class CompatibilityIssue(val code: String, val message: String)

data class AndroidCompatibilitySnapshot(
    val apiLevel: Int,
    val widthPx: Int,
    val heightPx: Int,
) {
    val orientation: ScreenOrientation
        get() = when {
            widthPx <= 0 || heightPx <= 0 -> ScreenOrientation.UNKNOWN
            widthPx > heightPx -> ScreenOrientation.LANDSCAPE
            heightPx > widthPx -> ScreenOrientation.PORTRAIT
            else -> ScreenOrientation.UNKNOWN
        }
    val longEdge: Int get() = maxOf(widthPx, heightPx)
    val shortEdge: Int get() = minOf(widthPx, heightPx)
}

/**
 * 兼容性与基础安全基线（T09127 / NFR-09、NFR-10、AC-13）：
 * Windows 10/11 x64 + Java 17；Android API 24+；支持 720p/1080p/1440p 与横竖屏。
 */
object CompatibilityPolicy {
    const val MIN_ANDROID_API = 24
    const val SUPPORTED_JAVA_MAJOR = 17
    val SUPPORTED_ANDROID_LONG_EDGES = listOf(1280, 1920, 2560)
    val SUPPORTED_ANDROID_SHORT_EDGES = listOf(720, 1080, 1440)

    fun checkDesktop(osName: String, osArch: String, javaVersion: String): List<CompatibilityIssue> {
        val issues = ArrayList<CompatibilityIssue>()
        val normalizedOs = osName.lowercase()
        if (!(normalizedOs.contains("windows 10") || normalizedOs.contains("windows 11"))) {
            issues += CompatibilityIssue("unsupported_os", "仅支持 Windows 10/11（当前：$osName）")
        }
        val arch = osArch.lowercase()
        if (arch !in setOf("amd64", "x86_64", "x64")) {
            issues += CompatibilityIssue("unsupported_arch", "仅支持 x64 架构（当前：$osArch）")
        }
        if (javaMajor(javaVersion) != SUPPORTED_JAVA_MAJOR) {
            issues += CompatibilityIssue("unsupported_java", "需要 Java $SUPPORTED_JAVA_MAJOR（当前：$javaVersion）")
        }
        return issues
    }

    fun checkAndroid(snapshot: AndroidCompatibilitySnapshot): List<CompatibilityIssue> {
        val issues = ArrayList<CompatibilityIssue>()
        if (snapshot.apiLevel < MIN_ANDROID_API) {
            issues += CompatibilityIssue("unsupported_api", "需要 Android API $MIN_ANDROID_API+（当前 API ${snapshot.apiLevel}）")
        }
        if (snapshot.widthPx <= 0 || snapshot.heightPx <= 0) {
            issues += CompatibilityIssue("invalid_resolution", "分辨率不合法：${snapshot.widthPx}x${snapshot.heightPx}")
            return issues
        }
        if (snapshot.orientation == ScreenOrientation.UNKNOWN) {
            issues += CompatibilityIssue("square_resolution", "不支持正方形或方向未知的分辨率：${snapshot.widthPx}x${snapshot.heightPx}")
        }
        // 720p/1080p/1440p 的短边分别为 720/1080/1440，长边至少短边 * 4/3 且落在 1280..2560
        val supported = snapshot.shortEdge in SUPPORTED_ANDROID_SHORT_EDGES &&
            snapshot.longEdge in SUPPORTED_ANDROID_LONG_EDGES &&
            snapshot.longEdge * 3 >= snapshot.shortEdge * 4
        if (!supported) {
            issues += CompatibilityIssue(
                "unsupported_resolution",
                "仅支持 720p/1080p/1440p 横竖屏（当前 ${snapshot.widthPx}x${snapshot.heightPx}）",
            )
        }
        return issues
    }

    /** 代表性设备矩阵：三种分辨率 × 横竖屏，均可通过兼容性检查。 */
    fun representativeMatrix(): List<AndroidCompatibilitySnapshot> =
        listOf(1280 to 720, 1920 to 1080, 2560 to 1440).flatMap { (longEdge, shortEdge) ->
            listOf(
                AndroidCompatibilitySnapshot(28, shortEdge, longEdge),
                AndroidCompatibilitySnapshot(28, longEdge, shortEdge),
            )
        }

    private fun javaMajor(version: String): Int? {
        val cleaned = version.trim().removePrefix("1.")
        val digits = cleaned.takeWhile { it.isDigit() }
        return digits.toIntOrNull()
    }
}