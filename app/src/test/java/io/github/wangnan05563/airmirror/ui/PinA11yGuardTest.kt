package io.github.wangnan05563.airmirror.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** T06922：PIN 不得以明文进入无障碍树；读屏用户只允许通过显式「朗读 PIN」入口按需播报。 */
class PinA11yGuardTest {

    private fun source(path: String): String {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(8) {
            val settings = File(dir, "settings.gradle.kts")
            if (settings.isFile) return File(dir, path).readText()
            dir = dir.parentFile ?: return@repeat
        }
        throw AssertionError("未定位到项目根")
    }

    @Test
    fun `pin display is hidden from accessibility tree and only spoken on demand`() {
        val activity = source("app/src/main/java/io/github/wangnan05563/airmirror/ui/ReceiverActivity.kt")
        val copy = source("app/src/main/java/io/github/wangnan05563/airmirror/ui/A11yCopy.kt")

        assertTrue("PIN 显示必须从无障碍树移除", activity.contains("A11y.decorative(pinDisplay)"))
        assertTrue("必须提供显式朗读入口", activity.contains("A11yCopy.pinRead()"))
        assertTrue("朗读入口只能按需播报 PIN", activity.contains("A11yCopy.pinSpoken("))
        assertFalse("不得把 PIN 直接写进等待页描述", activity.contains("A11yCopy.pinWaiting(pin"))
        assertFalse("不得把 PIN 直接写进设置行描述", activity.contains("A11yCopy.pinRow(pin"))
        assertFalse("A11yCopy 不得再提供带 PIN 的树内描述", copy.contains("fun pinWaiting(pin"))
        assertFalse("A11yCopy 不得再提供带 PIN 的设置行描述", copy.contains("fun pinRow(pin"))
    }
}
