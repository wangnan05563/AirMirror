package io.github.wangnan05563.airmirror.pc

import java.io.File
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Tailscale 跨网发现：读取 `tailscale status` 中在线 Android 节点的 Tailscale IP，
 * 再探测 AirMirror 接收端默认端口 41523。
 *
 * 为什么不用 mDNS：Tailscale 是三层隧道，组播不会过隧道；且在 Windows 上会明确排除
 * tailscale 网卡。Tailscale 节点列表 + TCP 端口探测是跨网场景下无额外依赖的发现方式。
 *
 * 只负责扫描，不启动常驻线程、不操作 UI；GUI 在后台线程调用 [scan]。
 */
class TailscaleDiscovery(
    private val port: Int = DEFAULT_PORT,
    private val executable: String? = findExecutable(),
    private val statusTextProvider: (() -> String?)? = null,
    private val probe: (String, Int, Int) -> Boolean = ::tcpReachable,
    private val now: () -> Long = System::currentTimeMillis,
) {

    data class Device(
        val hostname: String,
        val host: String,
        val port: Int,
        val lastSeenAt: Long,
    )

    /** 扫描结果区分「真正没有在线设备」与「tailscale 命令不可用/执行失败」，后者不得清理已有设备。 */
    sealed interface ScanResult {
        data class Success(val devices: List<Device>) : ScanResult
        data class Failure(val reason: String) : ScanResult
    }

    /** 扫描一次；同步阻塞（每个候选最多 [PROBE_TIMEOUT_MS]）。兼容只需要设备列表的调用方。 */
    fun scan(): List<Device> = (scanResult() as? ScanResult.Success)?.devices ?: emptyList()

    /** 带失败语义的扫描：命令缺失、超时、退出码非 0 或输出不可读时返回 [ScanResult.Failure]。 */
    fun scanResult(): ScanResult {
        val text = statusTextProvider?.let { provider ->
            provider() ?: return ScanResult.Failure("no_status")
        } ?: when (val status = runStatus()) {
            is StatusOutput.Failure -> return ScanResult.Failure(status.reason)
            is StatusOutput.Success -> status.text
        }
        val candidates = parseAndroidPeers(text)
        if (candidates.isEmpty()) return ScanResult.Success(emptyList())
        val seen = now()
        return ScanResult.Success(
            candidates.mapNotNull { peer ->
                if (probe(peer.ip, port, PROBE_TIMEOUT_MS)) {
                    Device(hostname = peer.hostname, host = peer.ip, port = port, lastSeenAt = seen)
                } else {
                    null
                }
            },
        )
    }

    private sealed interface StatusOutput {
        data class Success(val text: String) : StatusOutput
        data class Failure(val reason: String) : StatusOutput
    }

    private fun runStatus(): StatusOutput {
        val exe = executable ?: return StatusOutput.Failure("tailscale_not_found")
        return runCatching {
            val process = ProcessBuilder(exe, "status")
                .redirectErrorStream(true)
                .start()
            // 先并发抽干输出管道再等待退出，避免子进程输出较多时写满管道互相等待。
            val output = AtomicReference("")
            val reader = Thread({
                runCatching {
                    process.inputStream.use { input ->
                        output.set(String(input.readBytes(), Charsets.UTF_8))
                    }
                }
            }, "airmirror-tailscale-status-read").apply {
                isDaemon = true
                start()
            }
            if (!process.waitFor(STATUS_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                process.destroyForcibly()
                reader.join(300)
                return StatusOutput.Failure("timeout")
            }
            reader.join(STATUS_TIMEOUT_MS)
            val exit = process.exitValue()
            if (exit != 0) return StatusOutput.Failure("exit_$exit")
            val text = output.get()
            if (text.isBlank()) return StatusOutput.Failure("empty_status")
            StatusOutput.Success(text)
        }.getOrElse { StatusOutput.Failure(it.javaClass.simpleName) }
    }

    companion object {
        const val DEFAULT_PORT = 41523
        const val STATUS_TIMEOUT_MS = 3_000L
        const val PROBE_TIMEOUT_MS = 1_200

        private val IPV4 = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

        /** 解析 `tailscale status` 纯文本输出；只保留在线 Android peer。 */
        internal fun parseAndroidPeers(text: String): List<Peer> {
            val result = LinkedHashMap<String, Peer>()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#") || line.startsWith("Health")) continue
                val parts = line.split(Regex("""\s+"""))
                if (parts.size < 5) continue
                val ip = parts[0]
                if (!IPV4.matches(ip) || !ip.startsWith("100.")) continue
                if (!parts[3].equals("android", ignoreCase = true)) continue
                val state = parts.drop(4).joinToString(" ")
                if (state.startsWith("offline", ignoreCase = true)) continue
                val hostname = parts[1].substringBefore('.')
                if (hostname.isBlank()) continue
                result[ip] = Peer(hostname, ip)
            }
            return result.values.toList()
        }

        internal data class Peer(val hostname: String, val ip: String)

        /** 依次查找 PATH、Windows 默认安装路径与 macOS App 路径。 */
        internal fun findExecutable(): String? {
            val pathDirs = System.getenv("PATH").orEmpty().split(File.pathSeparatorChar)
            val names = if (isWindows()) listOf("tailscale.exe", "tailscale") else listOf("tailscale")
            val candidates = mutableListOf<File>()
            pathDirs.filter { it.isNotBlank() }.forEach { dir ->
                names.forEach { candidates += File(dir, it) }
            }
            if (isWindows()) {
                val roots = listOfNotNull(
                    System.getenv("ProgramFiles"),
                    System.getenv("ProgramFiles(x86)"),
                    System.getenv("ProgramW6432"),
                )
                roots.forEach { root -> candidates += File(root, "Tailscale\\tailscale.exe") }
            } else {
                candidates += File("/Applications/Tailscale.app/Contents/MacOS/Tailscale")
                candidates += File("/usr/local/bin/tailscale")
                candidates += File("/usr/bin/tailscale")
            }
            return candidates.firstOrNull { it.isFile && it.canExecute() }?.absolutePath
        }

        private fun isWindows(): Boolean =
            System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)

        internal fun tcpReachable(host: String, port: Int, timeoutMs: Int): Boolean = runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                true
            }
        }.getOrDefault(false)
    }
}