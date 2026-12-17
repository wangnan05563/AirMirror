package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.FileErrorCode
import io.github.wangnan05563.airmirror.protocol.FilePacketCodec
import io.github.wangnan05563.airmirror.protocol.FileTransferSession
import java.awt.Dimension
import java.awt.Font
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JProgressBar
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.WindowConstants
import javax.swing.Timer
import javax.swing.border.EmptyBorder
import net.miginfocom.swing.MigLayout

private const val LAYOUT_GROW_FILL = "[grow,fill]"
private const val LAYOUT_FILL_PUSH = "growx, growy, pushy"


/**
 * PC 双栏文件工作区（T08576 / FR-16）：左栏本机目录、右栏手机目录，中间上传/下载。
 *
 * 只展示相对路径与文件名：手机端的完整路径不进入界面与日志。
 * 窗口关闭即取消未完成任务，避免用户以为已停止、后台却继续读写。
 *
 * T08621：去掉固定 960×620 与本机栏写死 400 宽；两栏按比例伸缩，<980dp 自动单列，
 * 列表与任务区随窗口高度分配剩余空间。
 */
class FileTransferWindow(
    owner: java.awt.Frame,
    private val session: FileTransferSession,
    peerName: String,
) : JFrame("文件传输 - $peerName") {

    init {
        BrandIcon.install(this)
    }

    private val localPathLabel = JLabel().apply {
        font = PcTheme.font(12f)
        foreground = PcTheme.textSecondary
    }
    private val localModel = DefaultListModel<File>()
    private val localList = JList(localModel)

    private val remotePathLabel = JLabel().apply {
        font = PcTheme.font(12f)
        foreground = PcTheme.textSecondary
    }
    private val remoteModel = DefaultListModel<FilePacketCodec.Entry>()
    private val remoteList = JList(remoteModel)
    private val statusLabel = JLabel(" ").apply {
        font = PcTheme.font(12f)
        foreground = PcTheme.textSecondary
    }
    private val progressBar = JProgressBar(0, 100)
    private val taskArea = JTextArea().apply {
        isEditable = false
        rows = 6
        lineWrap = true
        wrapStyleWord = true
        font = Font(Font.MONOSPACED, Font.PLAIN, 12)
        background = PcTheme.logBackground
        foreground = PcTheme.logText
        caretColor = PcTheme.logText
        border = EmptyBorder(
            PcTheme.scale(8),
            PcTheme.scale(12),
            PcTheme.scale(8),
            PcTheme.scale(12),
        )
    }

    private var localDir: File = File(System.getProperty("user.home"))
    private var remotePath: String = ""
    private var remoteEntries: List<FilePacketCodec.Entry> = emptyList()
    private var narrowLayout: Boolean? = null

    /** 两栏容器：宽屏左右并排，窄屏折成上下两栏。 */
    private val columns = JPanel()
    private val taskCard = PcCard()

    private val refreshTimer = Timer(500) { refreshTasks() }

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        contentPane.background = PcTheme.surface
        (rootPane as javax.swing.JComponent).border = BorderFactory.createEmptyBorder(
            PcTheme.scale(14),
            PcTheme.scale(14),
            PcTheme.scale(14),
            PcTheme.scale(14),
        )

        columns.isOpaque = false
        columns.layout = MigLayout(
            "insets 0, gap ${PcTheme.scale(12)}, fill",
            "[grow,fill,45%][grow,fill,55%]",
            LAYOUT_GROW_FILL,
        )
        columns.add(buildLocalPanel(), LAYOUT_FILL_PUSH)
        columns.add(buildRemotePanel(), LAYOUT_FILL_PUSH)

        taskCard.layout = MigLayout("insets 0, gapy ${PcTheme.scale(8)}, fillx, wrap 1", LAYOUT_GROW_FILL)
        taskCard.add(PcUi.cardTitle("任务"), "growx")
        taskCard.add(statusLabel, "growx")
        taskCard.add(
            JScrollPane(taskArea).apply {
                border = BorderFactory.createLineBorder(PcTheme.line, PcTheme.scale(1), true)
                viewport.background = PcTheme.logBackground
                minimumSize = Dimension(0, PcTheme.scale(90))
            },
            LAYOUT_FILL_PUSH,
        )
        val bottom = JPanel(
            MigLayout("insets 0, gap ${PcTheme.scale(8)}, fillx", "[grow,fill][]"),
        ).apply {
            isOpaque = false
            add(progressBar, "growx")
            add(JButton("取消当前任务").apply { addActionListener { cancelActive() } }, "")
        }
        taskCard.add(bottom, "growx")

        val body = object : JPanel(
            MigLayout("insets 0, gap ${PcTheme.scale(12)}, fill, wrap 1", LAYOUT_GROW_FILL),
        ), javax.swing.Scrollable {
            init {
                isOpaque = false
                add(columns, LAYOUT_FILL_PUSH)
                add(taskCard, "growx")
            }

            override fun getPreferredScrollableViewportSize(): Dimension = preferredSize

            override fun getScrollableUnitIncrement(
                visibleRect: java.awt.Rectangle,
                orientation: Int,
                direction: Int,
            ): Int = PcTheme.scale(16)

            override fun getScrollableBlockIncrement(
                visibleRect: java.awt.Rectangle,
                orientation: Int,
                direction: Int,
            ): Int = visibleRect.height

            override fun getScrollableTracksViewportWidth(): Boolean = true

            // 宽屏让内容直接填满视口，保留原有“任务卡始终可见”的首屏；
            // 窄屏才允许纵向滚动，避免单列后任务卡被窗口底边裁掉。
            override fun getScrollableTracksViewportHeight(): Boolean =
                width >= PcTheme.scale(980)
        }
        contentPane = JScrollPane(body).apply {
            border = BorderFactory.createEmptyBorder()
            viewport.background = PcTheme.surface
            verticalScrollBarPolicy = JScrollPane.VERTICAL_SCROLLBAR_AS_NEEDED
            horizontalScrollBarPolicy = JScrollPane.HORIZONTAL_SCROLLBAR_NEVER
        }

        session.onListResult = { path, entries, code ->
            SwingUtilities.invokeLater {
                if (path == remotePath) {
                    remoteEntries = entries
                    renderRemote()
                    statusLabel.text = code.takeIf { it.isNotEmpty() }
                        ?.let { FileErrorCode.readable(it) }
                        ?: "已加载 ${entries.size} 项"
                }
            }
        }
        session.onTasksChanged = { SwingUtilities.invokeLater { refreshTasks() } }
        session.onNotice = { message -> SwingUtilities.invokeLater { statusLabel.text = message } }

        refreshLocal()
        refreshRemote()
        refreshTasks()
        refreshTimer.start()
        pack()
        // 初始尺寸只定观感；两栏比例与列表高度随窗口变化重排。
        setSize(maxOf(width, PcTheme.scale(960)), maxOf(height, PcTheme.scale(620)))
        minimumSize = Dimension(PcTheme.scale(720), PcTheme.scale(480))
        addComponentListener(object : ComponentAdapter() {
            override fun componentResized(e: ComponentEvent) = applyResponsiveLayout()
        })
        applyResponsiveLayout()
        setLocationRelativeTo(owner)
    }

    private fun buildLocalPanel(): JPanel {
        val panel = PcCard(MigLayout("insets 0, gapy ${PcTheme.scale(8)}, fillx, wrap 1", LAYOUT_GROW_FILL))
        panel.add(PcUi.cardTitle("本机", "上传源"), "growx")
        panel.add(localPathLabel, "growx")

        val buttons = JPanel(
            MigLayout("insets 0, gap ${PcTheme.scale(6)}, fillx", "[][]"),
        ).apply {
            isOpaque = false
            add(JButton("上一级").apply { addActionListener { openLocalParent() } }, "")
            add(JButton("刷新").apply { addActionListener { refreshLocal() } }, "")
        }
        panel.add(buttons, "growx")

        localList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        localList.cellRenderer = LocalFileRenderer()
        localList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (event.clickCount == 2) {
                    val file = localList.selectedValue ?: return
                    if (file.isDirectory) {
                        localDir = file
                        refreshLocal()
                    }
                }
            }
        })
        panel.add(
            JScrollPane(localList).apply {
                border = BorderFactory.createLineBorder(PcTheme.line, PcTheme.scale(1), true)
                minimumSize = Dimension(0, PcTheme.scale(160))
            },
            LAYOUT_FILL_PUSH,
        )
        panel.add(
            JButton("上传到手机 →").apply {
                addActionListener { uploadSelected() }
                font = PcTheme.font(14f, bold = true)
                background = PcTheme.accent
                foreground = java.awt.Color.WHITE
                putClientProperty("JButton.buttonType", "roundRect")
            },
            "growx",
        )
        return panel
    }

    private fun buildRemotePanel(): JPanel {
        val panel = PcCard(MigLayout("insets 0, gapy ${PcTheme.scale(8)}, fillx, wrap 1", LAYOUT_GROW_FILL))
        panel.add(PcUi.cardTitle("手机", "只显示相对路径"), "growx")
        panel.add(remotePathLabel, "growx")

        val buttons = JPanel(
            MigLayout("insets 0, gap ${PcTheme.scale(6)}, fillx", "[][]"),
        ).apply {
            isOpaque = false
            add(JButton("上一级").apply { addActionListener { openRemoteParent() } }, "")
            add(JButton("刷新").apply { addActionListener { refreshRemote() } }, "")
        }
        panel.add(buttons, "growx")

        remoteList.selectionMode = ListSelectionModel.SINGLE_SELECTION
        remoteList.cellRenderer = RemoteEntryRenderer()
        remoteList.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(event: MouseEvent) {
                if (event.clickCount == 2) {
                    val entry = remoteList.selectedValue ?: return
                    if (entry.dir) {
                        remotePath = joinRemote(remotePath, entry.name)
                        refreshRemote()
                    }
                }
            }
        })
        panel.add(
            JScrollPane(remoteList).apply {
                border = BorderFactory.createLineBorder(PcTheme.line, PcTheme.scale(1), true)
                minimumSize = Dimension(0, PcTheme.scale(160))
            },
            LAYOUT_FILL_PUSH,
        )
        panel.add(
            JButton("← 下载到电脑").apply {
                addActionListener { downloadSelected() }
                font = PcTheme.font(14f, bold = true)
            },
            "growx",
        )
        return panel
    }

    private fun applyResponsiveLayout() {
        if (width <= 0) return
        val narrow = width < PcTheme.scale(980)
        if (narrow == narrowLayout) return
        narrowLayout = narrow

        // MigLayout 的 setColumnConstraints 只改约束缓存，不会把已添加的两栏组件
        // 重新按新列数摆放；必须重建布局并把现有组件按新方向重新加入。
        val localPanel = columns.getComponent(0)
        val remotePanel = columns.getComponent(1)
        columns.removeAll()
        columns.layout = MigLayout(
            "insets 0, gap ${PcTheme.scale(12)}, fill, wrap ${if (narrow) 1 else 2}",
            if (narrow) LAYOUT_GROW_FILL else "[grow,fill,45%][grow,fill,55%]",
            if (narrow) "[grow,fill][grow,fill]" else LAYOUT_GROW_FILL,
        )
        columns.add(localPanel, LAYOUT_FILL_PUSH)
        columns.add(remotePanel, LAYOUT_FILL_PUSH)
        columns.revalidate()
        columns.repaint()
    }

    private fun refreshLocal() {
        localPathLabel.text = localDir.absolutePath
        localModel.clear()
        val entries = localDir.listFiles()
            ?.sortedWith(compareBy<File>({ !it.isDirectory }, { it.name.lowercase() }))
            .orEmpty()
        entries.forEach { localModel.addElement(it) }
    }

    private fun openLocalParent() {
        localDir.parentFile?.let {
            localDir = it
            refreshLocal()
        }
    }

    private fun refreshRemote() {
        remotePathLabel.text = "/$remotePath"
        remoteModel.clear()
        remoteEntries = emptyList()
        statusLabel.text = "正在读取手机目录…"
        session.requestList(remotePath)
    }

    private fun openRemoteParent() {
        if (remotePath.isEmpty()) return
        remotePath = parentRemote(remotePath)
        refreshRemote()
    }

    private fun renderRemote() {
        remoteModel.clear()
        remoteEntries.forEach { remoteModel.addElement(it) }
    }

    private fun uploadSelected() {
        val file = localList.selectedValue ?: run {
            statusLabel.text = "先选择要上传的文件"
            return
        }
        if (!file.isFile) {
            statusLabel.text = "只支持上传单个文件"
            return
        }
        val taskId = session.upload(file, remotePath)
        statusLabel.text = if (taskId == null) "无法发起上传" else "已发起上传：${file.name}"
        refreshTasks()
    }

    private fun downloadSelected() {
        val entry = remoteList.selectedValue ?: run {
            statusLabel.text = "先选择要下载的文件"
            return
        }
        if (entry.dir) {
            statusLabel.text = "目录不能直接下载，请进入后选择文件"
            return
        }
        val taskId = session.requestDownload(joinRemote(remotePath, entry.name))
        statusLabel.text = if (taskId == null) "无法发起下载" else "已发起下载：${entry.name}"
        refreshTasks()
    }

    private fun cancelActive() {
        val active = session.tasksSnapshot().firstOrNull {
            it.status == FileTransferSession.Status.WAITING || it.status == FileTransferSession.Status.RUNNING
        } ?: return
        session.cancel(active.id)
        statusLabel.text = "已取消：${active.name}"
        refreshTasks()
    }

    private fun refreshTasks() {
        val tasks = session.tasksSnapshot()
        taskArea.text = tasks.joinToString("\n") { task ->
            val direction = if (task.direction == FileTransferSession.Direction.SEND) "上传" else "下载"
            val state = when (task.status) {
                FileTransferSession.Status.WAITING -> "等待对方"
                FileTransferSession.Status.RUNNING -> "传输中"
                FileTransferSession.Status.COMPLETED -> "已完成"
                FileTransferSession.Status.FAILED -> "失败"
                FileTransferSession.Status.CANCELLED -> "已取消"
            }
            val error = if (task.errorCode.isEmpty()) "" else "（${task.errorText}）"
            "$direction  ${task.name}  ${task.progressPercent}%  $state$error"
        }.ifEmpty { "暂无文件任务" }
        val active = tasks.firstOrNull {
            it.status == FileTransferSession.Status.WAITING || it.status == FileTransferSession.Status.RUNNING
        }
        progressBar.value = active?.progressPercent ?: 0
        progressBar.isVisible = active != null
    }

    private fun joinRemote(base: String, name: String): String =
        if (base.isEmpty()) name else "$base/$name"

    private fun parentRemote(path: String): String =
        if (!path.contains('/')) "" else path.substringBeforeLast('/')

    private fun formatSize(bytes: Long): String = when {
        bytes < 1024L -> "$bytes B"
        bytes < 1024L * 1024L -> "${bytes / 1024L} KB"
        else -> String.format("%.1f MB", bytes / (1024.0 * 1024.0))
    }

    private inner class LocalFileRenderer : javax.swing.DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>?,
            value: Any?,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean,
        ): java.awt.Component {
            val file = value as? File
            val label = if (file == null) "" else if (file.isDirectory) "[目录] ${file.name}" else "${file.name}  (${formatSize(file.length())})"
            return super.getListCellRendererComponent(list, label, index, isSelected, cellHasFocus)
        }
    }

    private inner class RemoteEntryRenderer : javax.swing.DefaultListCellRenderer() {
        override fun getListCellRendererComponent(
            list: JList<*>?,
            value: Any?,
            index: Int,
            isSelected: Boolean,
            cellHasFocus: Boolean,
        ): java.awt.Component {
            val entry = value as? FilePacketCodec.Entry
            val label = if (entry == null) "" else if (entry.dir) "[目录] ${entry.name}" else "${entry.name}  (${formatSize(entry.size)})"
            return super.getListCellRendererComponent(list, label, index, isSelected, cellHasFocus)
        }
    }

    override fun dispose() {
        refreshTimer.stop()
        session.onListResult = null
        session.onTasksChanged = null
        session.onNotice = null
        // 关闭窗口视为用户停止本次文件工作：未完成任务全部取消并清理临时文件。
        session.tasksSnapshot()
            .filter { it.status == FileTransferSession.Status.WAITING || it.status == FileTransferSession.Status.RUNNING }
            .forEach { session.cancel(it.id) }
        super.dispose()
    }
}
