package io.github.wangnan05563.airmirror.pc.update

import io.github.wangnan05563.airmirror.pc.PcTheme
import io.github.wangnan05563.airmirror.util.Json
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.text.SimpleDateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.KeyStroke
import javax.swing.SwingWorker
import java.awt.event.KeyEvent

/**
 * 「帮助 → 检查更新」与顶部更新条共用的接线层。
 *
 * 这一层只做三件事：把 [PcUpdateChecker] 的结果变成界面状态、把下载进度画出来、
 * 把安装器拉起来后退出自己。所有判定逻辑都在 [PcUpdate] / [PcDownload] 里，
 * 这样界面改动不会让版本比较与续传失去单测。
 */
class PcUpdateMenu(
    private val frame: JFrame,
    private val currentVersion: String?,
    private val banner: PcUpdateBanner? = null,
    private val checker: PcUpdateChecker = PcUpdateChecker(UrlHttpText(), currentVersion.orEmpty()),
) {
    private val updateItem = JMenuItem("检查更新…").apply {
        accelerator = KeyStroke.getKeyStroke(KeyEvent.VK_U, KeyEvent.CTRL_DOWN_MASK)
        addActionListener { checkAsync() }
    }

    /** 最近一次检查到的新版本；更新条的三个按钮都靠它决定下一步。 */
    private var pending: PcRelease? = null

    /** 已存在 `.part` 的下载目标：非 null 表示「继续下载」而不是重新确认。 */
    private var resumedTarget: Path? = null

    /** 用户点过「忽略此版本」的 tag：本次运行内不再冒更新条，菜单手动检查仍然有效。 */
    private var dismissedTag: String? = null

    private var checking = false

    init {
        banner?.onUpdate = { onBannerAction() }
        banner?.onNotes = { pending?.let { showNotes(it) } }
        banner?.onDismiss = { dismissedTag = pending?.tag }
    }

    fun build(): JMenuBar = JMenuBar().apply {
        add(
            JMenu("帮助(H)").apply {
                mnemonic = KeyEvent.VK_H
                add(updateItem)
                addSeparator()
                add(JMenuItem("关于 AirMirror PC").apply { addActionListener { showAbout() } })
            },
        )
    }

    /**
     * 启动静默检测：只在发现新版本时把更新条亮出来，已最新/断网都不打扰。
     *
     * 开发态（没有 VERSION 文件）直接跳过——拿假版本号去比，结论必然是「有新版」。
     */
    fun autoCheck() {
        val version = currentVersion
        if (version.isNullOrBlank()) return
        runCheck(version, silent = true)
    }

    private fun checkAsync() {
        // 开发态没有 VERSION 文件：拿假版本号去比必然得出「有新版」，不如直接说清楚
        val version = currentVersion
        if (version.isNullOrBlank()) {
            JOptionPane.showMessageDialog(
                frame,
                "当前为开发运行（未找到 VERSION 文件），跳过在线更新检查。\n" +
                    "打包后的便携版与安装版都带 VERSION，可在其中使用本功能。",
                "在线更新",
                JOptionPane.INFORMATION_MESSAGE,
            )
            return
        }
        runCheck(version, silent = false)
    }

    private fun runCheck(version: String, silent: Boolean) {
        if (checking) return
        checking = true
        // 静默检测也占用 checking；检查期间同步禁用菜单项，避免用户点击被防重入吞掉却无反馈。
        updateItem.isEnabled = false
        updateItem.text = "正在检查…"
        object : SwingWorker<PcUpdateResult, Unit>() {
            override fun doInBackground(): PcUpdateResult = checker.check()

            override fun done() {
                checking = false
                updateItem.isEnabled = true
                updateItem.text = "检查更新…"
                val result = runCatching { get() }.getOrElse {
                    // 静默检测失败不弹窗：开机就弹「连不上更新服务」只会让人烦
                    if (!silent) showError("检查更新失败：${it.message ?: it.javaClass.simpleName}")
                    return
                }
                handleCheckResult(result, version, silent)
            }
        }.execute()
    }

    private fun handleCheckResult(result: PcUpdateResult, version: String, silent: Boolean) {
        when (result) {
            is PcUpdateResult.UpToDate -> showUpToDate(version, silent)
            is PcUpdateResult.Failed -> if (!silent) showError(result.reason)
            is PcUpdateResult.Available -> onUpdateAvailable(result.release, version, silent)
        }
    }

    private fun showUpToDate(version: String, silent: Boolean) {
        if (silent) return
        JOptionPane.showMessageDialog(
            frame,
            "当前已是最新版本（v$version）。",
            "在线更新",
            JOptionPane.INFORMATION_MESSAGE,
        )
    }

    private fun onUpdateAvailable(release: PcRelease, version: String, silent: Boolean) {
        pending = release
        resumedTarget = null
        if (dismissedTag != release.tag) {
            banner?.showAvailable(
                tag = release.tag,
                currentVersion = version,
                sizeBytes = release.asset.sizeBytes,
            )
        }
        // 手动检查是用户主动问的结果，直接弹确认框；静默检测只挂更新条
        if (!silent) confirmDownload(version, release)
    }

    /** 更新条的按钮：暂停/失败态直接续传，发现新版本态先给确认框看更新说明。 */
    private fun onBannerAction() {
        val release = pending ?: return
        val target = resumedTarget
        if (target != null && PcDownload.partialBytes(target) > 0) {
            downloadAsync(release, target)
        } else {
            confirmDownload(currentVersion.orEmpty(), release)
        }
    }

    private fun confirmDownload(version: String, release: PcRelease) {
        val asset = release.asset
        val panel = JPanel(BorderLayout(0, 10)).apply {
            border = BorderFactory.createEmptyBorder(4, 4, 0, 4)
            add(
                JLabel(
                    "<html>发现新版本 <b>${release.tag}</b>（当前 v$version）<br>" +
                        "下载 ${asset.name}，大小约 ${formatBytes(asset.sizeBytes)}</html>",
                ),
                BorderLayout.NORTH,
            )
            if (release.notes.isNotBlank()) {
                add(
                    JScrollPane(
                        JTextArea(release.notes.take(4_000)).apply {
                            isEditable = false
                            lineWrap = true
                            wrapStyleWord = true
                            font = JLabel().font
                        },
                    ).apply { preferredSize = Dimension(PcTheme.scale(520), PcTheme.scale(180)) },
                    BorderLayout.CENTER,
                )
            }
        }
        val options = arrayOf(if (asset.isInstaller) "下载并安装" else "下载", "稍后")
        val choice = JOptionPane.showOptionDialog(
            frame,
            panel,
            "在线更新",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.INFORMATION_MESSAGE,
            null,
            options,
            options[0],
        )
        if (choice != 0) return
        val target = downloadTarget(asset.name) ?: run {
            showError("无法创建下载目录，请检查临时目录权限。")
            return
        }
        downloadAsync(release, target)
    }

    /**
     * 下载 → 校验 → 交给安装器。
     *
     * 目标文件固定是 `%TEMP%\AirMirror-PC-update\<资产名>`，`.part` 在同目录：
     * 中途暂停或断网后，下次点「继续下载」由 [PcDownload] 发 `Range` 续传，不再重下 38 MB。
     */
    private fun downloadAsync(release: PcRelease, target: Path) {
        val already = PcDownload.partialBytes(target)
        val progress = JProgressBar(0, 100).apply {
            isStringPainted = true
            string = if (already > 0) "从 ${formatBytes(already)} 处继续…" else "准备下载…"
        }
        val cancelButton = JButton("暂停")
        val dialog = JDialog(frame, "正在下载 ${release.asset.name}", false).apply {
            layout = BorderLayout(0, PcTheme.scale(8))
            background = PcTheme.surface
            add(progress, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(cancelButton) }, BorderLayout.SOUTH)
            (contentPane as javax.swing.JComponent).border = BorderFactory.createEmptyBorder(
                PcTheme.scale(14),
                PcTheme.scale(14),
                PcTheme.scale(10),
                PcTheme.scale(14),
            )
            // T08621：不再写死 520×110，pack() 后只兜一个可用下限。
            pack()
            minimumSize = Dimension(PcTheme.scale(420), height)
            setLocationRelativeTo(frame)
        }
        val cancelled = AtomicBoolean(false)
        val worker = object : SwingWorker<Long, Pair<Long, Long>>() {
            override fun doInBackground(): Long =
                PcDownload.download(
                    url = release.asset.url,
                    target = target,
                    expectedSize = release.asset.sizeBytes.takeIf { it > 0 },
                    expectedSha256 = release.asset.digest,
                    cancel = { cancelled.get() },
                    onProgress = { read, total -> publish(read to total) },
                )

            override fun process(chunks: List<Pair<Long, Long>>) {
                val (read, total) = chunks.last()
                val pct = if (total > 0) ((read * 100) / total).toInt().coerceIn(0, 100) else -1
                progress.isIndeterminate = pct < 0
                if (pct >= 0) progress.value = pct
                progress.string = if (pct >= 0) {
                    "${formatBytes(read)} / ${formatBytes(total)}（$pct%）"
                } else {
                    formatBytes(read)
                }
                banner?.updateProgress(read, total)
            }

            override fun done() {
                dialog.dispose()
                val error = runCatching { get() }.exceptionOrNull()?.let { unwrap(it) }
                when {
                    error is PcDownloadCancelled -> {
                        resumedTarget = target
                        banner?.showPaused(error.downloaded, error.total)
                        JOptionPane.showMessageDialog(
                            frame,
                            "已暂停下载：${formatBytes(error.downloaded)} 已在本地。\n" +
                                "点更新条上的「继续下载」会从断点接着传，不用重新开始。",
                            "在线更新",
                            JOptionPane.INFORMATION_MESSAGE,
                        )
                    }
                    error != null -> {
                        val reason = error.message ?: error.javaClass.simpleName
                        resumedTarget = if (PcDownload.partialBytes(target) > 0) target else null
                        banner?.showFailed(reason)
                        showError("下载失败：$reason")
                    }
                    else -> {
                        resumedTarget = null
                        banner?.reset()
                        promptInstall(release, target, runCatching { get() }.getOrDefault(0L))
                    }
                }
            }
        }
        cancelButton.addActionListener {
            cancelled.set(true)
            cancelButton.isEnabled = false
            cancelButton.text = "正在暂停…"
        }
        banner?.showDownloading(already, release.asset.sizeBytes)
        worker.execute()
        dialog.isVisible = true
    }

    /** `get()` 抛的是 `ExecutionException`，真正的原因裹在里面；界面文案要拿原因。 */
    private fun unwrap(error: Throwable): Throwable =
        if (error is java.util.concurrent.ExecutionException && error.cause != null) error.cause!! else error

    private fun showNotes(release: PcRelease) {
        val notes = release.notes.take(8_000).ifBlank { "该版本没有填写更新说明。" }
        val area = JTextArea(notes).apply {
            isEditable = false
            lineWrap = true
            wrapStyleWord = true
            font = JLabel().font
            caretPosition = 0
        }
        JOptionPane.showMessageDialog(
            frame,
            JScrollPane(area).apply { preferredSize = Dimension(PcTheme.scale(560), PcTheme.scale(240)) },
            "更新说明 ${release.tag}",
            JOptionPane.INFORMATION_MESSAGE,
        )
    }

    private fun promptInstall(release: PcRelease, file: Path, bytes: Long) {
        if (!release.asset.isInstaller) {
            JOptionPane.showMessageDialog(
                frame,
                "已下载便携包 ${file.fileName}（${formatBytes(bytes)}）。\n" +
                    "关闭 AirMirror PC 后解压覆盖原目录即可完成更新。",
                "在线更新",
                JOptionPane.INFORMATION_MESSAGE,
            )
            revealInExplorer(file.parent)
            return
        }
        val choice = JOptionPane.showOptionDialog(
            frame,
            "已下载 ${release.tag} 安装包（${formatBytes(bytes)}）。\n" +
                "点「立即安装」会退出当前程序并启动安装器，装完请重新打开。",
            "在线更新",
            JOptionPane.DEFAULT_OPTION,
            JOptionPane.INFORMATION_MESSAGE,
            null,
            arrayOf("立即安装", "打开所在文件夹", "稍后"),
            "立即安装",
        )
        when (choice) {
            0 -> launchInstaller(file)
            1 -> revealInExplorer(file.parent)
            else -> Unit
        }
    }

    /**
     * 不能同步启动安装器：NSIS 遇到被占用的 `app/lib` 会静默保留旧文件并返回 0。
     * 交给 [PcInstaller] 轮询当前 PID，确认本进程真正退出后再拉起安装器，避免用 2 秒延时赌 JVM 的退出速度。
     */
    private fun launchInstaller(file: Path) {
        val failure = runCatching {
            PcInstaller.launchAfterExit(file)
        }.exceptionOrNull()
        if (failure != null) {
            // 锁冲突、路径含 %、文件名非 ASCII 等都是可解释的拒绝，直接说原因比千篇一律“无法启动”有用。
            val hint = failure.message?.takeIf { it.isNotBlank() }
                ?: "无法启动安装器。请手动运行：${file.toAbsolutePath()}"
            showError(hint)
            return
        }
        frame.dispose()
        System.exit(0)
    }

    private fun showAbout() {
        val info = buildInfo()
        val version = currentVersion ?: "开发运行（未找到 VERSION）"
        JOptionPane.showMessageDialog(
            frame,
            "<html><b>AirMirror PC</b> v$version<br>" +
                (info.commit?.let { "构建：$it" }?.plus("<br>") ?: "") +
                (info.builtAt?.let { "时间：$it<br>" } ?: "") +
                "仓库：github.com/wangnan05563/AirMirror<br>" +
                "许可：Apache-2.0（未签名构建，安装时系统会提示未知来源）</html>",
            "关于 AirMirror PC",
            JOptionPane.INFORMATION_MESSAGE,
        )
    }

    private fun revealInExplorer(dir: Path) {
        runCatching { ProcessBuilder("explorer.exe", dir.toAbsolutePath().toString()).start() }
    }

    private fun showError(message: String) {
        JOptionPane.showMessageDialog(frame, message, "在线更新", JOptionPane.WARNING_MESSAGE)
    }

    private fun downloadTarget(name: String): Path? = runCatching {
        val dir = Paths.get(System.getProperty("java.io.tmpdir"), "AirMirror-PC-update")
        Files.createDirectories(dir)
        dir.resolve(PcDownload.safeFileName(name))
    }.getOrNull()

    private data class BuildInfo(val commit: String?, val builtAt: String?)

    /** BUILD-INFO.json 由打包脚本写入，带 BOM；开发态没有这个文件，返回空即可。 */
    private fun buildInfo(): BuildInfo {
        val home = PcVersionFile.appHome(
            runCatching {
                Paths.get(PcUpdateMenu::class.java.protectionDomain.codeSource.location.toURI())
            }.getOrNull(),
        ) ?: return BuildInfo(null, null)
        val file = home.resolve("BUILD-INFO.json")
        if (!Files.isRegularFile(file)) return BuildInfo(null, null)
        val text = runCatching {
            Files.readAllBytes(file).toString(Charsets.UTF_8).trimStart('\uFEFF')
        }.getOrNull() ?: return BuildInfo(null, null)
        val root = runCatching { Json.parse(text) }.getOrNull() ?: return BuildInfo(null, null)
        val commit = root.text("commit")?.take(12)?.takeIf { it.isNotBlank() }
        val builtAt = root.text("builtAt")?.let { raw ->
            runCatching {
                val parsed = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss").parse(raw.take(19))
                SimpleDateFormat("yyyy-MM-dd HH:mm").format(parsed ?: Date())
            }.getOrNull()
        }
        return BuildInfo(commit, builtAt)
    }
}
