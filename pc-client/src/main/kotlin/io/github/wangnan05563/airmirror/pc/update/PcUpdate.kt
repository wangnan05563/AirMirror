package io.github.wangnan05563.airmirror.pc.update

import io.github.wangnan05563.airmirror.util.Json
import io.github.wangnan05563.airmirror.util.JsonValue
import io.github.wangnan05563.airmirror.util.readAtMost
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/**
 * PC 端在线更新（PRD 通用需求「菜单新增在线更新，自动检测内置仓库版本」）。
 *
 * 判定口径与 Android 端一致：仓库地址内置在代码里、不开放手填，数据源只用 GitHub Releases
 * （Q-6 已裁只发 GitHub Release）。差异只在「挑哪个资产」：PC 要的是 win-x64 的安装器或
 * 便携 ZIP，APK 一律忽略——否则会把安卓包装到桌面上。
 *
 * 本文件只有纯逻辑与一次 HTTP GET，Swing 部分在 [PcUpdateMenu]；
 * 这样版本比较与 Release 解析能在 JVM 单测里锁死，不用起界面。
 */
object PcVersionOrder {
    /**
     * 版本比较。本项目 versionName 形如 `0.1.0-m0` 或 `0.1.0-m0.20261105-001`，
     * GitHub tag 可能带 `v` 前缀，所以先归一化再按「段」比较：
     * 数字段比数值、字母数字段比字典序，缺段视为更小——
     * 于是 `0.1.0-m0.20261106-001` > `0.1.0-m0`（打了当天 patch 的包更新），符合构建脚本的语义。
     */
    fun isNewer(candidate: String, current: String): Boolean {
        val left = segments(candidate)
        val right = segments(current)
        if (left.isEmpty() || right.isEmpty()) return false
        val size = maxOf(left.size, right.size)
        for (i in 0 until size) {
            val a = left.getOrNull(i) ?: return false
            val b = right.getOrNull(i) ?: return true
            val compared = compareSegment(a, b)
            if (compared != 0) return compared > 0
        }
        return false
    }

    private fun compareSegment(a: String, b: String): Int {
        val leftNumber = a.toLongOrNull()
        val rightNumber = b.toLongOrNull()
        return when {
            leftNumber != null && rightNumber != null -> leftNumber.compareTo(rightNumber)
            leftNumber != null -> 1 // 纯数字段优先于带字母的段（1.0.1 > 1.0.0-rc）
            rightNumber != null -> -1
            else -> a.compareTo(b)
        }
    }

    private fun segments(raw: String): List<String> {
        val text = raw.trim().removePrefix("v").removePrefix("V")
        if (text.isEmpty()) return emptyList()
        return text.split('.', '-', '_').filter { it.isNotEmpty() }
    }

    /**
     * tag 尾部的 YYYYMMDD-NNN 与构建脚本生成的 versionCode 一一对应：
     * `v0.1.0-m0.20261117-006` -> 261117006。只看 versionName 会让「本地调试包版本码
     * 已高于线上包」的情形误提示更新，NSIS 装完会得到一个更旧的版本。
     */
    fun versionCodeFromTag(tag: String): Long? {
        val match = Regex("""(\d{8})-(\d{3})$""").find(tag.trim()) ?: return null
        val date = match.groupValues[1].takeLast(6).toLongOrNull() ?: return null
        val seq = match.groupValues[2].toLongOrNull() ?: return null
        return date * 1000 + seq
    }
}

/** 一个可下载的发布资产。size 来自 GitHub API，缺失时为 0（下载进度按未知总量处理）。 */
data class PcAsset(
    val name: String,
    val url: String,
    val sizeBytes: Long,
    /** GitHub Release API 提供的 `sha256:<hex>` 摘要；旧响应没有该字段时为 null。 */
    val digest: String? = null,
) {
    /** 安装器优先：用户点一次就能装完，不必自己解压覆盖。 */
    val isInstaller: Boolean get() = name.endsWith("-setup.exe", ignoreCase = true)
}

data class PcRelease(
    val tag: String,
    val title: String,
    val notes: String,
    val asset: PcAsset,
)

