package io.github.wangnan05563.airmirror.pc.update

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.OpenOption
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * 用户主动暂停下载。
 *
 * 继承 [IOException] 是为了让调用方可以一条 `catch` 兜住所有失败；但语义上它**不是失败**：
 * `.part` 原样留着，下次点「继续下载」直接从断点续传，不用把几十兆重下一遍。
 */
class PcDownloadCancelled(
    val downloaded: Long,
    val total: Long,
) : IOException("下载已暂停（$downloaded/$total）")

/**
 * 更新包下载。
 *
 * 三个不能省的地方：
 * 1. **只许下 GitHub 的地址**。URL 来自 API 响应，虽然整条链路是 HTTPS，但把「响应里写了
 *    什么就下什么」当成默认，等于把最后的防线交给了上游；资产域名是固定的三个。
 * 2. **先落 `.part` 再改名**。半截的 setup.exe 一旦被用户双击，报的是「安装包损坏」，
 *    比明确失败更难排查。
 * 3. **支持断点续传**。38 MB 的包在弱网下断一次就重下，用户很容易放弃更新；用
 *    `Range: bytes=N-` 从 `.part` 末尾接着要，服务器不认（回 200）才退回全量重下。
 */
object PcDownload {
    /** 允许下载的宿主：API 与网页在 github.com，资产实际从 objects.githubusercontent.com 出。 */
    private val ALLOWED_HOSTS = listOf("github.com", "api.github.com", "objects.githubusercontent.com")

    private const val PROGRESS_STEP_BYTES = 256L * 1024
    private const val MAX_REDIRECTS = 5

    /** 416：`Range` 的起点已经越过文件末尾，说明 `.part` 与远端对不上，只能从头来。 */
    private const val HTTP_RANGE_NOT_SATISFIABLE = 416
    private const val HTTP_PRECONDITION_FAILED = 412

