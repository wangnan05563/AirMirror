package io.github.wangnan05563.airmirror.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowToast
import java.io.File
import java.io.FileOutputStream

/** T06105 页面级回归：默认扫码、无相机/识别失败切投屏码，以及自动选中的源码接线点。 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-320dpi")
class SenderTwoStepUiTest {

    private fun projectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(8) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            val parent = dir.parentFile ?: return@repeat
            dir = parent
        }
        throw AssertionError("未定位到项目根，cwd=" + System.getProperty("user.dir"))
    }

    private fun uiDir() = File(projectRoot(), "app/src/main/java/io/github/wangnan05563/airmirror/ui")

    private fun save(bitmap: Bitmap, name: String) {
        val outDir = File(projectRoot(), "docs/assets/two-step-cast-20261123").apply { mkdirs() }
        val file = File(outDir, "$name-20261123.png")
        FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        assertTrue("截图必须落盘：${file.name}", file.length() > 1_000L)
    }

    @Test
    fun `相机可用时默认露出扫码`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        set(a, "cameraAvailable", true)
        set(a, "entryMode", TwoStepCastPolicy.EntryMode.SCAN)
        set(a, "entryReason", "")
        invoke(a, "refreshEntryVisibility")
        layout(a)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(View.VISIBLE, (field(a, "scanRow") as View).visibility)
        assertEquals(View.GONE, (field(a, "codeRow") as View).visibility)
        assertTrue("扫码按钮必须在首屏", visible(a.window.decorView, "扫码连接"))
        assertTrue("必须有投屏码回退入口", visible(a.window.decorView, "改用投屏码"))
        val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        a.window.decorView.draw(Canvas(bitmap))
        save(bitmap, "two-step-scan-360dp")
    }

    @Test
    fun `发现到在线设备时扫码入口仍稳定显示`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        set(a, "cameraAvailable", true)
        set(a, "entryMode", TwoStepCastPolicy.EntryMode.SCAN)
        set(a, "entryReason", "")
        val registry = field(a, "devices") as io.github.wangnan05563.airmirror.net.DeviceRegistry
        registry.report("fp-box", "A4091-14", "AMRC", "192.168.50.17:1")
        assertTrue("测试前提：设备确实在线", registry.rows().any { it.online })
        invoke(a, "refreshEntryVisibility")
        layout(a)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("有在线设备时扫码行也必须在", View.VISIBLE, (field(a, "scanRow") as View).visibility)
        assertTrue("有在线设备时扫码按钮不能消失", visible(a.window.decorView, "扫码连接"))
    }

    @Test
    fun `扫码失败切换投屏码并保留输入框`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        set(a, "cameraAvailable", true)
        set(a, "entryMode", TwoStepCastPolicy.EntryMode.CODE)
        set(a, "entryReason", "没识别到投屏二维码，已切换到投屏码")
        invoke(a, "refreshEntryVisibility")
        layout(a)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(View.GONE, (field(a, "scanRow") as View).visibility)
        assertEquals(View.VISIBLE, (field(a, "codeRow") as View).visibility)
        val input = field(a, "codeInput") as EditText
        assertEquals(View.VISIBLE, input.visibility)
        assertEquals("没识别到投屏二维码，已切换到投屏码", (field(a, "entryNote") as TextView).text.toString())
        assertTrue("投屏码回退必须有提交按钮", visible(a.window.decorView, "用码连接"))
        assertTrue("允许返回扫码重试", visible(a.window.decorView, "返回扫码"))
        val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        a.window.decorView.draw(Canvas(bitmap))
        save(bitmap, "two-step-code-360dp")
    }

    @Test
    fun `取消设备选择后重置步骤计数并允许重新发起`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        val row = io.github.wangnan05563.airmirror.net.DeviceRegistry.Row(
            "fp-1", "客厅电视", listOf("AMRC"), true, null,
        )
        val actions = listOf(DeviceCardPolicy.CardAction.MIRROR)
        val click = a.javaClass.getDeclaredMethod(
            "handleHeaderClick",
            io.github.wangnan05563.airmirror.net.DeviceRegistry.Row::class.java,
            List::class.java,
        ).apply { isAccessible = true }
        val budget = field(a, "decisions") as TwoStepCastPolicy.Budget

        click.invoke(a, row, actions)
        assertEquals("fp-1", field(a, "expandedFingerprint"))
        assertEquals(1, budget.used)

        click.invoke(a, row, actions)
        assertEquals(null, field(a, "expandedFingerprint"))
        assertEquals("取消选择必须释放已消耗的步骤计数", 0, budget.used)

        click.invoke(a, row, actions)
        assertEquals("取消后再次点击必须能重新展开", "fp-1", field(a, "expandedFingerprint"))
        assertEquals(1, budget.used)
    }

    @Test
    fun `推送视频仅给替代路径不扣步骤且保留动作区`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        val row = io.github.wangnan05563.airmirror.net.DeviceRegistry.Row(
            "fp-1", "客厅电视", listOf("AMRC"), true, null,
        )
        val actions = listOf(
            DeviceCardPolicy.CardAction.MIRROR,
            DeviceCardPolicy.CardAction.PUSH_VIDEO,
        )
        val header = a.javaClass.getDeclaredMethod(
            "handleHeaderClick",
            io.github.wangnan05563.airmirror.net.DeviceRegistry.Row::class.java,
            List::class.java,
        ).apply { isAccessible = true }
        val budget = field(a, "decisions") as TwoStepCastPolicy.Budget
        header.invoke(a, row, actions)
        assertEquals("fp-1", field(a, "expandedFingerprint"))
        assertEquals(1, budget.used)

        val targetClass = Class.forName("io.github.wangnan05563.airmirror.ui.SenderActivity\$Target")
        val ctor = targetClass.getDeclaredConstructor(
            String::class.java, String::class.java, Int::class.javaPrimitiveType, String::class.java,
        ).apply { isAccessible = true }
        val target = ctor.newInstance("客厅电视", "192.168.50.17", 45678, "fp-1")
        val actionClick = a.javaClass.getDeclaredMethod(
            "handleActionClick",
            targetClass,
            DeviceCardPolicy.CardAction::class.java,
        ).apply { isAccessible = true }
        actionClick.invoke(a, target, DeviceCardPolicy.CardAction.PUSH_VIDEO)

        assertEquals("推送视频失败后动作区必须保留，便于直接改点镜像屏幕", "fp-1", field(a, "expandedFingerprint"))
        assertEquals("未发起会话的替代路径提示不能消耗步骤预算", 1, budget.used)
        assertTrue("必须还能继续选择镜像屏幕", budget.remaining >= 1)
        assertTrue(
            "必须给出推送视频的替代路径",
            ShadowToast.getTextOfLatestToast()?.contains("暂未内置") == true,
        )

        header.invoke(a, row, actions)
        assertEquals("再次点击设备只收起当前卡片", null, field(a, "expandedFingerprint"))
        assertEquals("收起后预算归零，可重新选择", 0, budget.used)
        assertFalse(
            "不能提示本轮已用 2 步",
            ShadowToast.getTextOfLatestToast()?.contains("本次投屏已用 2 步") == true,
        )
    }

    @Test
    fun `大屏拒绝后再次发起连接会重置步骤计数`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        val budget = field(a, "decisions") as TwoStepCastPolicy.Budget
        assertTrue(budget.take())
        assertTrue(budget.take())
        assertFalse("测试前提：一轮两步已用完", budget.take())
        val targetClass = Class.forName("io.github.wangnan05563.airmirror.ui.SenderActivity\$Target")
        val ctor = targetClass.getDeclaredConstructor(
            String::class.java, String::class.java, Int::class.javaPrimitiveType, String::class.java,
        ).apply { isAccessible = true }
        val target = ctor.newInstance("客厅电视", "192.168.50.17", 45678, "fp-box")
        val connect = a.javaClass.getDeclaredMethod(
            "connectTo", targetClass, String::class.java, String::class.java,
        ).apply { isAccessible = true }
        connect.invoke(a, target, "", null)
        assertEquals("T09201：再次发起投屏必须重置上一轮已用完的步骤预算", 0, budget.used)
    }

    @Test
    fun `自动选中只在首次稳定窗口执行并记录成功设备`() {
        val sender = File(uiDir(), "SenderActivity.kt").readText()
        assertTrue("自动选中必须接纯策略层", sender.contains("TwoStepCastPolicy.autoTarget("))
        assertTrue("自动连接只能尝试一次", sender.contains("autoAttempted = true"))
        assertTrue("首帧成功才写上次设备", sender.contains("store.saveLastCastTarget("))
        assertTrue("扫码结果必须落到一次性令牌连接", sender.contains("connectTo(target, link.token"))
        assertFalse("不得用异常类名/堆栈占位", sender.contains("printStackTrace"))
    }

    @Test
    fun `扫码页声明相机权限与实时识别 Activity`() {
        val manifest = File(projectRoot(), "app/src/main/AndroidManifest.xml").readText()
        assertTrue("T09180 实时扫码必须声明 CAMERA 权限", manifest.contains("android.permission.CAMERA"))
        assertTrue("没有相机的设备仍可安装并回退投屏码", manifest.contains("android:required=\"false\""))
        assertTrue("实时扫码页必须注册", manifest.contains(".ui.QrScanActivity"))
        assertFalse("旧系统拍照 FileProvider 已下线", manifest.contains("androidx.core.content.FileProvider"))
    }

    private fun layout(activity: android.app.Activity) {
        activity.window.decorView.measure(
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
        )
        activity.window.decorView.layout(0, 0, 720, 1280)
    }

    private fun set(activity: android.app.Activity, name: String, value: Any?) {
        activity.javaClass.getDeclaredField(name).apply { isAccessible = true }.set(activity, value)
    }

    private fun field(activity: android.app.Activity, name: String): Any? =
        activity.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(activity)

    private fun invoke(activity: android.app.Activity, name: String) {
        activity.javaClass.getDeclaredMethod(name).apply { isAccessible = true }.invoke(activity)
    }

    private fun visible(root: View, text: String): Boolean = findText(root, text)?.visibility == View.VISIBLE

    private fun findText(root: View, target: String): TextView? {
        if (root is TextView && root.text?.toString() == target) return root
        if (root is android.view.ViewGroup) for (i in 0 until root.childCount) {
            findText(root.getChildAt(i), target)?.let { return it }
        }
        return null
    }
}
