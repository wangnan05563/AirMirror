package io.github.wangnan05563.airmirror.pc.multi

import io.github.wangnan05563.airmirror.pc.MdnsDiscovery
import io.github.wangnan05563.airmirror.pc.PairedDeviceStore
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.awt.Window
import javax.swing.BorderFactory
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JList
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.ListSelectionModel

/** FR-16：空白格点击后展示的候选终端（复用已信任设备与 mDNS 发现结果，不新增发现协议）。 */
data class TerminalCandidate(
    val descriptor: TerminalDescriptor,
    val existingDeviceId: String? = null,
) {
    val existing: Boolean get() = existingDeviceId != null
    val selectable: Boolean get() = !existing

    /** 列表文案：名称 · 来源 · 地址（已在设备池的候选标注且不可重复添加）。 */
    val label: String
        get() = buildString {
            append(descriptor.name.ifBlank { descriptor.host })
            append(" · ")
            append(descriptor.source.label)
            append(" · ")
            append(descriptor.host)
            append(':')
            append(descriptor.port)
            if (existing) append("（已在设备池）")
        }

    override fun toString(): String = label
}

/** 把已信任设备与 mDNS 发现结果转成去重后的添加候选，并标记已在设备池的终端。 */
object TerminalCandidateCatalog {
    fun from(
        paired: List<PairedDeviceStore.Device> = emptyList(),
        discovered: List<MdnsDiscovery.Device> = emptyList(),
        existing: List<TerminalEntry> = emptyList(),
    ): List<TerminalCandidate> {
        val candidates = ArrayList<TerminalCandidate>()
        val seenHosts = HashSet<String>()
        fun add(descriptor: TerminalDescriptor) {
            val key = "${descriptor.host.trim().lowercase()}:${descriptor.port}"
            if (!seenHosts.add(key)) return
            val matched = existing.firstOrNull {
                it.deviceId == descriptor.deviceId ||
                    (it.host.equals(descriptor.host, ignoreCase = true) && it.port == descriptor.port)
            }
            candidates += TerminalCandidate(descriptor, matched?.deviceId)
        }
        paired.forEach { device ->
            add(
                TerminalDescriptor(
                    deviceId = device.deviceId,
                    name = device.name,
                    host = device.host,
                    port = device.port,
                    source = TerminalSource.PAIRED,
                    lastSeenAtMs = device.lastUsedAt,
                ),
            )
        }
        discovered.forEach { device ->
            add(
                TerminalDescriptor(
                    deviceId = device.fingerprint.ifBlank { "${device.host}:${device.port}" },
                    name = device.name,
                    host = device.host,
                    port = device.port,
                    source = TerminalSource.MDNS,
                    lastSeenAtMs = device.lastSeenAt,
                ),
            )
        }
        return candidates
    }
}

/**
 * FR-16 设备池/发现列表对话框：列出可添加的已信任设备与 mDNS 发现结果，
 * 选中后加入设备池；已入池项标注并禁止重复添加，池满/重复等拒绝原因直接显示在底部状态栏。
 */
class AddTerminalDialog(
    owner: Window?,
    private val pool: TerminalPoolModel,
    private val candidateSource: () -> List<TerminalCandidate>,
    private val onRefreshDiscovery: () -> Unit = {},
) : JDialog(owner, "添加终端", ModalityType.MODELESS) {

    val listModel = DefaultListModel<TerminalCandidate>()
    val deviceList = JList(listModel).apply {
        name = "add-terminal-list"
        selectionMode = ListSelectionModel.SINGLE_SELECTION
    }
    val refreshButton = JButton("刷新发现").apply {
        name = "add-terminal-refresh"
        isFocusPainted = false
        addActionListener {
            onRefreshDiscovery()
            reload()
        }
    }
    val addButton = JButton("添加终端").apply {
        name = "add-terminal-confirm"
        isFocusPainted = false
        addActionListener { addSelected() }
    }
    val cancelButton = JButton("取消").apply {
        name = "add-terminal-cancel"
        isFocusPainted = false
        addActionListener { isVisible = false }
    }
    val statusLabel = JLabel("").apply { name = "add-terminal-status" }
    val titleLabel = JLabel("选择要添加到设备池的终端").apply {
        name = "add-terminal-title"
        font = font.deriveFont(java.awt.Font.BOLD, 14f)
    }

    init {
        defaultCloseOperation = DISPOSE_ON_CLOSE
        minimumSize = Dimension(420, 320)
        deviceList.addListSelectionListener { updateButtons() }
        val content = JPanel(BorderLayout(0, 8)).apply {
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
            add(titleLabel, BorderLayout.NORTH)
            add(JScrollPane(deviceList), BorderLayout.CENTER)
            add(
                JPanel(BorderLayout(0, 6)).apply {
                    add(statusLabel, BorderLayout.NORTH)
                    add(
                        JPanel(FlowLayout(FlowLayout.RIGHT, 6, 0)).apply {
                            add(refreshButton)
                            add(cancelButton)
                            add(addButton)
                        },
                        BorderLayout.SOUTH,
                    )
                },
                BorderLayout.SOUTH,
            )
        }
        contentPane = content
        pack()
        reload()
    }

    /** 重新读取候选列表，默认选中首个可添加终端；刷新后保留原选中设备。 */
    fun reload() {
        val previous = selectedCandidate()?.descriptor?.deviceId
        listModel.clear()
        candidateSource().forEach { listModel.addElement(it) }
        statusLabel.text = "设备池 ${pool.size()}/${TerminalPoolModel.MAX_TERMINALS}"
        val restore = (0 until listModel.size()).firstOrNull { listModel[it].descriptor.deviceId == previous }
        val firstSelectable = (0 until listModel.size()).firstOrNull { listModel[it].selectable }
        val target = restore ?: firstSelectable
        if (target != null) deviceList.selectedIndex = target else deviceList.clearSelection()
        updateButtons()
    }

    fun selectedCandidate(): TerminalCandidate? =
        deviceList.selectedValue?.takeIf { deviceList.selectedIndex >= 0 }

    /** 添加当前选中的候选；成功/重复/拒绝均更新状态栏并返回真实结果。 */
    fun addSelected(): AddTerminalResult? {
        val candidate = selectedCandidate() ?: return null
        if (candidate.existing) {
            statusLabel.text = "${candidate.descriptor.name} 已在设备池"
            return AddTerminalResult.AlreadyExists(pool.get(candidate.existingDeviceId!!)!!)
        }
        val result = pool.add(candidate.descriptor)
        statusLabel.text = when (result) {
            is AddTerminalResult.Added -> "已添加：${result.entry.displayName}"
            is AddTerminalResult.AlreadyExists -> "${result.entry.displayName} 已在设备池"
            is AddTerminalResult.Rejected -> result.reason
        }
        return result
    }

    private fun updateButtons() {
        val candidate = selectedCandidate()
        addButton.isEnabled = candidate?.selectable == true
    }
}