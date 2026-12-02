package io.github.wangnan05563.airmirror.pc.update

import java.awt.GraphicsEnvironment
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import javax.swing.JFrame
import javax.swing.JMenuItem
import javax.swing.KeyStroke
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test

/**
 * 菜单结构冒烟。
 *
 * 界面本身没法自动点，但「入口在不在、热键对不对、有没有点错菜单」是可以断言的——
 * 这段最容易被后续改界面时悄悄删掉，所以值得锁一下。无显示环境（CI headless）跳过。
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
}
