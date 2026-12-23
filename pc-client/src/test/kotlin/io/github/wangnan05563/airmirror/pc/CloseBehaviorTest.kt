package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.pc.update.PcUpdateMenu
import java.awt.GraphicsEnvironment
import java.awt.SystemTray
import java.awt.event.WindowEvent
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.util.Properties
import javax.swing.JFrame
import javax.swing.JMenuItem
import javax.swing.JMenuBar
import javax.swing.SwingUtilities
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * T09230：PC 主窗口关闭交互（最小化到托盘 / 直接关闭弹窗、记住选择、设置菜单同步）。
 *
 * 配置与决策逻辑不依赖界面；对话框/菜单/托盘部分在无显示环境（CI headless）自动跳过。
 */
class CloseBehaviorTest {

    private val tempDirs = mutableListOf<Path>()

    @After
    fun cleanup() {
        tempDirs.forEach { runCatching { it.toFile().deleteRecursively() } }
    }

    private fun tempStoreFile(): Path {
        val dir = Files.createTempDirectory("am-close-")
        tempDirs.add(dir)
        return dir.resolve("close-behavior.properties")
    }

    @Test
    fun `first run defaults to ask with minimize to tray`() {
        val file = tempStoreFile()
        val prefs = ClosePreferenceStore(file).load()
        assertEquals(CloseAction.MINIMIZE_TO_TRAY, prefs.closeAction)
        assertFalse(prefs.rememberChoice)
        assertEquals(CloseDecision.Ask, CloseBehavior.decide(prefs))
        assertFalse("只读加载不应创建配置文件", Files.exists(file))
        assertTrue(
            "配置固定落在 %APPDATA%\\AirMirror\\close-behavior.properties",
            ClosePreferenceStore.defaultPath().endsWith(Paths.get("AirMirror", "close-behavior.properties")),
        )
    }

    @Test
    fun `store round trips close_action and remember_choice with spec keys`() {
        val file = tempStoreFile()
        val store = ClosePreferenceStore(file)
        store.save(ClosePreferences(CloseAction.EXIT_APP, rememberChoice = true))
        assertEquals(ClosePreferences(CloseAction.EXIT_APP, true), ClosePreferenceStore(file).load())

        val props = Properties()
        Files.newBufferedReader(file, Charsets.UTF_8).use { props.load(it) }
        assertEquals("exit_app", props.getProperty("close_action"))
        assertEquals("true", props.getProperty("remember_choice"))
        assertFalse(
            "原子替换后不应残留临时文件",
            Files.exists(file.resolveSibling(file.fileName.toString() + ".tmp")),
        )
    }

    @Test
    fun `store falls back to defaults when file is corrupt or has unknown values`() {
        val file = tempStoreFile()
        Files.writeString(file, "close_action=explode\nremember_choice=maybe\n")
        assertEquals(ClosePreferences(), ClosePreferenceStore(file).load())

        Files.write(file, byteArrayOf(0, 1, 2, 3))
        assertEquals(ClosePreferences(), ClosePreferenceStore(file).load())

        // 只写了记住选择：动作回落默认的最小化到托盘
        Files.writeString(file, "remember_choice=true\n")
        assertEquals(
            ClosePreferences(CloseAction.MINIMIZE_TO_TRAY, rememberChoice = true),
            ClosePreferenceStore(file).load(),
        )
    }

    @Test
    fun `after choice only updates preferences when remember is checked`() {
        val current = ClosePreferences(CloseAction.MINIMIZE_TO_TRAY, rememberChoice = false)
        assertEquals(
            "未勾选记住时不得改配置",
            current,
            CloseBehavior.afterChoice(current, CloseChoice(CloseAction.EXIT_APP, remember = false)),
        )
        assertEquals(
            "勾选记住时写入动作并记住选择",
            ClosePreferences(CloseAction.EXIT_APP, rememberChoice = true),
            CloseBehavior.afterChoice(current, CloseChoice(CloseAction.EXIT_APP, remember = true)),
        )
    }

    @Test
    fun `scenario A then B - unremembered close asks and remembers then never asks again`() {
        val file = tempStoreFile()
        val controller = CloseBehaviorController(ClosePreferenceStore(file))
        var minimized = 0
        var exited = 0
        var asked = 0
        val coordinator = CloseCoordinator(
            controller = controller,
            onMinimizeToTray = { minimized++ },
            onExit = { exited++ },
            ask = {
                asked++
                CloseChoice(CloseAction.MINIMIZE_TO_TRAY, remember = true)
            },
        )

        coordinator.requestClose()
        assertEquals("未记住选择时必须先弹窗", 1, asked)
        assertEquals(1, minimized)
        assertEquals(0, exited)
        assertEquals(ClosePreferences(CloseAction.MINIMIZE_TO_TRAY, true), controller.current())
        assertEquals(
            "勾选记住后必须落盘",
            ClosePreferences(CloseAction.MINIMIZE_TO_TRAY, true),
            ClosePreferenceStore(file).load(),
        )

        coordinator.requestClose()
        assertEquals("已记住选择后不再弹窗", 1, asked)
        assertEquals(2, minimized)
        assertEquals(0, exited)
    }

