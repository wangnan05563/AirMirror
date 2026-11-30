package io.github.wangnan05563.airmirror.pc

import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Windows 原生采集/编码链：FFmpeg 子进程。
 *
 * 采集优先 `ddagrab`（DXGI Desktop Duplication，GPU 抓屏；WGC 当前环境不可编译时的回退路径），
 * 失败自动回退 `gdigrab`；CPU 采集帧编码统一优先 `libx264`（`h264_mf` 在 gdigrab/rawvideo 输入上崩溃或不出帧），
 * 失败依次回退 `h264_qsv` / `libopenh264` / `libx264`。
 *
 * 输出 `-f h264` 到 stdout，由 [AnnexBAccessUnitParser] 按 AUD 切帧；
 * JCodec 软编保留为缺 FFmpeg 时的兜底。
 */
class FfmpegCaptureEncoder(
    private val ffmpeg: File,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitrateKbps: Int = 8000,
    initialMode: CaptureMode = CaptureMode.AUTO,
    private val windowHwnd: Long = 0L,
    private val windowTitle: String? = null,
    private val wgcHelper: File? = WgcHelperLocator.resolve(),
    private val onFrame: (Encoded, Long) -> Unit,
    private val onError: (String) -> Unit = {},
) {
    data class Encoded(
        val config: ByteArray?,
        val payload: ByteArray,
        val keyFrame: Boolean,
    )

    enum class CaptureMode { AUTO, DDAGRAB, GDIGRAB, WINDOW_GDIGRAB, WINDOW_WGC }

    private companion object {
        /** ffmpeg 的像素格式参数名：四种采集后端的命令行都要用，抽常量防止拼错。 */
        const val PIX_FMT_ARG = "-pix_fmt"
        /** 每 10 秒（30fps）打一条采集→编码时延，真机取证用。 */
        const val LOG_EVERY_FRAMES = 300L
    }

    private val running = AtomicBoolean(false)
    private val restartRequested = AtomicBoolean(false)
    private val processRef = AtomicReference<Process?>()
    private val helperRef = AtomicReference<Process?>()
    private var worker: Thread? = null
    private var stderrThread: Thread? = null
    private var helperPumpThread: Thread? = null
    @Volatile private var lastConfig: ByteArray? = null
    @Volatile private var invalidConfig = false
    /** 视频帧的采集时刻来源：由 FFmpeg stderr 上的 showinfo 行喂入，按输出顺序取用。 */
    private val arrivals = FrameArrivalClock()
    @Volatile private var stampedFrames = 0L
    @Volatile private var fallbackStamps = 0L
    private val lagSamples = ArrayDeque<Long>()
    /** ddagrab 回退只做一次，失败后再失败就换编码器，避免两个采集后端反复重试。 */
    private var ddagrabFallbackDone = false
    /** 单窗口 gdigrab 失败时回退桌面 gdigrab 也只做一次，避免窗口消失时反复重试。 */
    private var windowFallbackDone = false
    /** WGC helper 启动失败时回退单窗口 GDI，只做一次。 */
    private var wgcFallbackDone = false
    @Volatile private var lastFrameAt = 0L
    @Volatile private var activeMode: CaptureMode = initialMode
    @Volatile private var encoderName: String = "h264_qsv"
    private val encoderCandidates = ArrayList<String>()
    private var encoderIndex = 0

    fun start() {
        if (!running.compareAndSet(false, true)) return
        encoderCandidates.clear()
        encoderCandidates.addAll(selectEncoders(ffmpeg))
        encoderIndex = 0
        encoderName = encoderCandidates.firstOrNull() ?: "libopenh264"
        worker = Thread({ runLoop() }, "airmirror-ffmpeg").apply { isDaemon = true; start() }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        helperRef.get()?.let { runCatching { it.destroy() } }
        processRef.get()?.let { runCatching { it.destroy() } }
        runCatching { worker?.join(1200) }
        helperRef.get()?.let { runCatching { it.destroyForcibly() } }
        processRef.get()?.let { runCatching { it.destroyForcibly() } }
    }

    fun requestKeyFrame() {
        // FFmpeg 没有运行时强制 IDR 的通用接口；重启子进程让下一帧从 IDR 开始。
        restartRequested.set(true)
        processRef.get()?.let { runCatching { it.destroy() } }
    }

    fun isAlive(): Boolean = running.get()

    /** 收到过短的 CONFIG（通常只有 PPS、缺 SPS）时置位，由发送端决定回退 JCodec。 */
    fun hasInvalidConfig(): Boolean = invalidConfig

    /** 最近一次产生访问单元的时间；0 表示启动后还没出帧。 */
    fun lastFrameNanos(): Long = lastFrameAt

    private fun runLoop() {
        while (running.get()) {
            val mode = resolveMode()
            val process = try {
                startProcess(mode)
            } catch (e: Exception) {
                onError("FFmpeg 启动失败：${e.message}")
                break
            }
            processRef.set(process)
            val exitedEarly = process.waitFor(1500, TimeUnit.MILLISECONDS)
            if (exitedEarly && running.get() && !restartRequested.get()) {
                if (!handleEarlyExit(mode, process)) break
                continue
            }
            readStdout(process)
            helperRef.getAndSet(null)?.let { runCatching { it.destroy() } }
            processRef.set(null)
            if (!running.get()) break
            if (!finishProcess(process, mode)) break
        }
        running.set(false)
    }

    /** 进程还没出流就退出：ddagrab 先回退 gdigrab，仍失败再换编码器；返回 false 表示终止循环。 */
    private fun handleEarlyExit(mode: CaptureMode, process: Process): Boolean {
        val code = process.exitValue()
        helperRef.getAndSet(null)?.let { runCatching { it.destroy() } }
        val err = readStderrTail(process)
        if (mode == CaptureMode.WINDOW_WGC && !wgcFallbackDone) {
            wgcFallbackDone = true
            activeMode = CaptureMode.WINDOW_GDIGRAB
            onError("WGC 窗口捕获不可用（exit=$code），回退单窗口 GDI：$err")
            return true
        }
        if (mode == CaptureMode.WINDOW_GDIGRAB && !windowFallbackDone) {
            windowFallbackDone = true
            activeMode = CaptureMode.GDIGRAB
            onError("窗口捕获不可用（exit=$code），回退桌面 gdigrab：$err")
            return true
        }
        if (mode == CaptureMode.DDAGRAB && !ddagrabFallbackDone) {
            ddagrabFallbackDone = true
            activeMode = CaptureMode.GDIGRAB
            onError("ddagrab 不可用（exit=$code），回退 gdigrab")
            return true
        }
        val next = nextEncoder()
        if (next != null) {
            onError("$encoderName 启动失败（exit=$code），切换 $next：$err")
            return true
        }
        onError("FFmpeg 提前退出（exit=$code）：$err")
        return false
    }

    /** 正常读完 stdout 后的收尾：返回 true 表示需要按新的 activeMode 重新拉起子进程。 */
    private fun finishProcess(process: Process, mode: CaptureMode): Boolean {
        val exit = runCatching { process.waitFor(500, TimeUnit.MILLISECONDS) }.getOrDefault(false)
        if (!exit && restartRequested.get()) {
            runCatching { process.destroyForcibly() }
        }
        if (restartRequested.getAndSet(false)) {
            onError("按请求重启编码器以生成 IDR")
            return true
        }
        val code = runCatching { process.exitValue() }.getOrDefault(-1)
        if (!running.get() || code == 0) return false
        val err = readStderrTail(process)
        if (mode == CaptureMode.WINDOW_WGC && !wgcFallbackDone) {
            wgcFallbackDone = true
            activeMode = CaptureMode.WINDOW_GDIGRAB
            onError("WGC 窗口捕获失败（exit=$code），回退单窗口 GDI：$err")
            return true
        }
        if (mode == CaptureMode.WINDOW_GDIGRAB && !windowFallbackDone) {
            windowFallbackDone = true
            activeMode = CaptureMode.GDIGRAB
            onError("窗口捕获失败（exit=$code），回退桌面 gdigrab：$err")
            return true
        }
        if (mode == CaptureMode.DDAGRAB && !ddagrabFallbackDone) {
            ddagrabFallbackDone = true
            activeMode = CaptureMode.GDIGRAB
            onError("ddagrab 失败（exit=$code），回退 gdigrab：$err")
            return true
        }
        onError("FFmpeg 退出（exit=$code）：$err")
        return false
    }

    /**
     * WGC helper 活着但迟迟不出帧（例如选中了受保护/最小化窗口，或 CreateForWindow 卡住）时，
     * 外层 5 秒无帧看门狗调用这里切到单窗口 GDI，而不是直接掉到 JCodec。
     * 只允许从 WGC 切一次；窗口 GDI 再失败会由既有链路回退桌面 GDI。
     */
    fun fallbackFromWgc(reason: String): Boolean {
        if (activeMode != CaptureMode.WINDOW_WGC || wgcFallbackDone) return false
        wgcFallbackDone = true
        activeMode = CaptureMode.WINDOW_GDIGRAB
        onError("$reason，回退单窗口 GDI")
        restartRequested.set(true)
        helperRef.getAndSet(null)?.let { runCatching { it.destroyForcibly() } }
        processRef.get()?.let { runCatching { it.destroyForcibly() } }
        return true
    }

    /** WGC 已切到 GDI，外层看门狗据此给回退链一段重新出帧的宽限，而不是立即掉 JCodec。 */
    fun isUsingGdiFallback(): Boolean = wgcFallbackDone && activeMode != CaptureMode.WINDOW_WGC

    private fun resolveMode(): CaptureMode = when (val mode = activeMode) {
        CaptureMode.AUTO -> CaptureMode.DDAGRAB
        CaptureMode.WINDOW_WGC -> {
            val helper = wgcHelper
            if (helper == null || !helper.isFile || windowHwnd <= 0L) {
                // WGC helper 缺失时直接退到桌面 GDI：单窗口 gdigrab 在窗口被遮住/
                // 跨屏负坐标时可能整进程崩溃，先保证可用的 GDI 回退链不断。
                onError("WGC helper 不可用，回退桌面 GDI")
                activeMode = CaptureMode.GDIGRAB
                CaptureMode.GDIGRAB
            } else {
                mode
            }
        }
        else -> mode
    }

    /**
     * 所有走 CPU 帧输入的采集模式都固定优先软编：
     * - WGC helper 通过 stdin 喂 BGRA rawvideo，实测 h264_mf 在这种管道输入上会一直不出帧；
     * - gdigrab/ddagrab 在本机 FFmpeg 9.0.2 上接 h264_mf 会直接以 0xC0000005 崩溃（窗口/桌面均复现），
     *   同一命令换 libx264 可稳定出帧。回退链必须先保证采集进程不崩，再谈编码性能。
     */
    private fun encoderFor(mode: CaptureMode): String {
        val softwareModes = setOf(
            CaptureMode.WINDOW_WGC,
            CaptureMode.WINDOW_GDIGRAB,
            CaptureMode.GDIGRAB,
            CaptureMode.DDAGRAB,
        )
        if (mode in softwareModes && encoderName !in setOf("libx264", "libopenh264")) {
            val preferred = listOf("libx264", "libopenh264")
                .firstOrNull { it in encoderCandidates }
            if (preferred != null) encoderName = preferred
        }
        return encoderName
    }

    private fun startProcess(mode: CaptureMode): Process {
        val encoder = encoderFor(mode)
        val args = ArrayList<String>()
        args += listOf(
            ffmpeg.absolutePath,
            // showinfo 的逐帧行是视频采集时刻的唯一来源，必须开 info 级；-nostats 挡掉 frame= 进度行
            "-hide_banner", "-nostdin", "-nostats", "-loglevel", "info",
            "-fflags", "nobuffer", "-flags", "low_delay",
        )
        if (mode == CaptureMode.WINDOW_WGC) {
            if (windowHwnd <= 0L) throw IllegalStateException("WGC 窗口句柄为空")
            args += listOf(
                "-f", "rawvideo",
                PIX_FMT_ARG, "bgra",
                "-s", "${width}x${height}",
                // WGC helper 以显示器刷新率（通常 60Hz）推进 rawvideo；若这里也写目标 fps，
                // FFmpeg 会把 60 帧当成 1 秒，实际输出反而翻倍，接收端解码队列会被灌满。
                "-r", "60",
                "-i", "pipe:0",
                "-vf", "fps=$fps,showinfo",
            )
        } else if (mode == CaptureMode.WINDOW_GDIGRAB) {
            val input = when {
                windowHwnd > 0L -> "hwnd=0x${windowHwnd.toString(16)}"
                !windowTitle.isNullOrBlank() -> "title=$windowTitle"
                else -> "desktop"
            }
            args += listOf(
                "-f", "gdigrab",
                "-framerate", "$fps",
                "-draw_mouse", "1",
                "-i", input,
                "-vf", "scale=$width:$height:flags=fast_bilinear,showinfo",
            )
        } else if (mode == CaptureMode.DDAGRAB) {
            args += listOf(
                "-f", "lavfi",
                "-i", "ddagrab=0:framerate=$fps:output_fmt=bgra",
                "-vf", "hwdownload,format=bgra,scale=$width:$height:flags=fast_bilinear,showinfo",
            )
        } else {
            args += listOf(
                "-f", "gdigrab",
                "-framerate", "$fps",
                "-draw_mouse", "1",
                "-i", "desktop",
                "-vf", "scale=$width:$height:flags=fast_bilinear,showinfo",
            )
        }
        args += listOf(
            "-an",
            "-c:v", encoder,
            "-b:v", "${bitrateKbps}k",
            "-maxrate", "${bitrateKbps}k",
            "-bufsize", "${(bitrateKbps / 2).coerceAtLeast(512)}k",
            "-g", "${fps * 2}",
            "-keyint_min", "${fps * 2}",
            "-bf", "0",
        )
        when (encoder) {
            "libx264" -> args += listOf(
                PIX_FMT_ARG, "yuv420p",
                "-preset", "ultrafast",
                "-tune", "zerolatency",
                // 单窗口 WGC 需要覆盖 Android TV/盒子的保守解码器；baseline 不带 CABAC/B 帧，
                // 兼容性优先，码率仍由上面的 3000k 控制。
                "-profile:v", "baseline",
                "-x264-params", "repeat-headers=1:threads=4",
            )
            "h264_qsv" -> args += listOf(
                PIX_FMT_ARG, "nv12",
                "-preset", "veryfast",
                "-look_ahead", "0",
                "-async_depth", "1",
            )
            "h264_mf" -> args += listOf(
                PIX_FMT_ARG, "nv12",
                "-hw_encoding", "1",
                "-rate_control", "ld_vbr",
                "-scenario", "display_remoting",
            )
            "libopenh264" -> args += listOf(
                PIX_FMT_ARG, "yuv420p",
                "-profile:v", "baseline",
                "-rc_mode", "1",
                "-allow_skip_frames", "1",
            )
        }
        args += listOf(
            "-bsf:v", "h264_metadata=aud=insert",
            "-f", "h264",
            "-flush_packets", "1",
            "pipe:1",
        )
        val pb = ProcessBuilder(args)
        pb.redirectErrorStream(false)
        pb.redirectInput(ProcessBuilder.Redirect.PIPE)
        val process = pb.start()
        if (mode == CaptureMode.WINDOW_WGC) {
            startWgcHelper(process)
        } else {
            process.outputStream.close()
        }
        // 每一路 FFmpeg 用独立的时钟代号：重建编码器时旧进程迟到的尾帧不能再喂新流
        val streamToken = arrivals.newStream()
        stderrThread = Thread({
            runCatching {
                BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                    while (running.get()) {
                        val line = reader.readLine() ?: break
                        val ptsUs = FrameArrivalClock.parseShowInfo(line)
                        if (ptsUs != null) arrivals.onFrameLogged(ptsUs, System.nanoTime(), streamToken)
                        else if (line.isNotBlank()) System.err.println("[ffmpeg] $line")
                    }
                }
            }
        }, "airmirror-ffmpeg-stderr").apply { isDaemon = true; start() }
        return process
    }

    /**
     * WGC helper 把选定窗口采成 BGRA 原始帧，经 stdout 灌进 FFmpeg 的 stdin。
     * 只捕获一个窗口；helper 失败时 FFmpeg 会因输入端关闭提前退出，由外层回退 GDI。
     */
    private fun startWgcHelper(ffmpegProcess: Process) {
        val helper = wgcHelper ?: throw IllegalStateException("WGC helper 不可用")
        val helperProcess = ProcessBuilder(
            helper.absolutePath,
            "--hwnd", "0x${windowHwnd.toString(16)}",
            "--width", "$width",
            "--height", "$height",
            "--frames", "0",
        ).redirectErrorStream(false).start()
        helperRef.set(helperProcess)

        Thread({
            runCatching {
                BufferedReader(InputStreamReader(helperProcess.errorStream)).use { reader ->
                    while (running.get()) {
                        val line = reader.readLine() ?: break
                        if (line.isNotBlank()) System.err.println("[wgc] $line")
                    }
                }
            }
        }, "airmirror-wgc-stderr").apply { isDaemon = true; start() }

        helperPumpThread = Thread({
            runCatching {
                helperProcess.inputStream.use { input ->
                    ffmpegProcess.outputStream.use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (running.get()) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
            }
        }, "airmirror-wgc-pump").apply { isDaemon = true; start() }
    }

    private fun readStdout(process: Process) {
        val parser = AnnexBAccessUnitParser()
        val input = process.inputStream
        val buffer = ByteArray(64 * 1024)
        try {
            while (running.get()) {
                val read = input.read(buffer)
                if (read <= 0) break
                val units = parser.feed(buffer.copyOf(read))
                for (unit in units) emit(unit)
            }
            for (unit in parser.flush()) emit(unit)
        } catch (_: Exception) {
            // 进程被 stop/restart 时流会中断，由外层收口。
        }
    }

    private fun emit(unit: AnnexB.AccessUnit) {
        val config = unit.config
        lastFrameAt = System.nanoTime()
        val goodConfig = config?.takeIf { it.size >= 16 }
        // h264_mf 在部分机器上会先给完整 SPS/PPS，随后关键帧又只给 8B PPS。
        // 此时对端已经用完整配置初始化成功，后续短配置必须忽略；只有在从未拿到
        // 完整配置时才把短配置视为致命错误并回退 JCodec。
        if (config != null && config.size < 16 && lastConfig == null && !invalidConfig) {
            invalidConfig = true
            onError("FFmpeg 配置不完整（${config.size}B，缺 SPS），回退 JCodec")
        }
        val changed = goodConfig != null && !goodConfig.contentEquals(lastConfig ?: ByteArray(0))
        if (changed) lastConfig = goodConfig
        val packedConfig = packChangedConfig(goodConfig, changed)
        val outNanos = System.nanoTime()
        val captureNanos = arrivals.pollCaptureNanos()
        if (captureNanos != null) {
            stampedFrames++
            // 管线时延不进时间轴（这正是偏差来源），只打点供真机取证
            lagSamples.addLast((outNanos - captureNanos) / 1_000_000L)
            if (lagSamples.size > 120) lagSamples.removeFirst()
        } else {
            fallbackStamps++
        }
        logTimingIfDue()
        onFrame(
            Encoded(
                config = packedConfig,
                payload = unit.payload,
                keyFrame = unit.keyFrame,
            ),
            (captureNanos ?: outNanos) / 1_000,
        )
    }

    private fun logTimingIfDue() {
        val total = stampedFrames + fallbackStamps
        if (total == 0L || total % LOG_EVERY_FRAMES != 0L) return
        val sorted = lagSamples.sorted()
        val p50 = if (sorted.isEmpty()) -1L else sorted[sorted.size / 2]
        System.err.println(
            "[avtiming] 采集戳=$stampedFrames/$total 兜底=$fallbackStamps 队列=${arrivals.queued()} " +
                "采集→编码p50=${p50}ms 截断=${arrivals.truncated}",
        )
    }

    /** 对端 CONFIG 格式为「width(u16)+height(u16)+Annex-B SPS/PPS」，不能只发裸配置。 */
    /** CONFIG 变了才重新打包；没变或还没有完整配置时返回 null，避免每帧重复发 SPS/PPS。 */
    private fun packChangedConfig(config: ByteArray?, changed: Boolean): ByteArray? {
        if (!changed || config == null) return null
        return packConfig(config)
    }

    private fun packConfig(annexB: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(annexB.size + 4)
        out.write((width shr 8) and 0xFF)
        out.write(width and 0xFF)
        out.write((height shr 8) and 0xFF)
        out.write(height and 0xFF)
        out.write(annexB)
        return out.toByteArray()
    }

    private fun readStderrTail(process: Process): String {
        return runCatching {
            val text = process.errorStream.readNBytes(1200).toString(Charsets.UTF_8)
            text.replace('\n', ' ').take(400)
        }.getOrDefault("")
    }

    private fun selectEncoders(ffmpeg: File): List<String> {
        val output = runCatching {
            val p = ProcessBuilder(ffmpeg.absolutePath, "-hide_banner", "-encoders").redirectErrorStream(true).start()
            val text = p.inputStream.readNBytes(20_000).toString(Charsets.UTF_8)
            p.waitFor(3, TimeUnit.SECONDS)
            text
        }.getOrDefault("")
        val available = ArrayList<String>()
        if (output.contains("h264_mf")) available += "h264_mf"
        if (output.contains("h264_qsv")) available += "h264_qsv"
        if (output.contains("libopenh264")) available += "libopenh264"
        if (output.contains("libx264")) available += "libx264"
        return available.ifEmpty { listOf("libopenh264") }
    }

    private fun nextEncoder(): String? {
        while (encoderIndex + 1 < encoderCandidates.size) {
            encoderIndex++
            val candidate = encoderCandidates[encoderIndex]
            if (candidate != encoderName) {
                encoderName = candidate
                return candidate
            }
        }
        return null
    }
}

object FfmpegLocator {
    fun resolve(): File? {
        val candidates = ArrayList<File>()
        System.getProperty("airmirror.ffmpeg")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
        System.getenv("AIRMIRROR_FFMPEG")?.takeIf { it.isNotBlank() }?.let { candidates += File(it) }
        val appHome = File(System.getProperty("app.home") ?: System.getenv("APP_HOME") ?: System.getProperty("user.dir"))
        val userDir = File(System.getProperty("user.dir"))
        for (root in listOf(appHome, userDir)) {
            candidates += File(root, "ffmpeg/ffmpeg.exe")
            candidates += File(root, "ffmpeg.exe")
            candidates += File(root, "ffmpeg/bin/ffmpeg.exe")
        }
        candidates.firstOrNull { it.isFile }?.let { return it }
        val path = System.getenv("PATH") ?: return null
        for (dir in path.split(File.pathSeparatorChar)) {
            val file = File(dir, "ffmpeg.exe")
            if (file.isFile) return file
        }
        return null
    }
}
