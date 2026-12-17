package io.github.wangnan05563.airmirror.update

import android.os.StatFs
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

/** 下载失败的类别：界面据此给出可执行提示，而不是一律「检查网络」。 */
enum class ApkDownloadErrorKind {
    Network,
    Http,
    Storage,
    Incomplete,
    Io,
}

class ApkDownloadException(
    val kind: ApkDownloadErrorKind,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)

/**
 * APK 下载（PRD 通用需求「在线更新」的第二步）。
 *
 * 先写临时文件再改名：安装器只看最终文件，半截下载必须不可能被误装。
 * Content-Length 与实际字节数不一致即判失败——比装上去闪退更容易解释。
 */
object ApkDownload {

    /** 只保留 APK 文件名本身：服务端返回的 name 不可信，带路径分隔符会逃出缓存目录。 */
    fun safeName(raw: String): String {
        val name = raw.substringAfterLast('/').substringAfterLast('\\').trim()
        val cleaned = name.filter { it.isLetterOrDigit() || it in "._-" }
        return if (cleaned.endsWith(".apk", ignoreCase = true) && cleaned.length > 4) cleaned else "airmirror-update.apk"
    }

    /** 把下载异常翻译成用户能照做的提示；非下载异常统一按写入失败处理。 */
    fun userMessage(error: Throwable): String = when ((error as? ApkDownloadException)?.kind) {
        ApkDownloadErrorKind.Storage -> "手机存储空间不足，请清理后再试"
        ApkDownloadErrorKind.Incomplete -> "安装包下载不完整，请重新检查更新"
        ApkDownloadErrorKind.Network -> "网络中断，更新包下载失败，请重试"
        ApkDownloadErrorKind.Http -> "更新服务暂时不可用，请稍后再试"
        else -> "更新包写入失败，请检查存储后重试"
    }

    fun download(
        url: String,
        target: File,
        timeoutMs: Int = 15_000,
        onProgress: (downloaded: Long, total: Long) -> Unit = { _, _ -> },
    ): File {
        target.parentFile?.mkdirs()
        val temp = File(target.parentFile, target.name + ".part")
        val connection = openConnection(url, timeoutMs)
        try {
            val code = responseCodeOf(connection)
            if (code !in 200..299) {
                throw ApkDownloadException(ApkDownloadErrorKind.Http, "http $code")
            }
            // minSdk 19：getContentLengthLong 是 API 24，用 getContentLength 并自行放宽到 Long
            val total = connection.contentLength.toLong()
            // 有 Content-Length 时先看剩余空间，避免下到一半才报 ENOSPC
            if (total > 0 && !hasSpace(target, total)) {
                throw ApkDownloadException(ApkDownloadErrorKind.Storage, "not enough space: $total")
            }
            val copied = copyBody(connection, temp, total, onProgress)
            if (copied <= 0) throw ApkDownloadException(ApkDownloadErrorKind.Incomplete, "empty body")
            if (total > 0 && copied != total) {
                throw ApkDownloadException(ApkDownloadErrorKind.Incomplete, "truncated: $copied/$total")
            }
            installDownloaded(temp, target)
            return target
        } finally {
            runCatching { connection.disconnect() }
            if (temp.exists()) runCatching { temp.delete() }
        }
    }

    private fun openConnection(url: String, timeoutMs: Int): HttpURLConnection {
        val connection = try {
            (URI(url).toURL().openConnection() as HttpURLConnection)
        } catch (e: IOException) {
            throw ApkDownloadException(ApkDownloadErrorKind.Network, "open url failed", e)
        }
        connection.connectTimeout = timeoutMs
        connection.readTimeout = timeoutMs
        connection.instanceFollowRedirects = true
        connection.useCaches = false
        connection.setRequestProperty("User-Agent", "AirMirror-Android")
        return connection
    }

    private fun responseCodeOf(connection: HttpURLConnection): Int = try {
        connection.responseCode
    } catch (e: IOException) {
        throw ApkDownloadException(ApkDownloadErrorKind.Network, "connect failed", e)
    }

    private fun copyBody(
        connection: HttpURLConnection,
        temp: File,
        total: Long,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): Long {
        var copied = 0L
        try {
            connection.inputStream.use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        onProgress(copied, total)
                    }
                }
            }
        } catch (e: IOException) {
            val kind = if (isStorageError(e)) ApkDownloadErrorKind.Storage else ApkDownloadErrorKind.Network
            throw ApkDownloadException(kind, "download interrupted", e)
        }
        return copied
    }

    private fun installDownloaded(temp: File, target: File) {
        // 旧包删不掉就当场失败：renameTo 也会失败，早一步给出同样可解释的错误
        if (target.exists() && !target.delete()) {
            throw ApkDownloadException(ApkDownloadErrorKind.Io, "cannot replace existing download")
        }
        if (!temp.renameTo(target)) {
            throw ApkDownloadException(ApkDownloadErrorKind.Io, "cannot rename download")
        }
    }

    private fun hasSpace(target: File, bytes: Long): Boolean = runCatching {
        val stat = StatFs(target.parentFile?.absolutePath ?: target.absolutePath)
        stat.availableBytes >= bytes + RESERVE_BYTES
    }.getOrDefault(true)

    private fun isStorageError(error: IOException): Boolean {
        val text = (error.message ?: "").lowercase()
        return "enospc" in text || "no space" in text || "disk full" in text
    }

    /** 预留 8MB 给安装器解包与系统临时文件，避免卡在最后一兆。 */
    private const val RESERVE_BYTES = 8L * 1024 * 1024
}