    @Test
    fun `scenario C - switching to exit in settings exits directly on next close`() {
        val file = tempStoreFile()
        val controller = CloseBehaviorController(ClosePreferenceStore(file))
        var minimized = 0
        var exited = 0
        var asked = 0
        val coordinator = CloseCoordinator(
            controller = controller,
            onMinimizeToTray = { minimized++ },
            onExit = { exited++ },
            ask = {
                asked++
                null
            },
        )

        controller.setCloseAction(CloseAction.EXIT_APP)
        assertEquals(ClosePreferences(CloseAction.EXIT_APP, true), controller.current())
        assertEquals(ClosePreferences(CloseAction.EXIT_APP, true), ClosePreferenceStore(file).load())

        coordinator.requestClose()
        assertEquals("设置里改过行为即视为记住选择，不再弹窗", 0, asked)
        assertEquals(1, exited)
        assertEquals(0, minimized)
    }

    @Test
    fun `unchecked choice executes once without modifying persisted preferences`() {
        val file = tempStoreFile()
        val controller = CloseBehaviorController(ClosePreferenceStore(file))
        var exited = 0
        var asked = 0
        val coordinator = CloseCoordinator(
            controller = controller,
            onMinimizeToTray = {},
            onExit = { exited++ },
            ask = {
                asked++
                CloseChoice(CloseAction.EXIT_APP, remember = false)
            },
        )

        coordinator.requestClose()
        assertEquals(1, exited)
        assertEquals(ClosePreferences(), controller.current())
        assertFalse("未勾选记住不得写配置文件", Files.exists(file))

        coordinator.requestClose()
        assertEquals("下次关闭仍要弹窗", 2, asked)
        assertEquals(2, exited)
    }

    @Test
    fun `cancelled dialog performs no action and keeps asking next time`() {
        val controller = CloseBehaviorController(ClosePreferenceStore(tempStoreFile()))
        var minimized = 0
        var exited = 0
        var asked = 0
        val coordinator = CloseCoordinator(
            controller = controller,
            onMinimizeToTray = { minimized++ },
            onExit = { exited++ },
            ask = {
                asked++
                null
            },
        )

        coordinator.requestClose()
        coordinator.requestClose()
        assertEquals(2, asked)
        assertEquals(0, minimized)
        assertEquals(0, exited)
        assertEquals(CloseDecision.Ask, controller.decide())
    }

    @Test
    fun `setting remember off brings the dialog back while keeping the chosen action`() {
        val controller = CloseBehaviorController(ClosePreferenceStore(tempStoreFile()))
        controller.setCloseAction(CloseAction.EXIT_APP)
        controller.setRememberChoice(false)
        assertEquals(ClosePreferences(CloseAction.EXIT_APP, false), controller.current())
        assertEquals(CloseDecision.Ask, controller.decide())
    }

    @Test
    fun `concurrent updates keep memory and disk consistent without leftover temp file`() {
        val file = tempStoreFile()
        val controller = CloseBehaviorController(ClosePreferenceStore(file))
        val threads = (0 until 3).map { id ->
            Thread {
                repeat(30) { round ->
                    when ((id + round) % 3) {
                        0 -> controller.setCloseAction(CloseAction.EXIT_APP)
                        1 -> controller.setRememberChoice(round % 2 == 0)
                        else -> controller.recordChoice(
                            CloseChoice(CloseAction.MINIMIZE_TO_TRAY, remember = round % 2 == 0),
                        )
                    }
                }
            }
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertEquals("磁盘内容必须与内存最终态一致", controller.current(), ClosePreferenceStore(file).load())
        assertFalse(
            "并发写入结束后不应残留临时文件",
            Files.exists(file.resolveSibling(file.fileName.toString() + ".tmp")),
        )
    }

    @Test
    fun `close dialog returns minimize action and remember flag`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        var frame: JFrame? = null
        var dialog: CloseChoiceDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                val owner = JFrame("close-dialog-test")
                frame = owner
                dialog = CloseChoiceDialog(owner)
            }
            assertFalse("首次弹窗默认不勾选记住", dialog!!.rememberBox.isSelected)
            assertTrue(dialog!!.isModal)
            assertEquals("最小化到托盘", dialog!!.minimizeButton.text)
            assertEquals("直接关闭应用", dialog!!.exitButton.text)