    private val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)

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
        val host = runCatching { URI(url).host }.getOrNull() ?: return false
        return isAllowedHost(host)
    }

    /** download() 的 allowHost 回调拿到的是已解析的 host（不带协议），和 hostAllowed(url) 区分开。 */
    internal fun isAllowedHost(host: String): Boolean {
        val normalized = host.trimEnd('.').lowercase()
        return ALLOWED_HOSTS.any { normalized == it || normalized.endsWith(".$it") }
    }

    /** 下载中的临时文件。与目标同目录，保证最后一步 `move` 是同一个卷上的原子改名。 */
    fun partialOf(target: Path): Path = target.resolveSibling("${target.fileName}.part")

    /**
     * 已下载的字节数。只有 `.part` 存在时才可能大于 0。
     *
     * 续传靠文件名区分资产：打包产物名里带版本（`...-0.1.0-m0.20261202-003-win-x64-setup.exe`），
     * 版本一变文件名就变，不会把上个版本的半截包拼到新版本上。
     */
    fun partialBytes(target: Path): Long =
        runCatching { if (Files.isRegularFile(partialOf(target))) Files.size(partialOf(target)) else 0L }
            .getOrDefault(0L)

    /**
     * 下载到 [target]，返回实际字节数（含续传前已有的部分）。
     *
     * - 总量未知（total<=0）时也会回调，调用方按不确定进度处理。
     * - [cancel] 在写盘循环里轮询，返回 true 即抛 [PcDownloadCancelled]，`.part` 保留。
     * - [onProgress] 在调用线程上执行——Swing 侧要自己切回 EDT。
     * - [allowHost] 只为单测注入：入参是已解析的 host；真实调用走 [isAllowedHost]，本地测试服不可能进白名单。
     */
    fun download(
        url: String,
        target: Path,
        timeoutMs: Int = 30_000,
        allowHost: (String) -> Boolean = { isAllowedHost(it) },
        expectedSize: Long? = null,
        expectedSha256: String? = null,
        cancel: () -> Boolean = { false },
        onProgress: (read: Long, total: Long) -> Unit = { _, _ -> },
    ): Long {
        val initial = runCatching { URI(url) }.getOrNull() ?: throw IOException("更新包地址不合法")
        validateDownloadUri(initial, allowHost)
        val sha256 = expectedSha256?.trim()?.removePrefix("sha256:")?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        if (sha256 != null && !Regex("[0-9a-f]{64}").matches(sha256)) {
            throw IOException("发布包 SHA-256 摘要格式不合法")
        }
        Files.createDirectories(target.parent)
        val partial = partialOf(target)
        if (expectedSize != null && expectedSize > 0 && partialBytes(target) > expectedSize) {
            discardPartial(partial)
        }

        var start = partialBytes(target)
        var resume = start > 0
        var restarted = false
        while (true) {
            val ifRange = if (resume) readEtag(partial) else null
            when (
                val outcome = transfer(
                    url,
                    partial,
                    start,
                    resume,
                    timeoutMs,
                    allowHost,
                    ifRange,
                    expectedSize,
                    cancel,
                    onProgress,
                )
            ) {
                is Transfer.Done -> {
                    val actualSize = outcome.bytes
                    if (expectedSize != null && expectedSize > 0 && actualSize != expectedSize) {
                        discardPartial(partial)
                        throw IOException("下载大小不匹配：期望 $expectedSize，实际 $actualSize")
                    }
                    if (sha256 != null) {
                        val actual = sha256Hex(partial)
                        if (actual != sha256) {
                            discardPartial(partial)
                            throw IOException("安装包 SHA-256 校验失败")
                        }
                    }
                    Files.move(partial, target, StandardCopyOption.REPLACE_EXISTING)
                    deleteEtag(partial)
                    onProgress(actualSize, actualSize)
                    return actualSize
                }
                // 服务器说续传点越界/与 If-Range 不匹配：丢掉 `.part` 重来一次。只重试一次，避免对端行为异常时死循环
                Transfer.Restart -> {
                    if (restarted) throw IOException("续传失败：服务器不接受断点，请重新下载")
                    restarted = true
                    start = 0
                    resume = false
                    discardPartial(partial)
                }
            }
        }
    }

    private sealed interface Transfer {
        data class Done(val bytes: Long) : Transfer

        data object Restart : Transfer
    }

    private fun transfer(
        url: String,
        partial: Path,
        start: Long,
        resume: Boolean,
        timeoutMs: Int,
        allowHost: (String) -> Boolean,
        ifRange: String?,
        expectedSize: Long?,
        cancel: () -> Boolean,
        onProgress: (read: Long, total: Long) -> Unit,
    ): Transfer {
        val connection = openDownloadConnection(url, timeoutMs, resume, start, ifRange, allowHost)
        try {
            val code = connection.responseCode
            if ((code == HTTP_RANGE_NOT_SATISFIABLE || code == HTTP_PRECONDITION_FAILED) && start > 0) {
                return Transfer.Restart
            }
            if (code !in 200..299) throw IOException("http $code")
            // 只有 206 才是服务器真的接受了续传。回 200 意味着它忽略了 Range，
            // 这时若还往 `.part` 后面追加，文件就从中间开始错位了——必须截断重写。
            val appending = code == HttpURLConnection.HTTP_PARTIAL && start > 0
            if (appending && !contentRangeStartsAt(connection.getHeaderField("Content-Range"), start)) {
                return Transfer.Restart
            }
            val offset = if (appending) start else 0L
            val remaining = connection.contentLengthLong
            // 206 的 Content-Length 只是剩余段，界面上要显示的话得把已下载的加上
            val total = if (offset > 0 && remaining > 0) offset + remaining else remaining
            if (expectedSize != null && expectedSize > 0 && remaining > 0 && offset + remaining != expectedSize) {
                discardPartial(partial)
                throw IOException("更新包大小与发布信息不一致：期望 $expectedSize，远端 ${offset + remaining}")
            }
            val etag = connection.getHeaderField("ETag")?.trim()?.takeIf { it.isNotEmpty() }
            if (etag != null) writeEtag(partial, etag) else if (!appending) deleteEtag(partial)
            val read = copyBody(connection, partial, appending, offset, total, expectedSize, cancel, onProgress)
            // 声明了长度就必须收满：少了是断流（`.part` 留着下次续），多了说明下错东西了
            if (remaining > 0 && read - offset != remaining) {
                throw IOException("下载不完整：${read - offset}/$remaining")
            }
            onProgress(read, if (total > 0) total else read)
            return Transfer.Done(read)
        } finally {
            runCatching { connection.disconnect() }
        }
    }

    private fun openDownloadConnection(
        url: String,
        timeoutMs: Int,
        resume: Boolean,
        start: Long,
        ifRange: String?,
        allowHost: (String) -> Boolean,
    ): HttpURLConnection {
        var current = runCatching { URI(url) }.getOrNull() ?: throw IOException("更新包地址不合法")
        var redirects = 0
        while (true) {
            validateDownloadUri(current, allowHost)
            val connection = try {
                current.toURL().openConnection() as HttpURLConnection
            } catch (e: Exception) {
                throw IOException("无法连接更新地址：${e.message}", e)
            }
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            // 必须手动逐跳校验重定向：自动跟随会绕过域名/HTTPS 白名单。
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "AirMirror-PC")
            if (resume && start > 0) {
                connection.setRequestProperty("Range", "bytes=$start-")
                if (!ifRange.isNullOrBlank() && !ifRange.startsWith("W/", ignoreCase = true)) {
                    connection.setRequestProperty("If-Range", ifRange)
                }
            }
            val code = try {
                connection.responseCode
            } catch (e: IOException) {
                connection.disconnect()
                throw e
            }
            if (code in REDIRECT_CODES) {
                val location = connection.getHeaderField("Location")
                connection.disconnect()
                if (location.isNullOrBlank()) throw IOException("更新地址重定向缺少 Location")
                if (++redirects > MAX_REDIRECTS) throw IOException("更新地址重定向次数过多")
                current = try {
                    current.resolve(location.trim())
                } catch (e: Exception) {
                    throw IOException("更新地址重定向无效：${e.message}", e)
                }
                continue
            }
            return connection
        }
    }

    private fun validateDownloadUri(uri: URI, allowHost: (String) -> Boolean) {
        val host = uri.host?.lowercase()
        if (host.isNullOrBlank() || !allowHost(host)) throw IOException("更新包地址不在允许的域名内")
        when (uri.scheme?.lowercase()) {
            "https" -> return
            // 仅允许本地回环明文（单测注入 allowHost 时使用）；默认白名单不接受回环主机。
            "http" -> if (isLoopbackHost(host)) return
        }
        throw IOException("更新包地址必须使用 HTTPS")
    }

    private fun isLoopbackHost(host: String): Boolean {
        val normalized = host.trim('[', ']')
        return normalized == "localhost" || normalized == "127.0.0.1" || normalized == "::1"
    }

    private fun contentRangeStartsAt(header: String?, start: Long): Boolean {
        val value = header?.trim()?.lowercase() ?: return false
        return value.startsWith("bytes $start-")
    }

    private fun copyBody(
        connection: HttpURLConnection,
        partial: Path,
        appending: Boolean,
        offset: Long,
        total: Long,
        expectedSize: Long?,
        cancel: () -> Boolean,
        onProgress: (read: Long, total: Long) -> Unit,
    ): Long {
        var read = offset
        var lastReported = offset
        if (offset > 0) onProgress(read, total)
        val options = openOptions(appending)
        connection.inputStream.use { input ->
            Files.newOutputStream(partial, *options).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (cancel()) throw PcDownloadCancelled(read, total)
                    val n = input.read(buffer)
                    if (n < 0) break
                    output.write(buffer, 0, n)
                    read += n
                    if (expectedSize != null && expectedSize > 0 && read > expectedSize) {
                        throw IOException("下载内容超过发布大小：期望 $expectedSize，已收到 $read")
                    }
                    lastReported = reportProgressIfDue(read, lastReported, total, onProgress)
                }
            }
        }
        return read
    }

    private fun etagPath(partial: Path): Path = partial.resolveSibling("${partial.fileName}.etag")

    private fun readEtag(partial: Path): String? = runCatching {
        val file = etagPath(partial)
        if (!Files.isRegularFile(file) || Files.size(file) > 512) null
        else Files.readString(file, Charsets.UTF_8).trim().takeIf { it.isNotEmpty() }
    }.getOrNull()

    private fun writeEtag(partial: Path, etag: String) {
        runCatching { Files.writeString(etagPath(partial), etag, Charsets.UTF_8) }
    }

    private fun deleteEtag(partial: Path) {
        runCatching { Files.deleteIfExists(etagPath(partial)) }
    }

    private fun discardPartial(partial: Path) {
        runCatching { Files.deleteIfExists(partial) }
        deleteEtag(partial)
    }

    private fun sha256Hex(path: Path): String {
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        Files.newInputStream(path).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun openOptions(appending: Boolean): Array<OpenOption> = if (appending) {
        arrayOf(StandardOpenOption.CREATE, StandardOpenOption.APPEND, StandardOpenOption.WRITE)
    } else {
        arrayOf(
            StandardOpenOption.CREATE,
            StandardOpenOption.TRUNCATE_EXISTING,
            StandardOpenOption.WRITE,
        )
    }

    private fun reportProgressIfDue(
        read: Long,
        lastReported: Long,
        total: Long,
        onProgress: (read: Long, total: Long) -> Unit,
    ): Long {
        if (read - lastReported < PROGRESS_STEP_BYTES) return lastReported
        onProgress(read, total)
        return read
    }
}
