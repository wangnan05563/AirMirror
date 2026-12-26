package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.pc.usb.UsbCastPhase
import io.github.wangnan05563.airmirror.pc.usb.UsbCastStatus
import io.github.wangnan05563.airmirror.pc.usb.UsbConnectBehavior
import io.github.wangnan05563.airmirror.pc.usb.UsbConnectionPreferenceStore
import io.github.wangnan05563.airmirror.pc.usb.UsbConnectionSettingsController
import io.github.wangnan05563.airmirror.pc.usb.UsbHostController
import java.awt.GraphicsEnvironment
import java.nio.file.Files
import javax.swing.JButton
import javax.swing.JFrame
import javax.swing.JLabel
import javax.swing.JMenuItem
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

/** T09278：USB 连接行为设置界面、设置菜单入口、主界面 USB 状态指示位与宿主控制器降级。 */
class UsbSettingsUiTest {

    private fun tempController(): Pair<UsbConnectionSettingsController, java.nio.file.Path> {
        val file = Files.createTempDirectory("usb-settings-ui").resolve("usb-connect.properties")
        return UsbConnectionSettingsController(UsbConnectionPreferenceStore(file)) to file
    }

    @Test
    fun `usb settings dialog reflects current behavior and persists selection immediately`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val (controller, file) = tempController()
        val changed = ArrayList<UsbConnectBehavior>()
        var frame: JFrame? = null
        var dialog: UsbConnectSettingsDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                val owner = JFrame("usb-settings-test")
                frame = owner
                dialog = UsbConnectSettingsDialog(owner, controller) { changed += it }
            }
            assertTrue("默认应选中手动确认", dialog!!.manualRadio.isSelected)
            assertFalse(dialog!!.autoRadio.isSelected)
            assertFalse(dialog!!.fileOnlyRadio.isSelected)

            SwingUtilities.invokeAndWait { dialog!!.autoRadio.doClick() }
            assertEquals(UsbConnectBehavior.AUTO_CAST, controller.behavior())
            assertEquals(
                "设置里切换后必须立即持久化",
                UsbConnectBehavior.AUTO_CAST,
                UsbConnectionPreferenceStore(file).load().behavior,
            )
            assertEquals(listOf(UsbConnectBehavior.AUTO_CAST), changed)

            SwingUtilities.invokeAndWait { dialog!!.fileOnlyRadio.doClick() }
            assertEquals(UsbConnectBehavior.FILE_ONLY, controller.behavior())
            assertEquals(UsbConnectBehavior.FILE_ONLY, UsbConnectionPreferenceStore(file).load().behavior)
            assertEquals(listOf(UsbConnectBehavior.AUTO_CAST, UsbConnectBehavior.FILE_ONLY), changed)
            assertEquals(UsbConnectBehavior.FILE_ONLY, dialog!!.selectedBehavior())
            assertTrue(dialog!!.detailLabel.text.contains("不建立投屏通道"))
        } finally {
            SwingUtilities.invokeAndWait {
                dialog?.dispose()
                frame?.dispose()
            }
        }
    }

    @Test
    fun `settings menu exposes usb connection behavior entry`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val (usbSettings, _) = tempController()
        val closeController = CloseBehaviorController(
            ClosePreferenceStore(Files.createTempDirectory("close-pref").resolve("close.properties")),
        )
        var frame: JFrame? = null
        var menu: javax.swing.JMenu? = null
        var legacyCount = -1
        try {
            SwingUtilities.invokeAndWait {
                val owner = JFrame("usb-menu-test")
                frame = owner
                menu = PcSettingsMenu(owner, closeController, usbSettings).build()
                legacyCount = PcSettingsMenu(owner, closeController).build().itemCount
            }
            val items = (0 until menu!!.itemCount).map { menu!!.getItem(it) as? JMenuItem }
            val usbItem = items.firstOrNull { it?.text == "USB 连接行为…" }
            assertNotNull("设置菜单必须有「USB 连接行为…」", usbItem)
            assertEquals("settings-usb-behavior", usbItem!!.name)
            assertTrue("菜单保留原有「关闭窗口行为…」", items.any { it?.text == "关闭窗口行为…" })
            assertEquals("未传 USB 设置控制器时保持原有菜单（仅关闭行为）", 1, legacyCount)
        } finally {
            SwingUtilities.invokeAndWait { frame?.dispose() }
        }
    }

    @Test
    fun `main layout shows usb status row when provided`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val statusLabel = JLabel("USB 未连接").apply { name = "usb-cast-status" }
        val usbButton = JButton("开始 USB 投屏").apply { name = "usb-cast-button" }
        var frame: JFrame? = null
        try {
            SwingUtilities.invokeAndWait {
                val layout = PcMainLayout(previewSampleControls(statusLabel, usbButton))
                frame = JFrame("layout-usb-test").apply {
                    contentPane.add(layout.panel)
                    pack()
                }
            }
            assertNotNull("USB 状态指示必须挂进主界面组件树", SwingUtilities.getAncestorOfClass(JFrame::class.java, statusLabel))
            assertNotNull(SwingUtilities.getAncestorOfClass(JFrame::class.java, usbButton))
        } finally {
            SwingUtilities.invokeAndWait { frame?.dispose() }
        }
    }

    @Test
    fun `host controller reports unavailable when adb is missing`() {
        val statuses = ArrayList<UsbCastStatus>()
        val logs = ArrayList<String>()
        val controller = UsbHostController(
            receiverProvider = object : UsbHostController.ReceiverProvider {
                override fun ensureReceiver(): Boolean = true
                override fun receiverPort(): Int = 41523
                override fun currentCode(): String = "654321"
                override fun stopActiveSession(reason: String) = Unit
            },
            onStatus = { statuses += it },
            onLog = { logs += it },
            adbPath = null,
        )
        controller.start()
        assertEquals(UsbCastPhase.UNAVAILABLE, controller.status().phase)
        assertTrue(controller.status().displayText().contains("未检测到 adb"))
        assertTrue(statuses.isNotEmpty())
        assertTrue(logs.any { it.contains("[usb]") && it.contains("adb") })
        controller.close()
    }
}