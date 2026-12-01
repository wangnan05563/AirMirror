package io.github.wangnan05563.airmirror.receiver

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T06828 项③ 的接线守卫：整段明文的会话必须由大屏显式放行，且拒绝点落在读 AUTH 之前。
 *
 * 这条闸门在 ReceiverSession 的 accept 线程里，单测层起不动整条接收端线程，所以锁源码接线
 * （与 DiscoveryWiringTest 同一手法）：逻辑一旦被搬走或只剩日志，这里就红。
 */
class PlainLegacyWiringTest {

    private val source: String by lazy { findSource() }

    private fun findSource(): String {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(8) {
            val file = File(dir, "app/src/main/java/io/github/wangnan05563/airmirror/receiver/ReceiverSession.kt")
            if (file.isFile) return file.readText()
            dir = dir.parentFile ?: return@repeat
        }
        throw AssertionError("未定位到 ReceiverSession.kt，cwd=" + System.getProperty("user.dir"))
    }

    /** 只看代码行：注释里解释「默认拒明文」的文案不算命中。 */
    private fun codeLines(): List<String> = source.lines().filter {
        val trimmed = it.trimStart()
        !trimmed.startsWith("*") && !trimmed.startsWith("//") && !trimmed.startsWith("/*")
    }

    @Test
    fun `明文会话按开关决定去留且拒绝发生在读授权之前`() {
        val lines = codeLines()
        val gate = lines.indexOfFirst { it.contains("!conn.secure && !pairing.plainLegacyEnabled()") }
        assertTrue("握手之后必须有一段按明文开关决定去留的闸门", gate >= 0)
        val block = lines.drop(gate).take(6).joinToString("\n")
        assertTrue("闸门必须当场拒掉：\n$block", block.contains("refuse(conn"))
        assertTrue("拒绝要计入防滥用闸门，不能白拒：\n$block", block.contains("throttle.refuse("))
        val auth = lines.indexOfFirst { it.contains("readAuth(conn)") }
        assertTrue("拒绝点必须早于读 AUTH（否则码已经在明文里跑了一趟）", auth > gate)
    }

    @Test
    fun `放行明文时必须留下可见告警`() {
        val lines = codeLines()
        assertTrue(
            "命中老发送端的明文会话要记一行 warn，不能悄悄降级",
            lines.any { it.contains("media in clear, legacy peer") && it.contains("Log.w") },
        )
        assertTrue(
            "加密会话另记一行，界面上的「已加密」与日志同一口径",
            lines.any { it.contains("media encrypted") },
        )
    }
}
