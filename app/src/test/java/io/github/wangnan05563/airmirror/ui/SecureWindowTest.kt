package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.content.Context
import android.content.pm.ApplicationInfo
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import io.github.wangnan05563.airmirror.receiver.ReceiverHost
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * T06832 第 1 项 + T09199：四个页面都走 SecureWindow.protect；
 * 调试包默认允许截图方便 QA 取证，需要时可用全局开关临时恢复 FLAG_SECURE。
 *
 * 运行期断言管住「调试包默认不拦截图、开关能恢复保护」，源码守卫管住
 * 「以后新增的 manifest 页面也走同一条路」。
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class SecureWindowTest {

    private fun launched(clazz: Class<out Activity>): Activity =
        Robolectric.buildActivity(clazz).setup().get().also { ShadowLooper.idleMainLooper() }

    /** 与 PinAccessUiTest 同一口径：接收端主机是进程级单例，起过就要清掉，否则串到同沙箱的其它用例。 */
    @Before
    fun resetHostBefore() = resetReceiverHost()

    @After
    fun resetHostAfter() {
        Settings.Global.putInt(
            ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver,
            SecureWindowPolicy.DEBUG_SECURE_KEY,
            0,
        )
        resetReceiverHost()
    }

    private fun resetReceiverHost() {
        val f = ReceiverHost::class.java.getDeclaredField("instance").apply { isAccessible = true }
        val host = f.get(null) as? ReceiverHost
        runCatching { host?.session?.stop() }
        runCatching { host?.shutdown() }
        f.set(null, null)
    }

    @Test
    fun `调试包默认允许截图，正式包默认受保护`() {
        val debuggable = (ApplicationProvider.getApplicationContext<Context>().applicationInfo.flags and
            ApplicationInfo.FLAG_DEBUGGABLE) != 0
        for (clazz in listOf(MainActivity::class.java, SenderActivity::class.java, AboutActivity::class.java, ReceiverActivity::class.java, QrScanActivity::class.java)) {
            val activity = launched(clazz)
            if (debuggable) {
                assertFalse("${clazz.simpleName} 调试包不应再挂 FLAG_SECURE", SecureWindow.isProtected(activity))
            } else {
                assertTrue("${clazz.simpleName} 正式包必须带 FLAG_SECURE", SecureWindow.isProtected(activity))
            }
            activity.finish()
        }
    }

    @Test
    fun `调试包可显式开启保护，正式包恒受保护`() {
        Settings.Global.putInt(
            ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver,
            SecureWindowPolicy.DEBUG_SECURE_KEY,
            1,
        )
        val activity = launched(MainActivity::class.java)
        assertTrue("调试开关写 1 后应恢复 FLAG_SECURE", SecureWindow.isProtected(activity))
        activity.finish()
        assertTrue(SecureWindowPolicy.shouldApply(debuggable = false, debugSecureOn = false))
    }

    @Test
    fun `manifest 里每个页面都在 onCreate 里接了保护，新增页面漏接会被这条拦住`() {
        val manifest = File(projectRoot(), "app/src/main/AndroidManifest.xml")
        val declared = Regex("""android:name="\.ui\.(\w+Activity)"""").findAll(manifest.readText())
            .map { it.groupValues[1] }.toList()
        assertEquals(5, declared.size)

        for (name in declared) {
            val source = File(projectRoot(), "app/src/main/java/io/github/wangnan05563/airmirror/ui/$name.kt")
            assertTrue("找不到 $name 的源码", source.isFile)
            assertTrue("$name 未调用 SecureWindow.protect", source.readText().contains("SecureWindow.protect(this)"))
        }
    }

    private fun projectRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "app/src/main/AndroidManifest.xml").isFile) {
            dir = dir.parentFile
        }
        return requireNotNull(dir) { "找不到工程根目录" }
    }
}