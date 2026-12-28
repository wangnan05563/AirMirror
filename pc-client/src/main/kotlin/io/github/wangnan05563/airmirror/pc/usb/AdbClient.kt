package io.github.wangnan05563.airmirror.pc.usb

import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** adb 一次调用的结果；超时与启动失败都折算成不成功，不向调用方抛异常。 */
data class AdbResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val timedOut: Boolean = false,
) {
    val ok: Boolean get() = !timedOut && exitCode == 0
}

/** 执行 adb 命令的抽象：生产走子进程，单测注入假实现。 */
fun interface AdbRunner {
    fun run(adbPath: String, args: List<String>, timeoutMs: Long): AdbResult
}

class ProcessAdbRunner : AdbRunner {
    override fun run(adbPath: String, args: List<String>, timeoutMs: Long): AdbResult {
        val command = ArrayList<String>(args.size + 1).apply {
            add(adbPath)
            addAll(args)
        }
        return try {
            val process = ProcessBuilder(command).start()
            runCatching { process.outputStream.close() }
            val out = StringBuilder()
            val err = StringBuilder()
            val outReader = drain(process.inputStream, out)
            val errReader = drain(process.errorStream, err)
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                process.waitFor(800, TimeUnit.MILLISECONDS)
            }
            outReader.join(400)
            errReader.join(400)
            AdbResult(
                exitCode = if (finished) process.exitValue() else -1,
                stdout = out.toString().trim(),
                stderr = err.toString().trim(),
                timedOut = !finished,
            )
        } catch (t: Throwable) {
            AdbResult(-1, "", t.message ?: t.javaClass.simpleName)
        }
    }

    private fun drain(stream: java.io.InputStream, sink: StringBuilder): Thread =
        Thread {
            runCatching {
                stream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val buffer = CharArray(2048)
                    while (true) {
                        val read = reader.read(buffer)
                        if (read < 0) break
                        if (sink.length < MAX_CAPTURE_CHARS) sink.append(buffer, 0, read)
                    }
                }
            }
        }.apply {
            isDaemon = true
            start()
        }

    private companion object {
        const val MAX_CAPTURE_CHARS = 64 * 1024
    }
}

/** 定位 adb：环境变量 → Android SDK 默认目录 → PATH；找不到返回 null。 */
object AdbLocator {
    fun candidates(env: Map<String, String>, platform: String): List<String> {
        val exe = if (platform.lowercase().contains("win")) "adb.exe" else "adb"
        val sep = if (platform.lowercase().contains("win")) "\\" else "/"
        val result = LinkedHashSet<String>()
        env["AIRMIRROR_ADB"]?.takeIf { it.isNotBlank() }?.let { result += it }
        env["ADB"]?.takeIf { it.isNotBlank() }?.let { result += it }
        for (key in listOf("ANDROID_HOME", "ANDROID_SDK_ROOT")) {
            val root = env[key]?.takeIf { it.isNotBlank() } ?: continue
            result += "$root${sep}platform-tools$sep$exe"
        }
        env["LOCALAPPDATA"]?.takeIf { it.isNotBlank() }?.let {
            result += "$it${sep}Android${sep}Sdk${sep}platform-tools$sep$exe"
        }
        env["HOME"]?.takeIf { it.isNotBlank() }?.let {
            result += "$it${sep}Android${sep}Sdk${sep}platform-tools$sep$exe"
        }
        env["PATH"].orEmpty().split(File.pathSeparatorChar)
            .filter { it.isNotBlank() }
            .forEach { result += "$it$sep$exe" }
        return result.toList()
    }

    fun locate(
        env: Map<String, String> = System.getenv(),
        platform: String = System.getProperty("os.name").orEmpty(),
        exists: (String) -> Boolean = { File(it).isFile },
    ): String? = candidates(env, platform).firstOrNull(exists)
}

/**
 * T09278：PC 主机侧对 adb 的最小封装。
 *
 * USB 直连投屏只用到 adb 的四个能力：列设备、读设备属性、`adb reverse`（把手机
 * 本地端口反向映射到本机接收端）以及用 `am start` 带 host/port/凭据拉起手机端
 * AirMirror 投屏页（[SenderActivity] 的联调入口）。不依赖无线 ADB，也不需要手机与
 * 电脑在同一局域网。
 */
