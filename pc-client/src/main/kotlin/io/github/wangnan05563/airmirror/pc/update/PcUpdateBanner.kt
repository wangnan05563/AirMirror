package io.github.wangnan05563.airmirror.pc.update

import io.github.wangnan05563.airmirror.pc.PcCard
import io.github.wangnan05563.airmirror.pc.PcTheme
import java.awt.Dimension
import java.awt.Font
import javax.swing.JButton
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JProgressBar
import net.miginfocom.swing.MigLayout

/** 人类可读的体积；两端提示文案与进度共用一处，免得「38.3 MB」与「38392795 B」同时出现。 */
internal fun formatBytes(bytes: Long): String = when {
    bytes <= 0 -> "未知大小"
    bytes >= 1024L * 1024 -> String.format("%.1f MB", bytes / 1024.0 / 1024.0)
    else -> String.format("%.0f KB", bytes / 1024.0)
}

/**
 * 主界面顶部的更新条（PRD 通用需求「检测到新版本后增加更新按钮」）。
 *
 * 之前只有「帮助 → 检查更新」这一条主动入口：用户不点菜单，就永远不会知道自己落后了几个版本。
 * 这条常驻提示在**启动静默检测**发现新版本后自己冒出来，一个按钮就能下完装完。
 *
 * 本类只有界面状态，不做任何网络与版本判断；状态切换都是幂等的，方便在
 * 检查 → 下载 → 暂停 → 重试之间来回切。
 *
 * T08621：改用统一主题的浅蓝提示卡，尺寸随内容与 DPI 缩放，不占常态高度。
 */
class PcUpdateBanner : PcCard(MigLayout("insets 0, gap ${PcTheme.scale(10)}, fillx", "[grow,fill][]")) {
    /** 点「立即更新 / 继续下载 / 重试」，三种状态的按钮共用这一个回调。 */
    var onUpdate: (() -> Unit)? = null

    /** 点「更新说明」。 */
    var onNotes: (() -> Unit)? = null

    /** 点「忽略此版本」：本次运行内不再提示。 */
    var onDismiss: (() -> Unit)? = null

    private val titleLabel = JLabel(" ").apply {
        font = PcTheme.font(13f)
        foreground = PcTheme.textPrimary
    }

    private val progressBar = JProgressBar(0, 100).apply {
        isStringPainted = true
        isVisible = false
        preferredSize = Dimension(PcTheme.scale(180), PcTheme.scale(16))
    }

    private val updateButton = JButton("立即更新").apply {
        addActionListener { onUpdate?.invoke() }
        font = PcTheme.font(13f, bold = true)
    }

    private val notesButton = JButton("更新说明").apply {
        addActionListener { onNotes?.invoke() }
        font = PcTheme.font(13f)
    }

    private val dismissButton = JButton("忽略此版本").apply {
        addActionListener {
            // 必须是 this@PcUpdateBanner：在 apply 作用域里写 isVisible 改的是按钮自己，
            // 结果就是点了「忽略」只有按钮消失、整条还在
            this@PcUpdateBanner.isVisible = false
            onDismiss?.invoke()
        }
        font = PcTheme.font(13f)
    }

    init {
        style(background = PcTheme.accentSoft, borderColor = PcTheme.accentLine, paddingDp = 8)
        add(titleLabel, "growx, pushx")
        add(
            JPanel(MigLayout("insets 0, gap ${PcTheme.scale(8)}, fillx", "[][][][]")).apply {
                isOpaque = false
                add(progressBar, "")
                add(updateButton, "")
                add(notesButton, "")
                add(dismissButton, "")
            },
            "align right",
        )
        isVisible = false
    }

    /** 发现新版本：常驻显示，直到用户更新或主动忽略。 */
    fun showAvailable(tag: String, currentVersion: String, sizeBytes: Long) {
        titleLabel.text = "<html>发现新版本 <b>${escape(tag)}</b>（当前 v${escape(currentVersion)}）" +
            "，安装包 ${formatBytes(sizeBytes)}</html>"
        progressBar.isVisible = false
        updateButton.text = "立即更新"
        updateButton.isEnabled = true
        notesButton.isVisible = true
        dismissButton.isVisible = true
        reveal()
    }

    /** 下载中：进度条可见，按钮变灰，避免重复点出两条下载线程。 */
    fun showDownloading(read: Long, total: Long) {
        titleLabel.text = "<html>正在下载更新包… ${formatBytes(read)} / ${formatBytes(total)}</html>"
        progressBar.isVisible = true
        progressBar.isIndeterminate = total <= 0
        progressBar.value = percentOf(read, total)
        progressBar.string = if (total > 0) "${percentOf(read, total)}%" else "下载中…"
        updateButton.text = "下载中…"
        updateButton.isEnabled = false
        notesButton.isVisible = false
        dismissButton.isVisible = false
        reveal()
    }

    fun updateProgress(read: Long, total: Long) {
        titleLabel.text = "<html>正在下载更新包… ${formatBytes(read)} / ${formatBytes(total)}</html>"
        progressBar.isIndeterminate = total <= 0
        progressBar.value = percentOf(read, total)
        progressBar.string = if (total > 0) "${percentOf(read, total)}%" else "下载中…"
    }

    /** 用户暂停或断网中断：已下部分留着，按钮变「继续下载」，点了走 Range 续传。 */
    fun showPaused(read: Long, total: Long) {
        titleLabel.text = "<html>更新包已暂停：已下载 ${formatBytes(read)}" +
            (if (total > 0) " / ${formatBytes(total)}" else "") + "，继续后从断点接着传</html>"
        progressBar.isVisible = true
        progressBar.isIndeterminate = false
        progressBar.value = percentOf(read, total)
        progressBar.string = if (total > 0) "${percentOf(read, total)}%" else "已暂停"
        updateButton.text = "继续下载"
        updateButton.isEnabled = true
        notesButton.isVisible = false
        dismissButton.isVisible = true
        reveal()
    }

    /** 失败：给出原因和重试入口，不把用户晾在一条不会变的状态上。 */
    fun showFailed(reason: String) {
        titleLabel.text = "<html>更新失败：${escape(reason)}</html>"
        progressBar.isVisible = false
        updateButton.text = "重试"
        updateButton.isEnabled = true
        notesButton.isVisible = false
        dismissButton.isVisible = true
        reveal()
    }

    fun reset() {
        isVisible = false
        progressBar.isVisible = false
    }

    /** 供冒烟与单测读状态，避免为了断言去反射翻组件树。 */
    fun titleText(): String = titleLabel.text
    fun actionText(): String = updateButton.text
    fun updateEnabled(): Boolean = updateButton.isEnabled
    fun progressVisible(): Boolean = progressBar.isVisible
    fun progressValue(): Int = progressBar.value

    private fun reveal() {
        isVisible = true
        // 显示后让父容器重算布局：窗口是按「无更新条」的高度 pack 出来的，
        // 不 revalidate 的话新出现的一行会被挤到表单上
        parent?.revalidate()
        parent?.repaint()
        repaint()
    }

    private fun percentOf(read: Long, total: Long): Int =
        if (total <= 0) 0 else ((read * 100) / total).toInt().coerceIn(0, 100)

    /** JLabel 的 HTML 只认这几个实体；tag 与错误文案里出现 `&`/`<` 会把整行吃成空白。 */
    private fun escape(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
}
