package io.github.wangnan05563.airmirror.pc.update

import io.github.wangnan05563.airmirror.util.Json
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.Insets
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.text.SimpleDateFormat
import java.util.Date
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

/**
 * 「帮助 → 检查更新」的 Swing 接线。
 *
 * 这一层只做三件事：把 [PcUpdateChecker] 的结果变成对话框、把下载进度画出来、
 * 把安装器拉起来后退出自己。所有判定逻辑都在 [PcUpdate] 里，UI 改动不该让它失去单测。
 */
class PcUpdateMenu(
    private val frame: JFrame,
    private val currentVersion: String?,
    private val checker: PcUpdateChecker = PcUpdateChecker(UrlHttpText(), currentVersion.orEmpty()),
) {
    private val updateItem = JMenuItem("检查更新…").apply {
        accelerator = KeyStroke.getKeyStroke(KeyEvent.VK_U, KeyEvent.CTRL_DOWN_MASK)
        addActionListener { checkAsync() }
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
        updateItem.isEnabled = false
        updateItem.text = "正在检查…"
        object : SwingWorker<PcUpdateResult, Unit>() {
            override fun doInBackground(): PcUpdateResult = checker.check()

            override fun done() {
                updateItem.isEnabled = true
                updateItem.text = "检查更新…"
                val result = runCatching { get() }.getOrElse {
                    showError("检查更新失败：${it.message ?: it.javaClass.simpleName}")
                    return
                }
                when (result) {
                    is PcUpdateResult.UpToDate -> JOptionPane.showMessageDialog(
                        frame,
                        "当前已是最新版本（v$version）。",
                        "在线更新",
                        JOptionPane.INFORMATION_MESSAGE,
                    )
                    is PcUpdateResult.Failed -> showError(result.reason)
                    is PcUpdateResult.Available -> confirmDownload(version, result.release)
                }
            }
        }.execute()
    }

    private fun confirmDownload(version: String, release: PcRelease) {
        val asset = release.asset
        val panel = JPanel(BorderLayout(0, 10)).apply {
            border = BorderFactory.createEmptyBorder(4, 4, 0, 4)
            add(
                JLabel(
                    "<html>发现新版本 <b>${release.tag}</b>（当前 v$version）<br>" +
                        "下载 ${asset.name}，大小约 ${formatSize(asset.sizeBytes)}</html>",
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
                    ).apply { preferredSize = Dimension(520, 180) },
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
        if (choice == 0) downloadAsync(release)
    }

    private fun downloadAsync(release: PcRelease) {
        val target = downloadTarget(release.asset.name) ?: run {
            showError("无法创建下载目录，请检查临时目录权限。")
            return
        }
        val progress = JProgressBar(0, 100).apply { isStringPainted = true; string = "准备下载…" }
        val cancelButton = JButton("取消")
        val dialog = JDialog(frame, "正在下载 ${release.asset.name}", false).apply {
            layout = BorderLayout(0, 8)
            add(progress, BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.RIGHT)).apply { add(cancelButton) }, BorderLayout.SOUTH)
            (contentPane as javax.swing.JComponent).border = BorderFactory.createEmptyBorder(14, 14, 10, 14)
            setSize(520, 110)
            setLocationRelativeTo(frame)
        }
        val worker = object : SwingWorker<Long, Int>() {
            override fun doInBackground(): Long =
                PcDownload.download(release.asset.url, target, onProgress = { read, total ->
                    val pct = if (total > 0) ((read * 100) / total).toInt() else -1
                    publish(pct)
                })

            override fun process(chunks: List<Int>) {
                val pct = chunks.last()
                progress.isIndeterminate = pct < 0
                if (pct >= 0) progress.value = pct
                progress.string = if (pct >= 0) "已下载 $pct%" else "正在下载…"
            }

            override fun done() {
                dialog.dispose()
                if (isCancelled) {
                    JOptionPane.showMessageDialog(frame, "已取消下载。", "在线更新", JOptionPane.INFORMATION_MESSAGE)
                    return
                }
                val bytes = runCatching { get() }.getOrElse {
                    showError("下载失败：${it.message ?: it.javaClass.simpleName}")
                    return
                }
                promptInstall(release, target, bytes)
            }
        }
        cancelButton.addActionListener { worker.cancel(true) }
        worker.execute()
        dialog.isVisible = true
    }

    private fun promptInstall(release: PcRelease, file: Path, bytes: Long) {
        if (!release.asset.isInstaller) {
            JOptionPane.showMessageDialog(
                frame,
                "已下载便携包 ${file.fileName}（${formatSize(bytes)}）。\n" +
                    "关闭 AirMirror PC 后解压覆盖原目录即可完成更新。",
                "在线更新",
                JOptionPane.INFORMATION_MESSAGE,
            )
            revealInExplorer(file.parent)
            return
        }
        val choice = JOptionPane.showOptionDialog(
            frame,
            "已下载 ${release.tag} 安装包（${formatSize(bytes)}）。\n" +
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
     * 先退出自己，再让安装器覆盖 `app\lib` 下的 jar。
     *
     * NSIS 脚本没有「关闭正在运行的程序」逻辑，jar 被占用时 `SetOverwrite on` 会直接失败；
     * 所以不能同步启动安装器，要留 2 秒让本进程退干净。`ping` 是本机没有 `timeout`
     * 权限时的稳妥延时（`timeout` 在无控制台的 detached 进程里会报「输入重定向错误」）。
     */
    private fun launchInstaller(file: Path) {
        val command = "ping -n 3 127.0.0.1 >nul & start \"\" \"${file.toAbsolutePath()}\""
        val started = runCatching {
            ProcessBuilder("cmd.exe", "/c", command).start()
        }.isSuccess
        if (!started) {
            showError("无法启动安装器。请手动运行：${file.toAbsolutePath()}")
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

    private fun formatSize(bytes: Long): String = when {
        bytes <= 0 -> "未知大小"
        bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
        else -> String.format("%.0f KB", bytes / 1024.0)
    }
}