            SwingUtilities.invokeAndWait {
                dialog!!.rememberBox.isSelected = true
                dialog!!.minimizeButton.doClick()
            }
            assertEquals(CloseChoice(CloseAction.MINIMIZE_TO_TRAY, remember = true), dialog!!.result)
        } finally {
            SwingUtilities.invokeAndWait {
                dialog?.dispose()
                frame?.dispose()
            }
        }
    }

    @Test
    fun `close dialog returns exit action without remember when checkbox is not checked`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        var frame: JFrame? = null
        var dialog: CloseChoiceDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                val owner = JFrame("close-dialog-exit-test")
                frame = owner
                dialog = CloseChoiceDialog(owner)
            }
            SwingUtilities.invokeAndWait { dialog!!.exitButton.doClick() }
            assertEquals(CloseChoice(CloseAction.EXIT_APP, remember = false), dialog!!.result)
        } finally {
            SwingUtilities.invokeAndWait {
                dialog?.dispose()
                frame?.dispose()
            }
        }
    }

    @Test
    fun `closing the close dialog window via X cancels the close request`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        var frame: JFrame? = null
        var dialog: CloseChoiceDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                val owner = JFrame("close-dialog-cancel-test")
                frame = owner
                dialog = CloseChoiceDialog(owner)
            }
            SwingUtilities.invokeAndWait {
                dialog!!.dispatchEvent(WindowEvent(dialog, WindowEvent.WINDOW_CLOSING))
            }
            assertNull("右上角关闭询问框视为取消关闭，不执行任何动作", dialog!!.result)
        } finally {
            SwingUtilities.invokeAndWait {
                dialog?.dispose()
                frame?.dispose()
            }
        }
    }

    @Test
    fun `settings dialog reflects current preferences and persists changes immediately`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val file = tempStoreFile()
        val controller = CloseBehaviorController(ClosePreferenceStore(file))
        var frame: JFrame? = null
        var dialog: CloseSettingsDialog? = null
        try {
            SwingUtilities.invokeAndWait {
                val owner = JFrame("settings-dialog-test")
                frame = owner
                dialog = CloseSettingsDialog(owner, controller)
            }
            assertTrue("初始应选中当前配置：最小化到托盘", dialog!!.minimizeRadio.isSelected)
            assertFalse(dialog!!.exitRadio.isSelected)
            assertFalse("初始未记住选择", dialog!!.rememberBox.isSelected)

            SwingUtilities.invokeAndWait { dialog!!.exitRadio.doClick() }
            assertEquals(ClosePreferences(CloseAction.EXIT_APP, true), controller.current())
            assertEquals(
                "设置里切换后必须立即持久化",
                ClosePreferences(CloseAction.EXIT_APP, true),
                ClosePreferenceStore(file).load(),
            )
            assertTrue("设置里切换行为视为记住选择", dialog!!.rememberBox.isSelected)

            SwingUtilities.invokeAndWait { dialog!!.rememberBox.doClick() }
            assertEquals(ClosePreferences(CloseAction.EXIT_APP, false), controller.current())
            assertEquals(ClosePreferences(CloseAction.EXIT_APP, false), ClosePreferenceStore(file).load())
            assertTrue("取消记住不应改动已选行为", dialog!!.exitRadio.isSelected)

            SwingUtilities.invokeAndWait { dialog!!.minimizeRadio.doClick() }
            assertEquals(ClosePreferences(CloseAction.MINIMIZE_TO_TRAY, true), controller.current())
            assertEquals(ClosePreferences(CloseAction.MINIMIZE_TO_TRAY, true), ClosePreferenceStore(file).load())
            assertTrue(dialog!!.rememberBox.isSelected)
        } finally {
            SwingUtilities.invokeAndWait {
                dialog?.dispose()
                frame?.dispose()
            }
        }
    }

    @Test
    fun `settings menu exposes close behavior entry and sits before help`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val controller = CloseBehaviorController(ClosePreferenceStore(tempStoreFile()))
        var frame: JFrame? = null
        var bar: JMenuBar? = null
        try {
            SwingUtilities.invokeAndWait {
                val owner = JFrame("settings-menu-test")
                frame = owner
                val menuBar = PcUpdateMenu(owner, null).build()
                menuBar.add(PcSettingsMenu(owner, controller).build(), 0)
                bar = menuBar
            }
            assertEquals(2, bar!!.menuCount)
            val settings = bar!!.getMenu(0)
            assertEquals("设置(S)", settings.text)
            assertEquals('S'.code, settings.mnemonic)
            val items = (0 until settings.itemCount).mapNotNull { settings.getItem(it) as? JMenuItem }
            assertTrue("设置菜单必须有「关闭窗口行为…」", items.any { it.text == "关闭窗口行为…" })
            assertEquals("帮助(H)", bar!!.getMenu(1).text)
        } finally {
            SwingUtilities.invokeAndWait { frame?.dispose() }
        }
    }

    @Test
    fun `tray shows and hides icon and degrades when image is unavailable`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        assumeTrue(SystemTray.isSupported())
        val image = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
        val tray = PcTray(onShow = {}, onExit = {}, imageProvider = { image })
        try {
            assertTrue("有图标且系统支持托盘时应显示", tray.show())
            assertTrue(tray.isShowing())
            assertTrue("重复 show 幂等", tray.show())
        } finally {
            tray.hide()
        }
        assertFalse(tray.isShowing())

        val noImage = PcTray(onShow = {}, onExit = {}, imageProvider = { null })
        assertFalse("品牌图加载失败时返回 false，由调用方降级为最小化到任务栏", noImage.show())
        assertFalse(noImage.isShowing())
    }
}