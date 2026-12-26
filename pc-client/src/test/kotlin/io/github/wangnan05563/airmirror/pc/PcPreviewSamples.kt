package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.pc.update.PcUpdateBanner
import java.awt.Font
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JSlider
import javax.swing.JTextArea
import javax.swing.JTextField
import javax.swing.border.EmptyBorder

/**
 * T08730：证据图与悬浮提示测试共用的样例控件。
 *
 * 只造控件、不连业务：布局与样式完全走 [PcMainLayout] / [PcTheme]，保证截图与真机一致。
 */
internal fun previewSampleControls(
    usbStatusLabel: JComponent? = null,
    usbButton: JComponent? = null,
): PcMainControls {
    val deviceBox = JComboBox(arrayOf("客厅电视 · 192.168.1.20", "卧室电视 · 192.168.1.21"))
    val pairedBox = JComboBox(arrayOf("客厅电视 · 192.168.1.20"))
    val hostField = JTextField("192.168.1.20")
    val portField = JTextField("41523")
    val codeField = JTextField("628413")
    val nameField = JTextField("AirMirror PC")
    val presetBox = JComboBox(arrayOf("1920x1080 @ 30fps", "1280x720 @ 30fps"))
    val audioBox = JCheckBox("投送系统声音", true).apply { isOpaque = false }
    val volumeSlider = JSlider(0, 100, 100)
    val volumeLabel = JLabel("音量 100%")
    val rateBox = JComboBox(arrayOf("48000 Hz"))
    val channelBox = JComboBox(arrayOf("双声道"))
    val bitRateBox = JComboBox(arrayOf("128 kbps"))
    val allowControlBox = JCheckBox("允许被控制", false)
    val allowTextInputBox = JCheckBox("允许文本输入", false)
    val allowClipboardSyncBox = JCheckBox("允许剪贴板同步", false)
    val scanButton = JButton("扫码配对")
    val wizardButton = JButton("设置向导")
    val fileButton = JButton("文件")
    val startButton = PcPrimaryButton("开始投屏")
    val stopButton = JButton("停止").apply { isEnabled = false }
    val statusLabel = JLabel("未连接")
    val statsLabel = JLabel("已发现 2 台 · 最近设备 1 台")
    val logArea = JTextArea(6, 40).apply {
        isEditable = false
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
        text = "等待手机连接…\n已发现 2 台设备：客厅电视、卧室电视"
    }
    return PcMainControls(
        updateBanner = PcUpdateBanner(),
        deviceBox = deviceBox,
        refreshButton = JButton("刷新发现"),
        pairedBox = pairedBox,
        forgetButton = JButton("忘记设备"),
        hostField = hostField,
        portField = portField,
        codeField = codeField,
        nameField = nameField,
        presetBox = presetBox,
        audioBox = audioBox,
        volumeSlider = volumeSlider,
        volumeLabel = volumeLabel,
        rateBox = rateBox,
        channelBox = channelBox,
        bitRateBox = bitRateBox,
        allowControlBox = allowControlBox,
        allowTextInputBox = allowTextInputBox,
        allowClipboardSyncBox = allowClipboardSyncBox,
        scanButton = scanButton,
        wizardButton = wizardButton,
        fileButton = fileButton,
        startButton = startButton,
        stopButton = stopButton,
        statusLabel = statusLabel,
        statsLabel = statsLabel,
        logArea = logArea,
        usbStatusLabel = usbStatusLabel,
        usbButton = usbButton,
    )
}
