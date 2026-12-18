package io.github.wangnan05563.airmirror.pc.update

import java.awt.GraphicsEnvironment
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import javax.swing.JFrame
import javax.swing.JMenuItem
import javax.swing.KeyStroke
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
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
    fun `silent check disables menu entry so early manual clicks are not dropped`() {
        assumeFalse(GraphicsEnvironment.isHeadless())
        val frame = JFrame("menu-checking-test")
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        try {
            val banner = PcUpdateBanner()
            val menu = PcUpdateMenu(
                frame,
                "0.1.0-m0.20261202-003",
                banner,
                PcUpdateChecker(HttpText { _, _ ->
                    entered.countDown()
                    release.await(5, TimeUnit.SECONDS)
                    throw java.io.IOException("offline")
                }, "0.1.0-m0.20261202-003"),
            )
            val bar = menu.build()
            val item = bar.getMenu(0).getItem(0) as JMenuItem
            menu.autoCheck()
            assertTrue("静默检查应进入后台请求", entered.await(3, TimeUnit.SECONDS))
            SwingUtilities.invokeAndWait { }
            assertFalse("静默检查占用 checking 时菜单项必须禁用，避免点击被静默吞掉", item.isEnabled)
            assertEquals("正在检查…", item.text)
            release.countDown()
            val deadline = System.currentTimeMillis() + 5_000
            while (System.currentTimeMillis() < deadline && !item.isEnabled) {
                SwingUtilities.invokeAndWait { }
                Thread.sleep(30)
            }
            assertTrue("静默检查落定后菜单项应恢复可用", item.isEnabled)
            assertEquals("检查更新…", item.text)
        } finally {
            release.countDown()
            frame.dispose()
        }
    }

    @Test
    fun `installer wait script waits for the old pid before launching`() {
        val script = PcInstaller.waitScript(4321, "AirMirror-PC-0.1.0-win-x64-setup.exe")
        assertTrue(
            "必须按 PID 轮询旧进程（CSV 第二列精确比对，避免 find 子串误命中）",
            script.contains("tasklist /FI \"PID eq 4321\" /NH /FO CSV"),
        )
        assertTrue("进程还在时必须回到等待标签", script.contains("if not defined running goto run"))
        assertTrue("每轮必须清空 running，否则进程退出后仍会等到超时", script.contains("set \"running=\""))
        assertTrue("必须从脚本所在目录拉起安装器并等待其结束（锁保持到安装完成），避免中文临时目录被 cmd 代码页破坏",
            script.contains("start \"\" /wait \"%~dp0AirMirror-PC-0.1.0-win-x64-setup.exe\""))
        assertTrue("等待逻辑必须在启动安装器之前", script.indexOf(":wait") < script.indexOf("start \"\""))
        assertTrue("cmd 批处理需要 CRLF", script.contains("\r\n"))
    }

    @Test
    fun `installer wait script has a bounded wait and logs failures`() {
        val script = PcInstaller.waitScript(4321, "setup.exe")
        assertTrue("等待必须有上限，不能无限循环", script.contains("GEQ ${PcInstaller.MAX_WAIT_TICKS}"))
        assertTrue("超时必须写日志", script.contains("wait timeout after ${PcInstaller.MAX_WAIT_TICKS} ticks"))
        assertTrue("超时后仍要尝试安装", script.indexOf(":timeout") < script.indexOf(":run"))
        assertTrue("安装器缺失必须先检查", script.contains("if not exist \"%~dp0setup.exe\""))
        assertTrue("缺失时写日志", script.contains("installer missing: setup.exe"))
        assertTrue("日志落在安装器目录", script.contains(".airmirror-update.log"))
        assertTrue("脚本结束必须释放更新锁", script.contains("del \"%~dp0.airmirror-update.lock\""))
        assertTrue(
            "必须先在命令还能执行时删锁，再删脚本自身（cmd 删掉当前批处理后不会再执行下一行）",
            script.indexOf("del \"%~dp0.airmirror-update.lock\"") < script.indexOf("del \"%~f0\""),
        )
    }

    @Test
    fun `installer wait script rejects names that would be silently mangled`() {
        assertEquals(
            "非 ASCII 文件名会被 US-ASCII 编码器替换成 ?，必须拒绝",
            "安装器文件名必须是 ASCII",
            runCatching { PcInstaller.waitScript(1, "更新包.exe") }.exceptionOrNull()?.message,
        )
        assertEquals(
            "带路径分隔符的文件名会被拼进 %~dp0，必须拒绝",
            "安装器文件名不能包含路径分隔符",
            runCatching { PcInstaller.waitScript(1, "sub\\setup.exe") }.exceptionOrNull()?.message,
        )
        assertEquals(
            "双引号会截断 cmd 的 start 参数",
            "安装器文件名不能包含双引号",
            runCatching { PcInstaller.waitScript(1, "setup\".exe") }.exceptionOrNull()?.message,
        )
    }

    @Test
    fun `installer wait script escapes percent signs in the file name`() {
        val script = PcInstaller.waitScript(7, "100%-setup.exe")
        assertTrue(script.contains("start \"\" /wait \"%~dp0100%%-setup.exe\""))
        assertTrue("存在性检查同样要转义", script.contains("if not exist \"%~dp0100%%-setup.exe\""))
    }

    @Test
    fun `installer launcher runs the wait script under cmd c instead of cmd k`() {
        val script = java.nio.file.Path.of("C:\\Temp\\AirMirror-PC-update\\.airmirror-update-123.cmd")
        val command = PcInstaller.launchCommand(script)
        assertEquals(listOf("cmd.exe", "/c", "start \"\" /min cmd.exe /c \"$script\""), command)
        assertFalse(
            "直接 start 批处理会落到会残留的 cmd /K",
            command.last().startsWith("start \"\" /min \"$script"),
        )
    }

    @Test
    fun `installer update lock is exclusive and stale locks can be taken over`() {
        val dir = Files.createTempDirectory("am-update-lock")
        try {
            val first = PcInstaller.acquireLock(dir)
            assertTrue(Files.exists(first))
            val second = runCatching { PcInstaller.acquireLock(dir) }.exceptionOrNull()
            assertTrue("同一目录第二次加锁必须失败", second is IllegalStateException)

            // 把锁改成 10 分钟前，模拟上次进程被强杀
            Files.setLastModifiedTime(first, java.nio.file.attribute.FileTime.fromMillis(
                System.currentTimeMillis() - 11 * 60 * 1000L,
            ))
            val retry = PcInstaller.acquireLock(dir)
            assertTrue("陈旧锁必须允许抢占", Files.exists(retry))
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    @Test
    fun `wait script only launches the fake installer after the target pid exits`() {
        assumeTrue(System.getProperty("os.name").lowercase().contains("win"))
        val dir = Files.createTempDirectory("am-update-script")
        try {
            // 假安装器用 VBS（wscript 无控制台窗口）模拟真实 .exe 的 start 路径；
            // 若用 .cmd，Windows 的 start 会落到 cmd /K 托管，测试结束后残留空白 cmd 窗口。
            val fakeInstaller = dir.resolve("fake-setup.vbs")
            Files.writeString(
                fakeInstaller,
                listOf(
                    "Set fso = CreateObject(\"Scripting.FileSystemObject\")",
                    "folder = fso.GetParentFolderName(WScript.ScriptFullName)",
                    "Set f = fso.CreateTextFile(folder & \"\\marker.tmp\", True)",
                    "f.WriteLine \"done\"",
                    "f.Close",
                    // 先关闭文件再改名：测试看到 marker.txt 时不会再遇到 wscript 仍占用句柄导致临时目录删不掉。
                    "fso.MoveFile folder & \"\\marker.tmp\", folder & \"\\marker.txt\"",
                ).joinToString("\r\n", postfix = "\r\n"),
            )
            // 3 秒后自然退出的子进程，模拟旧客户端
            val child = ProcessBuilder("powershell", "-NoProfile", "-Command", "Start-Sleep -Seconds 3").start()
            val script = dir.resolve("wait.cmd")
            Files.writeString(script, PcInstaller.waitScript(child.pid(), "fake-setup.vbs"))

            val startedAt = System.currentTimeMillis()
            val cmd = ProcessBuilder("cmd.exe", "/c", script.toString()).start()
            // 宿主机繁忙时单次 tasklist 可达数秒，给足余量但仍小于脚本自身的 MAX_WAIT_TICKS 上限。
            assertTrue("等待脚本应在超时前自行结束", cmd.waitFor(90, TimeUnit.SECONDS))
            val elapsed = System.currentTimeMillis() - startedAt

            assertTrue("必须等旧进程退出后才拉起安装器（实测等待 ${elapsed}ms）", elapsed >= 2_500)
            // start 是异步的：等待脚本拉起假安装器后就退出，marker 由那个新窗口稍后写出。
            val marker = dir.resolve("marker.txt")
            val deadline = System.currentTimeMillis() + 10_000
            while (!Files.exists(marker) && System.currentTimeMillis() < deadline) Thread.sleep(100)
            assertTrue("旧进程退出后假安装器应被执行", Files.exists(marker))
            assertFalse(
                "旧进程此时不应还活着",
                ProcessHandle.of(child.pid()).map { it.isAlive }.orElse(false),
            )
        } finally {
            dir.toFile().deleteRecursively()
        }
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
