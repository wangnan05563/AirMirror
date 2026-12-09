package io.github.wangnan05563.airmirror.pc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.ClipboardOwner
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.StringSelection
import java.awt.datatransfer.Transferable
import java.awt.event.KeyEvent
import java.io.File

/**
 * T08577 / AC-10：PC 侧文本与剪贴板注入**只写不读**。
 *
 * 行为层用假 Clipboard / 假按键记录每一次调用；源码层再扫一遍，
 * 确认被控端实现里没有任何读取剪贴板内容的 API。
 */
class PcInputInjectorWriteOnlyTest {

    private class RecordingClipboard : Clipboard("fake") {
        val writes = mutableListOf<String>()
        var readAttempts = 0

        override fun setContents(contents: Transferable?, owner: ClipboardOwner?) {
            writes += (contents as StringSelection).getTransferData(DataFlavor.stringFlavor) as String
        }

        override fun getContents(requestor: Any?): Transferable? {
            readAttempts++
            return null
        }
    }

    private val clipboard = RecordingClipboard()
    private val taps = mutableListOf<String>()

    private fun backend() = PcInputInjector.AwtRobotBackend(
        clipboardProvider = { clipboard },
        keyTap = PcInputInjector.AwtRobotBackend.KeyTap { code, shift, control ->
            taps += "$code/$shift/$control"
        },
    )

    @Test
    fun `set clipboard writes and never reads`() {
        assertEquals("", backend().setClipboard("hello"))
        assertEquals(listOf("hello"), clipboard.writes)
        assertEquals(0, clipboard.readAttempts)
    }

    @Test
    fun `empty clipboard write clears without reading`() {
        assertEquals("", backend().setClipboard(""))
        assertEquals(listOf(""), clipboard.writes)
        assertEquals(0, clipboard.readAttempts)
    }

    @Test
    fun `ascii text is typed by key taps without touching the clipboard`() {
        assertEquals("", backend().typeText("Hi 1", allowClipboardFallback = false))
        assertEquals(4, taps.size)
        assertTrue("大写必须带 Shift：$taps", taps.first() == "${KeyEvent.VK_H}/true/false")
        assertEquals("${KeyEvent.VK_I}/false/false", taps[1])
        assertEquals("${KeyEvent.VK_SPACE}/false/false", taps[2])
        assertEquals("${KeyEvent.VK_1}/false/false", taps[3])
        assertTrue(clipboard.writes.isEmpty())
        assertEquals(0, clipboard.readAttempts)
    }

    @Test
    fun `unmappable characters fall back to write then paste`() {
        assertEquals("", backend().typeText("中文", allowClipboardFallback = true))
        assertEquals(listOf("中文"), clipboard.writes)
        assertEquals(listOf("${KeyEvent.VK_V}/false/true"), taps)
        assertEquals(0, clipboard.readAttempts)
    }

    @Test
    fun `mixed text keeps write order and never reads`() {
        assertEquals("", backend().typeText("a中b", allowClipboardFallback = true))
        assertEquals(listOf("中"), clipboard.writes)
        assertEquals(3, taps.size)
        assertEquals("${KeyEvent.VK_V}/false/true", taps[1])
        assertEquals(0, clipboard.readAttempts)
    }

    @Test
    fun `unmappable text is rejected when clipboard fallback is not authorized`() {
        assertEquals(
            io.github.wangnan05563.airmirror.protocol.ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire,
            backend().typeText("中文", allowClipboardFallback = false),
        )
        assertTrue(taps.isEmpty())
        assertTrue(clipboard.writes.isEmpty())
        assertEquals(0, clipboard.readAttempts)
    }

    @Test
    fun `clipboard failure surfaces as injection failed without leaking content`() {
        val failing = object : Clipboard("failing") {
            override fun setContents(contents: Transferable?, owner: ClipboardOwner?) {
                throw IllegalStateException("clipboard busy: $contents")
            }

            override fun getContents(requestor: Any?): Transferable? = null
        }
        val injector = PcInputInjector(
            session = io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine(),
            backend = PcInputInjector.AwtRobotBackend(clipboardProvider = { failing }),
        )
        assertEquals(
            io.github.wangnan05563.airmirror.protocol.ControlErrorCode.INJECTION_FAILED.wire,
            injector.setClipboard("SECRET"),
        )
    }

    @Test
    fun `controlled side sources contain no clipboard read api`() {
        val root = listOf(
            File(System.getProperty("user.dir")),
            File(System.getProperty("user.dir"), "pc-client"),
        ).firstOrNull { File(it, "src/main/kotlin/io/github/wangnan05563/airmirror/pc").isDirectory }
            ?: error("找不到 pc-client 源码根：${System.getProperty("user.dir")}")
        val dir = File(root, "src/main/kotlin/io/github/wangnan05563/airmirror/pc")
        val forbidden = listOf("getContents", "getData(", "getTransferData", "DataFlavor", "getAvailableDataFlavors")
        listOf("PcInputInjector.kt", "PcTextClipboardSession.kt").forEach { name ->
            val text = File(dir, name).readText()
            val hits = forbidden.filter { text.contains(it) }
            assertTrue("$name 出现剪贴板读取 API：$hits", hits.isEmpty())
        }
    }
}
