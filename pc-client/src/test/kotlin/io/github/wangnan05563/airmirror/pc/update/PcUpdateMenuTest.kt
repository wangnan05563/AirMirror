package io.github.wangnan05563.airmirror.pc.update

import java.awt.GraphicsEnvironment
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JFrame
import javax.swing.JMenuItem
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

/**
 * 菜单结构与启动静默检测的冒烟。
 *
 * 界面本身没法自动点，但「入口在不在、热键对不对、启动检测发现新版会不会亮更新条」
 * 是可以断言的——这段最容易被后续改界面时悄悄删掉，所以值得锁一下。
 * 无显示环境（CI headless）跳过。
 */
class PcUpdateMenuTest {

    @Test
    fun `help menu carries check update and about`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val frame = JFrame("menu-test")
        try {
            val bar = PcUpdateMenu(frame, "0.1.0-m0.20261202-003").build()
            assertEquals("菜单栏只放一个「帮助」，不新建业务菜单", 1, bar.menuCount)
            val help = bar.getMenu(0)
            assertEquals("帮助(H)", help.text)
            assertEquals('H'.code, help.mnemonic)

            val items = (0 until help.itemCount).mapNotNull { help.getItem(it) as? JMenuItem }
            val update = items.firstOrNull { it.text.startsWith("检查更新") }
            assertNotNull("帮助菜单必须有「检查更新…」", update)
            assertEquals(
                KeyStroke.getKeyStroke(KeyEvent.VK_U, InputEvent.CTRL_DOWN_MASK),
                update!!.accelerator,
            )
            assertTrue(
                "帮助菜单必须有「关于」",
                items.any { it.text.contains("关于 AirMirror PC") },
            )
        } finally {
            frame.dispose()
        }
    }

    @Test
    fun `silent startup check lights the banner when a newer version exists`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val frame = JFrame("banner-test")
        try {
            val banner = PcUpdateBanner()
            val menu = menuWith(frame, banner, json = RELEASE_JSON)
            menu.autoCheck()
            awaitBanner(banner, expected = true)
            assertTrue(banner.titleText().contains("v0.1.0-m0.20261203-001"))
            assertEquals("立即更新", banner.actionText())
        } finally {
            frame.dispose()
        }
    }

    @Test
    fun `silent startup check stays quiet when already up to date`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val frame = JFrame("banner-quiet-test")
        try {
            val banner = PcUpdateBanner()
            // 线上 tag 与本机相同：启动时不该弹任何东西
            val menu = menuWith(frame, banner, json = RELEASE_JSON, current = "0.1.0-m0.20261203-001")
            menu.autoCheck()
            awaitBanner(banner, expected = false)
            assertFalse("已是最新时更新条必须保持隐藏", banner.isVisible)
        } finally {
            frame.dispose()
        }
    }

    @Test
    fun `silent startup check stays quiet when the network fails`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val frame = JFrame("banner-offline-test")
        try {
            val banner = PcUpdateBanner()
            val menu = PcUpdateMenu(
                frame,
                "0.1.0-m0.20261202-003",
                banner,
                PcUpdateChecker(HttpText { _, _ -> throw java.io.IOException("offline") }, "0.1.0-m0.20261202-003"),
            )
            menu.autoCheck()
            Thread.sleep(300)
            SwingUtilities.invokeAndWait { }
            assertFalse("断网时开机弹错误只会打扰用户", banner.isVisible)
        } finally {
            frame.dispose()
        }
    }

    @Test
    fun `installer wait script waits for the old pid before launching`() {
        val script = PcInstaller.waitScript(4321, "AirMirror-PC-0.1.0-win-x64-setup.exe")
        assertTrue("必须按 PID 轮询旧进程", script.contains("tasklist /FI \"PID eq 4321\" /NH"))
        assertTrue("进程还在时必须回到等待标签", script.contains("goto wait"))
        assertTrue(
            "必须从脚本所在目录拉起安装器，避免中文临时目录被 cmd 代码页破坏",
            script.contains("start \"\" \"%~dp0AirMirror-PC-0.1.0-win-x64-setup.exe\""),
        )
        assertTrue("等待逻辑必须在启动安装器之前", script.indexOf(":wait") < script.indexOf("start \"\""))
        assertTrue("cmd 批处理需要 CRLF", script.contains("\r\n"))
    }

    @Test
    fun `installer wait script escapes percent signs in the file name`() {
        val script = PcInstaller.waitScript(7, "100%-setup.exe")
        assertTrue(script.contains("start \"\" \"%~dp0100%%-setup.exe\""))
    }

    private fun menuWith(
        frame: JFrame,
        banner: PcUpdateBanner,
        json: String,
        current: String = "0.1.0-m0.20261202-003",
    ): PcUpdateMenu = PcUpdateMenu(
        frame,
        current,
        banner,
        PcUpdateChecker(HttpText { _, _ -> json }, current),
    )

    /** SwingWorker 的 done() 在 EDT 上跑：反复空排队，直到更新条状态落定。 */
    private fun awaitBanner(banner: PcUpdateBanner, expected: Boolean) {
        val deadline = System.currentTimeMillis() + 5_000
        while (System.currentTimeMillis() < deadline) {
            SwingUtilities.invokeAndWait { }
            Thread.sleep(30)
            if (banner.isVisible == expected) return
        }
        assertEquals("等待更新条状态超时", expected, banner.isVisible)
    }

    private companion object {
        val RELEASE_JSON = """
            {
              "tag_name": "v0.1.0-m0.20261203-001",
              "name": "AirMirror 0.1.0-m0.20261203-001",
              "body": "- 修复若干问题",
              "assets": [
                {"name": "AirMirror-PC-0.1.0-m0.20261203-001-win-x64-setup.exe",
                 "browser_download_url": "https://github.com/o/r/releases/download/v1/x-setup.exe",
                 "size": 35630221}
              ]
            }
        """.trimIndent()
    }
}
