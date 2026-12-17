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
 * 失败自动回退 `gdigrab`。编码器按采集模式选：
 * - WGC/gdigrab：优先 `libx264`，其次 `libopenh264`，最后才考虑 `h264_qsv`；
 * - ddagrab：优先 `h264_qsv`，其次 `libx264`，最后 `libopenh264`。
 *
 * `h264_mf` 在 gdigrab/rawvideo/ddagrab 输入上都出现过崩溃或不出帧，因此只保留探测记录，
 * 不再进入任何采集模式的安全候选链；没有安全编码器时直接失败，让外层回退 JCodec。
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
    /** 指定显示器索引；-1 表示沿用旧行为（ddagrab 0 / 主桌面）。 */
    private val displayIndex: Int = -1,
    /** GDI 路径的裁剪边界；ddagrab 直接用 displayIndex，不读这里。 */
    private val displayBounds: java.awt.Rectangle? = null,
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

    internal companion object {
        /** ffmpeg 的像素格式参数名：四种采集后端的命令行都要用，抽常量防止拼错。 */
        const val PIX_FMT_ARG = "-pix_fmt"

        private val DDAGRAB_ENCODERS = listOf("h264_qsv", "libx264", "libopenh264")
        private val SOFTWARE_ENCODERS = listOf("libx264", "libopenh264", "h264_qsv")

        /**
         * GDI 只能整桌面抓取，指定显示器时用偏移 + 源尺寸裁剪；-1 保持旧行为。
         * 抽成纯函数便于断言参数顺序，避免把 `-offset_x` 放到 `-i` 之后。
         */
        internal fun gdiCropArgs(index: Int, bounds: java.awt.Rectangle?): List<String> {
            if (index < 0 || bounds == null || bounds.width <= 0 || bounds.height <= 0) return emptyList()
            return listOf(
                "-offset_x", bounds.x.toString(),
                "-offset_y", bounds.y.toString(),
                "-video_size", "${bounds.width}x${bounds.height}",
            )
        }

        /**
         * 纯函数选择编码器，便于单测覆盖候选矩阵。`h264_mf` 永远不在候选里：
         * 它在多种 rawvideo/GPU 输入上会崩溃或不出帧，不能作为“最后可用项”兜底。
         */
        internal fun chooseEncoder(
            mode: CaptureMode,
            candidates: Collection<String>,
            failed: Set<String> = emptySet(),
        ): String? = encodersFor(mode).firstOrNull { it in candidates && it !in failed }

        private fun encodersFor(mode: CaptureMode): List<String> =
            if (mode == CaptureMode.DDAGRAB) DDAGRAB_ENCODERS else SOFTWARE_ENCODERS

        /**
         * 桌面/窗口 gdigrab 在 1920x1080 **采集源**下的实测上限。A/B：本机桌面 1920x1080，
         * `--capture auto`(ddagrab) 稳定 29.8~30.2fps，`--capture gdi` 只有 14.9~15.0fps
         * 并刷 `More than 1000 frames duplicated`。
         *
         * 注意那轮 gdi 的**编码输出只有 1280x720**，速率仍被钉在 15fps：gdigrab 先按显示器
         * 原生分辨率整屏 BitBlt，`-vf scale` 缩小并不省采集成本。所以上限判据必须是采集源尺寸，
         * 不是目标画质尺寸（低于全 HD 的采集源没有实测依据，不夹）。
         */
        const val GDIGRAB_FPS_CEILING = 15
    }

    private val running = AtomicBoolean(false)
    private val restartRequested = AtomicBoolean(false)
    private val processRef = AtomicReference<Process?>()
    private val helperRef = AtomicReference<Process?>()
    private var worker: Thread? = null
    private var stderrThread: Thread? = null

    /** 采集子进程 stderr 的滚动尾部：回退发生时进程还在跑，光看主日志没有现场。 */
    private val stderrTail = ArrayDeque<String>()
    private val stderrLogMaxBytes = 262_144L
    private val stderrLogFile: java.io.File? by lazy {
        System.getenv("AIRMIRROR_SENDER_STDERR_DIR")
            ?.takeIf { it.isNotBlank() }
            ?.let { dir ->
                runCatching {
                    val d = java.io.File(dir)
                    if (!d.isDirectory) d.mkdirs()
                    java.io.File(d, "ffmpeg-capture-${System.currentTimeMillis()}.log")
                }.getOrNull()
            }
    }

    private fun recordStderr(line: String) {
        synchronized(stderrTail) {
            if (stderrTail.size >= 40) stderrTail.removeFirst()

            stderrTail.addLast(line)
        }
        val file = stderrLogFile ?: return
        runCatching { if (file.length() < stderrLogMaxBytes) file.appendText(line + System.lineSeparator()) }
    }

    /** 最近若干行 stderr，压成单行便于进状态流；空表示采集进程还没说话。 */
    fun stderrTailText(maxLines: Int = 12): String = synchronized(stderrTail) {
        stderrTail.takeLast(maxLines).joinToString(" | ").take(600)
    }

    /**
     * 采集档实际使用的帧率：回退到 GDI 这类跟不上请求档的采集源时按能力夹住，
     * 见 [applyCaptureCeiling]。GOP/关键帧间隔必须跟着它走，否则按请求帧率算出的
     * `-g` 在新帧率下会变成十几秒一个 IDR。
     */
    @Volatile
    private var effectiveFps = fps
    private var helperPumpThread: Thread? = null
    @Volatile private var lastConfig: ByteArray? = null
    @Volatile private var invalidConfig = false
    /** ddagrab 回退只做一次，失败后再失败就换编码器，避免两个采集后端反复重试。 */
    private var ddagrabFallbackDone = false
    /** 单窗口 gdigrab 失败时回退桌面 gdigrab 也只做一次，避免窗口消失时反复重试。 */
    private var windowFallbackDone = false
    /** WGC helper 启动失败时回退单窗口 GDI，只做一次。 */
    private var wgcFallbackDone = false
    @Volatile private var lastFrameAt = 0L
    @Volatile private var activeMode: CaptureMode = initialMode
    @Volatile private var encoderName: String = ""
    private val encoderCandidates = ArrayList<String>()
    /** 当前采集模式下已经失败过的编码器；切采集模式时清空，避免回退链反复撞同一个坑。 */
    private val failedEncoders = mutableSetOf<String>()
    /** 采集线程与外层看门狗都会触发回退，状态切换必须串行，避免连续跳过多个编码器。 */
    private val fallbackLock = Any()

    fun start() {
        if (!running.compareAndSet(false, true)) return
        encoderCandidates.clear()
        encoderCandidates.addAll(selectEncoders(ffmpeg))
        synchronized(failedEncoders) { failedEncoders.clear() }
        encoderName = ""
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
                if (!recoverStartFailure(mode, e)) break
                continue
            }
            processRef.set(process)
            when (waitForStartupExit(mode, process)) {
                StartupExit.STOP -> break
                StartupExit.RETRY -> continue
                StartupExit.READ_OUTPUT -> Unit
            }
            readStdout(process)
            helperRef.getAndSet(null)?.let { runCatching { it.destroy() } }
            processRef.set(null)
            if (!running.get()) break
            if (!finishProcess(process, mode)) break
        }
        running.set(false)
    }

    /** 子进程在出流前退出时的处理结果：继续读输出、切换后重试、或结束循环。 */
    private enum class StartupExit { READ_OUTPUT, RETRY, STOP }

    /** 等子进程在启动窗口内退出并分流；未提前退出时返回 READ_OUTPUT 走正常读流。 */
    private fun waitForStartupExit(mode: CaptureMode, process: Process): StartupExit {
        if (!process.waitFor(1500, TimeUnit.MILLISECONDS) || !running.get() || restartRequested.get()) {
            return StartupExit.READ_OUTPUT
        }
        return if (handleEarlyExit(mode, process)) StartupExit.RETRY else StartupExit.STOP
    }

    private fun recoverStartFailure(mode: CaptureMode, e: Exception): Boolean {
        onError("FFmpeg 启动失败：${e.message}")
        val next = nextSafeEncoder(mode) ?: return false
        onError("启动失败，切换编码器 $next 重试")
        return true
    }

    /** 切换采集模式时清空编码器失败记录，让新模式从该模式的首选编码器重新开始。 */
    private fun setActiveMode(next: CaptureMode) {
        synchronized(fallbackLock) {
            if (activeMode == next) return
            activeMode = next
            synchronized(failedEncoders) { failedEncoders.clear() }
            encoderName = ""
        }
    }

    /** 进程还没出流就退出：ddagrab 先换安全编码器，编码器链耗尽后才回退 gdigrab。 */
    private fun handleEarlyExit(mode: CaptureMode, process: Process): Boolean {
        val code = process.exitValue()
        helperRef.getAndSet(null)?.let { runCatching { it.destroy() } }
        val err = stderrSnapshot()
        if (mode == CaptureMode.WINDOW_WGC && !wgcFallbackDone) {
            wgcFallbackDone = true
            setActiveMode(CaptureMode.WINDOW_GDIGRAB)
            onError("WGC 窗口捕获不可用（exit=$code），回退单窗口 GDI：$err")
            return true
        }
        if (mode == CaptureMode.WINDOW_GDIGRAB && !windowFallbackDone) {
            windowFallbackDone = true
            setActiveMode(CaptureMode.GDIGRAB)
            onError("窗口捕获不可用（exit=$code），回退桌面 gdigrab：$err")
            return true
        }
        if (mode == CaptureMode.DDAGRAB) {
            if (advanceDdagrabFallback("ddagrab 编码器 $encoderName 启动失败（exit=$code）", err)) return true
            onError("FFmpeg 提前退出（exit=$code）：$err")
            return false
        }
        val next = nextSafeEncoder(mode)
        if (next != null) {
            onError("$encoderName 启动失败（exit=$code），切换 $next：$err")
            return true
        }
        onError("FFmpeg 提前退出（exit=$code）：$err")
        return false
    }

    /** 正常读完 stdout 后的收尾：返回 true 表示需要按新的 activeMode/编码器重新拉起子进程。 */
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
        val err = stderrSnapshot()
        if (mode == CaptureMode.WINDOW_WGC && !wgcFallbackDone) {
            wgcFallbackDone = true
            setActiveMode(CaptureMode.WINDOW_GDIGRAB)
            onError("WGC 窗口捕获失败（exit=$code），回退单窗口 GDI：$err")
            return true
        }
        if (mode == CaptureMode.WINDOW_GDIGRAB && !windowFallbackDone) {
            windowFallbackDone = true
            setActiveMode(CaptureMode.GDIGRAB)
            onError("窗口捕获失败（exit=$code），回退桌面 gdigrab：$err")
            return true
        }
        if (mode == CaptureMode.DDAGRAB) {
            if (advanceDdagrabFallback("ddagrab 采集失败（exit=$code）", err)) return true
            onError("FFmpeg 退出（exit=$code）：$err")
            return false
        }
        val next = nextSafeEncoder(mode)
        if (next != null) {
            onError("$encoderName 退出（exit=$code），切换 $next：$err")
            return true
        }
        onError("FFmpeg 退出（exit=$code）：$err")
        return false
    }

    /**
     * ddagrab 失败时的统一递进：
     * 1. 保持 ddagrab，换下一个安全编码器；
     * 2. 安全编码器耗尽后，才回退桌面 gdigrab。
     *
     * 返回 true 表示 activeMode/encoderName 已经变化，调用方应重启子进程。
     */
    private fun advanceDdagrabFallback(reason: String, detail: String): Boolean = synchronized(fallbackLock) {
        if (activeMode != CaptureMode.DDAGRAB) return false
        val next = nextSafeEncoder(CaptureMode.DDAGRAB)
        if (next != null) {
            onError("$reason，保持 ddagrab 切换编码器 $next" + detailSuffix(detail))
            return true
        }
        if (!ddagrabFallbackDone) {
            ddagrabFallbackDone = true
            setActiveMode(CaptureMode.GDIGRAB)
            onError("$reason，编码器链已耗尽，回退 gdigrab" + detailSuffix(detail))
            return true
        }
        false
    }

    private fun detailSuffix(detail: String): String = if (detail.isBlank()) "" else "：$detail"

    /**
     * WGC helper 活着但迟迟不出帧（例如选中了受保护/最小化窗口，或 CreateForWindow 卡住）时，
     * 外层无帧看门狗调用这里切到单窗口 GDI，而不是直接掉到 JCodec。
     * 只允许从 WGC 切一次；窗口 GDI 再失败会由既有链路回退桌面 GDI。
     */
    fun fallbackFromWgc(reason: String): Boolean = synchronized(fallbackLock) {
        if (activeMode != CaptureMode.WINDOW_WGC || wgcFallbackDone) return false
        wgcFallbackDone = true
        setActiveMode(CaptureMode.WINDOW_GDIGRAB)
        lastFrameAt = 0L
        onError("$reason，回退单窗口 GDI")
        restartRequested.set(true)
        helperRef.getAndSet(null)?.let { runCatching { it.destroyForcibly() } }
        processRef.get()?.let { runCatching { it.destroyForcibly() } }
        true
    }

    /**
     * ddagrab 活着但迟迟不出帧（QSV/滤镜/桌面会话卡住）时，由外层看门狗调用。
     * 先换安全编码器，仍不行再回退 gdigrab；返回 true 表示已在同一实例内重排了采集链。
     */
    fun fallbackFromDdagrab(reason: String): Boolean = synchronized(fallbackLock) {
        if (activeMode != CaptureMode.DDAGRAB) return false
        if (!advanceDdagrabFallback(reason, stderrTailText())) return false
        lastFrameAt = 0L
        restartRequested.set(true)
        helperRef.getAndSet(null)?.let { runCatching { it.destroyForcibly() } }
        processRef.get()?.let { runCatching { it.destroyForcibly() } }
        true
    }

    /**
     * 采集档跟不上请求帧率时按能力夹住，并把事实报出去（T06819）。
     *
     * 不夹的后果不是「少几帧」：ffmpeg 会用重复帧把时间线补满，码率白花、
     * 发送端统计读数虚高，帧还成串到达——接收端延迟阶梯会把这看成「这一档画质跑不动」
     * 而一路降档（见 T06820）。显式选 `--capture gdi` 与自动回退走同一条夹取逻辑。
     *
     * 判据用 [sourceWidth]/[sourceHeight]（真正被抓取的面积）而不是编码输出尺寸：
     * 桌面 gdigrab 抓的是整屏，把输出缩到 720p 并不会让采集变快（实测如此）。
     */
    internal fun applyCaptureCeiling(mode: CaptureMode, sourceWidth: Int, sourceHeight: Int) {
        if (mode != CaptureMode.GDIGRAB && mode != CaptureMode.WINDOW_GDIGRAB) return
        if (sourceWidth < 1920 && sourceHeight < 1080) return
        val capped = minOf(fps, GDIGRAB_FPS_CEILING)
        if (capped == effectiveFps) return
        effectiveFps = capped
        onError("采集档 ${mode.name} 抓取 ${sourceWidth}x$sourceHeight，实测上限约 ${GDIGRAB_FPS_CEILING}fps，" +
            "已按 ${capped}fps 出帧（请求 ${fps}fps；输出缩到 ${width}x$height 不省采集，" +
            "继续按请求值只会补重复帧）")
    }

    /**
     * 本档实际抓取的面积：桌面 gdigrab 是整屏（与编码输出无关），窗口档按目标尺寸估。
     * 整屏尺寸读不到（无头会话/远程会话断开）时按全 HD 处理——宁可夹住也不让 ffmpeg 补重复帧。
     */
    private fun captureSourceSize(mode: CaptureMode): Pair<Int, Int> =
        if (mode == CaptureMode.GDIGRAB) desktopSourceSize() else width to height

    private fun desktopSourceSize(): Pair<Int, Int> = runCatching {
        val bounds = java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
            .defaultScreenDevice.defaultConfiguration.bounds
        bounds.width to bounds.height
    }.getOrDefault(1920 to 1080)

    /** 本实例实际出帧率：命令行 `-framerate` 与 GOP 都按它构造，展示画质档时也应以此为准。 */
    fun currentFps(): Int = effectiveFps

    /** 当前是否处在 GDI 回退链上；外层看门狗据此给一次重新出帧的宽限。 */
    fun isUsingGdiFallback(): Boolean =
        activeMode == CaptureMode.GDIGRAB && (wgcFallbackDone || ddagrabFallbackDone)

    private fun resolveMode(): CaptureMode = when (val mode = activeMode) {
        CaptureMode.AUTO -> {
            setActiveMode(CaptureMode.DDAGRAB)
            CaptureMode.DDAGRAB
        }
        CaptureMode.WINDOW_WGC -> {
            val helper = wgcHelper
            if (helper == null || !helper.isFile || windowHwnd <= 0L) {
                // WGC helper 缺失时直接退到桌面 GDI：单窗口 gdigrab 在窗口被遮住/
                // 跨屏负坐标时可能整进程崩溃，先保证可用的 GDI 回退链不断。
                onError("WGC helper 不可用，回退桌面 GDI")
                setActiveMode(CaptureMode.GDIGRAB)
                CaptureMode.GDIGRAB
            } else {
                mode
            }
        }
        else -> mode
    }

    /**
     * 按采集模式的安全优先级选择编码器。`h264_mf` 永远不参与选择；
     * 某个编码器失败后加入 [failedEncoders]，重启时不会再次选中它。
     */
    private fun encoderFor(mode: CaptureMode): String = synchronized(fallbackLock) {
        val chosen = synchronized(failedEncoders) {
            chooseEncoder(mode, encoderCandidates, failedEncoders)
        } ?: error("没有可用的安全编码器：mode=$mode candidates=$encoderCandidates")
        if (encoderName != chosen) encoderName = chosen
        chosen
    }

    private fun startProcess(mode: CaptureMode): Process {
        val encoder = encoderFor(mode)
        val args = ArrayList<String>()
        val source = captureSourceSize(mode)
        applyCaptureCeiling(mode, source.first, source.second)
        val effFps = effectiveFps
        args += listOf(
            ffmpeg.absolutePath,
            "-hide_banner", "-nostdin", "-loglevel", "warning",
            "-fflags", "nobuffer", "-flags", "low_delay",
        )
        appendInputArgs(args, mode, encoder, effFps)
        args += listOf(
            "-an",
            "-c:v", encoder,
            "-b:v", "${bitrateKbps}k",
            "-maxrate", "${bitrateKbps}k",
            "-bufsize", "${(bitrateKbps / 2).coerceAtLeast(512)}k",
            "-g", "${effFps * 2}",
            "-keyint_min", "${effFps * 2}",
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
        // 新进程从“未出帧”重新计时，避免重启后沿用上一个进程的最后出帧时间。
        lastFrameAt = 0L
        onError("FFmpeg 采集 ${mode.name}，编码器=$encoder")
        if (mode == CaptureMode.WINDOW_WGC) {
            try {
                startWgcHelper(process)
            } catch (e: Exception) {
                // helper 起不来时 FFmpeg 会一直等 stdin；必须回收子进程，避免 runLoop 重试时泄漏。
                runCatching { process.destroyForcibly() }
                throw e
            }
        } else {
            process.outputStream.close()
        }
        startFfmpegStderrThread(process)
        return process
    }

    private fun appendInputArgs(args: MutableList<String>, mode: CaptureMode, encoder: String, effFps: Int) {
        when (mode) {
            CaptureMode.WINDOW_WGC -> {
                check(windowHwnd > 0L) { "WGC 窗口句柄为空" }
                args += listOf(
                    "-f", "rawvideo",
                    PIX_FMT_ARG, "bgra",
                    "-s", "${width}x${height}",
                    // WGC helper 以显示器刷新率（通常 60Hz）推进 rawvideo；若这里也写目标 fps，
                    // FFmpeg 会把 60 帧当成 1 秒，实际输出反而翻倍，接收端解码队列会被灌满。
                    "-r", "60",
                    "-i", "pipe:0",
                    "-vf", "fps=$fps",
                )
            }
            CaptureMode.WINDOW_GDIGRAB -> appendGdigrabArgs(args, windowGdiInput(), effFps)
            CaptureMode.DDAGRAB -> {
                val downloaded = "hwdownload,format=bgra,scale=$width:$height:flags=fast_bilinear"
                val outputIndex = displayIndex.coerceAtLeast(0)
                args += listOf(
                    "-f", "lavfi",
                    "-i", "ddagrab=$outputIndex:framerate=$effFps:output_fmt=bgra",
                    "-vf", if (encoder == "h264_qsv") "$downloaded,format=nv12" else downloaded,
                )
            }
            else -> appendGdigrabArgs(args, "desktop", effFps)
        }
    }

    private fun windowGdiInput(): String = when {
        windowHwnd > 0L -> "hwnd=0x${windowHwnd.toString(16)}"
        !windowTitle.isNullOrBlank() -> "title=$windowTitle"
        else -> "desktop"
    }

    private fun appendGdigrabArgs(args: MutableList<String>, input: String, effFps: Int) {
        args += listOf(
            "-f", "gdigrab",
            "-framerate", "$effFps",
            "-draw_mouse", "1",
        )
        args += gdiCropArgs(displayIndex, displayBounds)
        args += listOf(
            "-i", input,
            "-vf", "scale=$width:$height:flags=fast_bilinear",
        )
    }

    private fun startFfmpegStderrThread(process: Process) {
        stderrThread = Thread({
            runCatching {
                BufferedReader(InputStreamReader(process.errorStream)).use { reader ->
                    while (running.get()) {
                        val line = reader.readLine() ?: break
                        if (line.isNotBlank()) {
                            recordStderr(line)
                            System.err.println("[ffmpeg] $line")
                        }
                    }
                }
            }
        }, "airmirror-ffmpeg-stderr").apply { isDaemon = true; start() }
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
        startWgcStderrThread(helperProcess)
        startWgcPumpThread(helperProcess, ffmpegProcess)
    }

    private fun startWgcStderrThread(helperProcess: Process) {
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
    }

    private fun startWgcPumpThread(helperProcess: Process, ffmpegProcess: Process) {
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
        onFrame(
            Encoded(
                config = packedConfig,
                payload = unit.payload,
                keyFrame = unit.keyFrame,
            ),
            System.nanoTime() / 1000,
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

    /** 等 stderr 线程把最后几行收进环形缓冲，避免直接和它抢同一个 Process 流。 */
    private fun stderrSnapshot(): String {
        runCatching { stderrThread?.join(120) }
        return stderrTailText()
    }

    private fun selectEncoders(ffmpeg: File): List<String> {
        val process = runCatching {
            ProcessBuilder(ffmpeg.absolutePath, "-hide_banner", "-encoders")
                .redirectErrorStream(true)
                .start()
        }.getOrNull() ?: return emptyList()

        // 读取放到独立线程，主线程只负责带超时的 waitFor；否则 ffmpeg 挂起时
        // readNBytes 会无限阻塞，整个发送端连“回退 JCodec”都走不到。
        val outputRef = AtomicReference("")
        val reader = Thread({
            outputRef.set(
                runCatching {
                    process.inputStream.readNBytes(64_000).toString(Charsets.UTF_8)
                }.getOrDefault(""),
            )
        }, "airmirror-ffmpeg-encoders").apply { isDaemon = true; start() }

        val exited = runCatching { process.waitFor(3, TimeUnit.SECONDS) }.getOrDefault(false)
        if (!exited) runCatching { process.destroyForcibly() }
        runCatching { reader.join(1_000) }

        val output = outputRef.get()
        val available = ArrayList<String>()
        // h264_mf 只记录，不进入 chooseEncoder 的安全候选；保留探测便于日志/诊断。
        if (output.contains("h264_mf")) available += "h264_mf"
        if (output.contains("h264_qsv")) available += "h264_qsv"
        if (output.contains("libopenh264")) available += "libopenh264"
        if (output.contains("libx264")) available += "libx264"
        return available
    }

    /** 标记当前编码器失败，并按当前采集模式选择下一个安全编码器；没有则返回 null。 */
    private fun nextSafeEncoder(mode: CaptureMode): String? = synchronized(fallbackLock) {
        synchronized(failedEncoders) {
            if (encoderName.isNotBlank()) failedEncoders += encoderName
            val next = chooseEncoder(mode, encoderCandidates, failedEncoders)
            if (next != null) encoderName = next
            next
        }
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
