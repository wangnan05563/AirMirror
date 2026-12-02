package io.github.wangnan05563.airmirror.pc.update

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * 更新包下载。
 *
 * 两个不能省的地方：
 * 1. **只许下 GitHub 的地址**。URL 来自 API 响应，虽然整条链路是 HTTPS，但把「响应里写了
 *    什么就下什么」当成默认，等于把最后的防线交给了上游；资产域名是固定的三个。
 * 2. **先落临时文件再改名**。半截的 setup.exe 一旦被用户双击，报的是「安装包损坏」，
 *    比明确失败更难排查。
 */
object PcDownload {
    /** 允许下载的宿主：API 与网页在 github.com，资产实际从 objects.githubusercontent.com 出。 */
    private val ALLOWED_HOSTS = listOf("github.com", "api.github.com", "objects.githubusercontent.com")

    private const val PROGRESS_STEP_BYTES = 256L * 1024

    /** 资产名只取 basename，并清掉 Windows 文件名非法字符：`../x.exe` 不能落到临时目录之外。 */
    fun safeFileName(name: String): String {
        val base = name.substringAfterLast('/').substringAfterLast('\\')
        val cleaned = base.filterNot { it in "<>:\"/\\|?*" || it.isISOControl() }.trim().trimEnd('.')
        if (cleaned.isEmpty()) throw IOException("资产名不合法：$name")
        val lower = cleaned.lowercase()
        if (!lower.endsWith(".exe") && !lower.endsWith(".zip")) throw IOException("资产类型不支持：$name")
        return cleaned
    }

    fun hostAllowed(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return false
        return ALLOWED_HOSTS.any { host == it || host.endsWith(".$it") }
    }

    /**
     * 下载到 [target]，返回实际字节数。总量未知（total<=0）时也会回调，调用方按不确定进度处理。
     * [onProgress] 在调用线程上执行——Swing 侧要自己切回 EDT。
     * [allowHost] 只为单测注入：真实调用一律用 [hostAllowed]，本地测试服不可能进白名单。
     */
    fun download(
        url: String,
        target: Path,
        timeoutMs: Int = 30_000,
        allowHost: (String) -> Boolean = { hostAllowed(it) },
        onProgress: (read: Long, total: Long) -> Unit = { _, _ -> },
    ): Long {
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull()
        if (host == null || !allowHost(host)) throw IOException("更新包地址不在允许的域名内")
        Files.createDirectories(target.parent)
        val partial = target.resolveSibling("${target.fileName}.part")
        val connection = (URI(url).toURL().openConnection() as HttpURLConnection)
        try {
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            connection.instanceFollowRedirects = true
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "AirMirror-PC")
            val code = connection.responseCode
            if (code !in 200..299) throw IOException("http $code")
            val total = connection.contentLengthLong
            var read = 0L
            var lastReported = 0L
            connection.inputStream.use { input ->
                Files.newOutputStream(partial).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        read += n
                        if (read - lastReported >= PROGRESS_STEP_BYTES) {
                            lastReported = read
                            onProgress(read, total)
                        }
                    }
                }
            }
            // 长度对不上就是被截断了：宁可报错，也不要把半个安装包交给用户
            if (total > 0 && read != total) throw IOException("下载不完整：$read/$total")
            Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
            onProgress(read, if (total > 0) total else read)
            return read
        } finally {
            runCatching { connection.disconnect() }
            runCatching { Files.deleteIfExists(partial) }
        }
    }
}
