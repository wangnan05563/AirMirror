package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.FileErrorCode
import io.github.wangnan05563.airmirror.protocol.FilePacketCodec
import io.github.wangnan05563.airmirror.protocol.FileTransferSession
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.GridLayout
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

/**
 * PC 双栏文件工作区（T08576 / FR-16）：左栏本机目录、右栏手机目录，中间上传/下载。
 *
 * 只展示相对路径与文件名：手机端的完整路径不进入界面与日志。
 * 窗口关闭即取消未完成任务，避免用户以为已停止、后台却继续读写。
 */
class FileTransferWindow(
    owner: java.awt.Frame,
    private val session: FileTransferSession,
    peerName: String,
) : JFrame("文件传输 - $peerName") {

    private val localPathLabel = JLabel()
    private val localModel = DefaultListModel<File>()
    private val localList = JList(localModel)

    private val remotePathLabel = JLabel()
    private val remoteModel = DefaultListModel<FilePacketCodec.Entry>()
    private val remoteList = JList(remoteModel)
    private val statusLabel = JLabel(" ")
    private val progressBar = JProgressBar(0, 100)
    private val taskArea = JTextArea(6, 60).apply {
        isEditable = false
        rows = 6
        columns = 60
    }

    private var localDir: File = File(System.getProperty("user.home"))
    private var remotePath: String = ""
    private var remoteEntries: List<FilePacketCodec.Entry> = emptyList()

    private val refreshTimer = Timer(500) { refreshTasks() }

    init {
        defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE
        contentPane.layout = BorderLayout(10, 10)
        (rootPane as javax.swing.JComponent).border = BorderFactory.createEmptyBorder(10, 10, 10, 10)
        contentPane.add(buildLocalPanel(), BorderLayout.WEST)
        contentPane.add(buildRemotePanel(), BorderLayout.CENTER)
        contentPane.add(buildTaskPanel(), BorderLayout.SOUTH)
        preferredSize = Dimension(960, 620)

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
        setLocationRelativeTo(owner)
    }

    private fun buildLocalPanel(): JPanel {
        val panel = JPanel(BorderLayout(6, 6))
        panel.preferredSize = Dimension(400, 0)
        panel.border = BorderFactory.createTitledBorder("本机文件（上传源）")
        val header = JPanel(BorderLayout())
        header.add(localPathLabel, BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        buttons.add(JButton("上一级").apply { addActionListener { openLocalParent() } })
        buttons.add(JButton("刷新").apply { addActionListener { refreshLocal() } })
        header.add(buttons, BorderLayout.EAST)
        panel.add(header, BorderLayout.NORTH)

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
        panel.add(JScrollPane(localList), BorderLayout.CENTER)
        panel.add(JButton("上传到手机 →").apply { addActionListener { uploadSelected() } }, BorderLayout.SOUTH)
        return panel
    }

    private fun buildRemotePanel(): JPanel {
        val panel = JPanel(BorderLayout(6, 6))
        panel.border = BorderFactory.createTitledBorder("手机文件（只显示相对路径）")
        val header = JPanel(BorderLayout())
        header.add(remotePathLabel, BorderLayout.CENTER)
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0))
        buttons.add(JButton("上一级").apply { addActionListener { openRemoteParent() } })
        buttons.add(JButton("刷新").apply { addActionListener { refreshRemote() } })
        header.add(buttons, BorderLayout.EAST)
        panel.add(header, BorderLayout.NORTH)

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
        panel.add(JScrollPane(remoteList), BorderLayout.CENTER)
        panel.add(JButton("← 下载到电脑").apply { addActionListener { downloadSelected() } }, BorderLayout.SOUTH)
        return panel
    }

    private fun buildTaskPanel(): JPanel {
        val panel = JPanel(BorderLayout(6, 6))
        panel.border = BorderFactory.createTitledBorder("文件任务")
        panel.add(statusLabel, BorderLayout.NORTH)
        panel.add(JScrollPane(taskArea), BorderLayout.CENTER)
        val bottom = JPanel(BorderLayout(6, 0))
        bottom.add(progressBar, BorderLayout.CENTER)
        bottom.add(JButton("取消当前任务").apply { addActionListener { cancelActive() } }, BorderLayout.EAST)
        panel.add(bottom, BorderLayout.SOUTH)
        return panel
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
