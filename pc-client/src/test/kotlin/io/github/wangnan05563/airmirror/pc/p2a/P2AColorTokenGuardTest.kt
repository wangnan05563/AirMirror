package io.github.wangnan05563.airmirror.pc.p2a

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** T06665：P2A 窗口颜色只能来自 [P2AColors]，禁止在页面文件里写 RGB 字面量。 */
class P2AColorTokenGuardTest {

    @Test
    fun `p2a windows contain no rgb literals`() {
        val root = listOf(
            File(System.getProperty("user.dir")),
            File(System.getProperty("user.dir"), "pc-client"),
        ).firstOrNull { File(it, "src/main/kotlin/io/github/wangnan05563/airmirror/pc/p2a").isDirectory }
            ?: error("找不到 pc-client 源码根：${System.getProperty("user.dir")}")
        val dir = File(root, "src/main/kotlin/io/github/wangnan05563/airmirror/pc/p2a")
        val files = listOf("P2AControlDock.kt", "P2AVideoView.kt")
        val rgb = Regex("""Color\(\s*0x""")
        files.forEach { name ->
            val text = File(dir, name).readText()
            val hits = rgb.findAll(text).map { it.value }.toList()
            assertTrue("$name 仍有硬编码 RGB：$hits", hits.isEmpty())
        }
    }
}