class AdbClient(
    val adbPath: String,
    private val runner: AdbRunner = ProcessAdbRunner(),
) {
    fun listDevices(): AdbResult = runner.run(adbPath, listOf("devices", "-l"), TIMEOUT_LIST_MS)

    fun readProperties(serial: String): Map<String, String> {
        val result = runner.run(adbPath, listOf("-s", serial, "shell", "getprop"), TIMEOUT_SHELL_MS)
        return if (result.ok) AdbDeviceParser.parseProperties(result.stdout) else emptyMap()
    }

    fun isAppInstalled(serial: String, pkg: String = TARGET_PACKAGE): Boolean {
        val result = runner.run(adbPath, listOf("-s", serial, "shell", "pm", "path", pkg), TIMEOUT_SHELL_MS)
        return result.ok && result.stdout.lineSequence().any { it.trim().startsWith("package:") }
    }

    /**
     * `adb reverse tcp:<port> tcp:<port>`：手机访问 127.0.0.1:<port> 时经 USB 数据线转发到本机接收端。
     * 老版本 adb 成功时不打印内容，新版本打印端口号；退出码为 0 且没有报错就视为成功。
     */
    fun setupReverse(serial: String, port: Int): Boolean {
        // 先清掉同端口旧映射再建：adbd 侧端口已占用时重复 reverse 会报 cannot bind listener，
        // 自动重试 / 重复插线都必须保持幂等（只清本端口，不动 --remove-all 以免影响其他转发）。
        runner.run(adbPath, listOf("-s", serial, "reverse", "--remove", "tcp:$port"), TIMEOUT_LIST_MS)
        val result = runner.run(
            adbPath,
            listOf("-s", serial, "reverse", "tcp:$port", "tcp:$port"),
            TIMEOUT_LIST_MS,
        )
        if (!result.ok) return false
        val output = result.stdout + " " + result.stderr
        return !output.contains("error", ignoreCase = true) && !output.contains("cannot", ignoreCase = true)
    }

    fun removeReverse(serial: String, port: Int) {
        runner.run(adbPath, listOf("-s", serial, "reverse", "--remove", "tcp:$port"), TIMEOUT_LIST_MS)
    }

    /**
     * 拉起手机 AirMirror 的 [SenderActivity] 直连入口。页面打开后系统会弹录屏授权框，
     * 需用户在手机上点「立即开始」；授权完成后采集服务经 adb reverse 隧道连回本机。
     */
    fun launchSender(serial: String, host: String, port: Int, credential: String): Boolean {
        val args = listOf(
            "-s", serial,
            "shell", "am", "start",
            "-n", SENDER_COMPONENT,
            "--es", EXTRA_TARGET_HOST, host,
            "--ei", EXTRA_TARGET_PORT, port.toString(),
            "--es", EXTRA_TARGET_CREDENTIAL, credential,
        )
        val result = runner.run(adbPath, args, TIMEOUT_LAUNCH_MS)
        if (!result.ok) return false
        val output = result.stdout + "\n" + result.stderr
        if (output.contains("Error", ignoreCase = true)) return false
        if (output.contains("Exception", ignoreCase = true)) return false
        if (output.contains("Permission Denial", ignoreCase = true)) return false
        return true
    }

    fun forceStopSender(serial: String) {
        runner.run(adbPath, listOf("-s", serial, "shell", "am", "force-stop", TARGET_PACKAGE), TIMEOUT_LAUNCH_MS)
    }

    companion object {
        const val TARGET_PACKAGE = "io.github.wangnan05563.airmirror"
        const val SENDER_COMPONENT = "$TARGET_PACKAGE/.ui.SenderActivity"
        /** 与 Android `SenderActivity` 的联调入口 extra 名保持一致（跨模块无法直接引用）。 */
        const val EXTRA_TARGET_HOST = "io.github.wangnan05563.airmirror.TARGET_HOST"
        const val EXTRA_TARGET_PORT = "io.github.wangnan05563.airmirror.TARGET_PORT"
        const val EXTRA_TARGET_CREDENTIAL = "io.github.wangnan05563.airmirror.TARGET_CREDENTIAL"
        const val TIMEOUT_LIST_MS = 4_000L
        const val TIMEOUT_SHELL_MS = 4_000L
        const val TIMEOUT_LAUNCH_MS = 6_000L
    }
}

/**
 * 轮询 `adb devices -l` 的守护线程：每次轮询把当前 USB 设备快照交给回调（无论是否变化，
 * 上层用快照做拔出判定与超时 tick）。adb 未就绪/查询失败时保留上次快照，下个周期自动重试。
 */
class AdbUsbMonitor(
    private val adbPath: String,
    private val runner: AdbRunner = ProcessAdbRunner(),
    private val intervalMs: Long = 1_500L,
    private val onPoll: (List<AdbDevice>, Long) -> Unit,
) : AutoCloseable {
    private val running = AtomicBoolean(false)
    @Volatile
    private var thread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        val worker = Thread({
            // 用当前线程身份识别旧轮询线程：close 后立刻 start 时，旧线程即使还在一次 adb 调用里返回也必须退出。
            while (running.get() && thread === Thread.currentThread()) {
                pollOnce()
                runCatching { Thread.sleep(intervalMs) }
            }
        }, "airmirror-usb-adb-monitor").apply {
            isDaemon = true
        }
        thread = worker
        if (!running.get()) return
        worker.start()
    }

    fun pollOnce(now: Long = System.currentTimeMillis()) {
        val result = runner.run(adbPath, listOf("devices", "-l"), AdbClient.TIMEOUT_LIST_MS)
        if (!result.ok) return
        onPoll(AdbDeviceParser.parseDevices(result.stdout), now)
    }

    override fun close() {
        running.set(false)
        val worker = thread
        thread = null
        worker?.interrupt()
    }
}