object PcReleaseParser {
    /**
     * GitHub `/releases/latest` 响应。挑资产的三条硬规则：
     * 1. 只要 `win-x64` 的 setup.exe 或 zip —— 同一个 Release 里还挂着 APK；
     * 2. 名字带 `unsigned` 的跳过（Windows 上未签名安装器照样能跑，但那是发布方明确
     *    标记为不可分发的产物，提示用户下载它只会换来一次 SmartScreen 拦截）；
     * 3. 没有任何 PC 资产时返回 null：提示「有新版本」却给不出能装的东西是耍人。
     */
    fun parse(body: String): PcRelease? {
        val root = try {
            Json.parse(body)
        } catch (e: IllegalArgumentException) {
            return null
        }
        val tag = root.text("tag_name")?.takeIf { it.isNotBlank() } ?: return null
        val assets = root.field("assets")?.items().orEmpty()
        val candidates = assets.mapNotNull { asset ->
            val url = asset.text("browser_download_url") ?: return@mapNotNull null
            val name = asset.text("name").orEmpty()
            if (!name.contains("win-x64", ignoreCase = true)) return@mapNotNull null
            if (name.contains("unsigned", ignoreCase = true)) return@mapNotNull null
            val installable = name.endsWith(".exe", ignoreCase = true) || name.endsWith(".zip", ignoreCase = true)
            if (!installable) return@mapNotNull null
            val size = (asset.field("size") as? JsonValue.Num)?.raw?.toLongOrNull() ?: 0L
            val digest = asset.text("digest")?.trim()?.takeIf { it.isNotEmpty() }
            PcAsset(name = name, url = url, sizeBytes = size, digest = digest)
        }
        if (candidates.isEmpty()) return null
        val chosen = candidates.firstOrNull { it.isInstaller }
            ?: candidates.firstOrNull { it.name.endsWith(".zip", ignoreCase = true) }
            ?: candidates.first()
        return PcRelease(
            tag = tag,
            title = root.text("name").orEmpty().ifBlank { tag },
            notes = root.text("body").orEmpty(),
            asset = chosen,
        )
    }
}

sealed interface PcUpdateResult {
    data object UpToDate : PcUpdateResult
    data class Available(val release: PcRelease) : PcUpdateResult
    data class Failed(val reason: String) : PcUpdateResult
}

/**
 * 纯文本 GET。抽成接口是为了让「检查更新」能在 JVM 单测里跑：
 * 真实实现走 HttpURLConnection，测试用内存实现，不依赖外网。
 */
fun interface HttpText {
    fun get(url: String, timeoutMs: Int): String
}

class UrlHttpText : HttpText {
    override fun get(url: String, timeoutMs: Int): String {
        val connection = (URI(url).toURL().openConnection() as HttpURLConnection)
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            // GitHub API 要求带 User-Agent，缺了会直接 403
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("http $code")
            // Release JSON 正常只有几十 KB：不封顶的话，异常或恶意响应能一直读到 OOM
            return connection.inputStream.use { it.readAtMost(MAX_RESPONSE_BYTES) }.toString(Charsets.UTF_8)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private companion object {
        const val USER_AGENT = "AirMirror-PC"

        /** GitHub Release JSON 的上限：正常几十 KB，1MB 已足够容纳较长的 changelog */
        const val MAX_RESPONSE_BYTES = 1024 * 1024
    }
}

class PcUpdateChecker(
    private val fetch: HttpText,
    private val currentVersion: String,
    private val apiUrl: String = DEFAULT_API,
    private val timeoutMs: Int = 8_000,
) {
    fun check(): PcUpdateResult {
        val body = try {
            fetch.get(apiUrl, timeoutMs)
        } catch (e: IOException) {
            return PcUpdateResult.Failed(NETWORK_ERROR)
        }
        val release = PcReleaseParser.parse(body) ?: return PcUpdateResult.Failed(NO_PC_ASSET)
        // 安装器最终按 versionCode 判定升降级：线上版本码不高于本机时，
        // 即使 versionName 看起来更新也不能提示下载，否则只会换来一次降级安装。
        val remoteCode = PcVersionOrder.versionCodeFromTag(release.tag)
        val currentCode = PcVersionOrder.versionCodeFromTag(currentVersion)
        if (currentCode != null && remoteCode != null && remoteCode <= currentCode) {
            return PcUpdateResult.UpToDate
        }
        return if (PcVersionOrder.isNewer(release.tag, currentVersion)) {
            PcUpdateResult.Available(release)
        } else {
            PcUpdateResult.UpToDate
        }
    }

    companion object {
        const val DEFAULT_API = "https://api.github.com/repos/wangnan05563/AirMirror/releases/latest"
        const val NETWORK_ERROR = "连不上更新服务，请检查网络或代理后重试"
        const val NO_PC_ASSET = "该版本没有可用的 Windows 安装包，请稍后再试"
    }
}
