package io.github.wangnan05563.airmirror.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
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
        assertTrue("扫码图标按钮必须在首屏", visibleDesc(a.window.decorView, A11yCopy.scanStart()))
        assertTrue("必须有投屏码图标入口", visibleDesc(a.window.decorView, A11yCopy.scanToCode()))
        val scan = field(a, "scanButton") as Button
        val toCode = field(a, "scanToCodeButton") as Button
        assertEquals("扫码按钮无可见文字", "", scan.text.toString())
        assertEquals("改用投屏码按钮无可见文字", "", toCode.text.toString())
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
        assertTrue("有在线设备时扫码图标按钮不能消失", visibleDesc(a.window.decorView, A11yCopy.scanStart()))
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
    fun `手机触屏下投屏码与地址输入框可触摸聚焦`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        layout(a)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()
        val codeInput = field(a, "codeInput") as EditText
        val addressInput = field(a, "addressInput") as EditText
        assertTrue("手机端投屏码输入框必须可触摸聚焦", codeInput.isFocusableInTouchMode)
        assertTrue("手机端 IP 地址输入框必须可触摸聚焦", addressInput.isFocusableInTouchMode)
        assertTrue("地址输入框应能获焦", addressInput.requestFocus())
        assertEquals("地址输入框获焦后焦点应在自身", addressInput.id, a.window.decorView.findFocus()?.id)
        assertTrue("投屏码输入框应能获焦", codeInput.requestFocus())
        assertEquals("投屏码输入框获焦后焦点应在自身", codeInput.id, a.window.decorView.findFocus()?.id)
        // 普通按钮在手机端仍不因触摸留下遥控器焦点框。
        val scan = field(a, "scanButton") as Button
        val direct = field(a, "addressConnectButton") as Button
        assertFalse("手机端普通图标按钮不应进入 touch-mode 焦点", scan.isFocusableInTouchMode || direct.isFocusableInTouchMode)
    }

    @Test
    fun `扫码与改用投屏码与直接连接均为无文字图标按钮`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        set(a, "cameraAvailable", true)
        set(a, "entryMode", TwoStepCastPolicy.EntryMode.SCAN)
        set(a, "entryReason", "")
        invoke(a, "refreshEntryVisibility")
        layout(a)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val scan = field(a, "scanButton") as Button
        val toCode = field(a, "scanToCodeButton") as Button
        val direct = field(a, "addressConnectButton") as Button
        assertEquals("", scan.text.toString())
        assertEquals("", toCode.text.toString())
        assertEquals("", direct.text.toString())
        assertEquals(A11yCopy.scanStart(), scan.contentDescription.toString())
        assertEquals(A11yCopy.scanToCode(), toCode.contentDescription.toString())
        assertEquals(A11yCopy.addressConnect(), direct.contentDescription.toString())
        assertTrue("扫码图标按钮触控区应≥48dp", scan.width >= 96 && scan.height >= 96)
        assertTrue("底部直连图标按钮应显示", isShownUpTo(direct, a.window.decorView))
        assertTrue("底部直连图标按钮也应无文字且可点击", direct.hasOnClickListeners())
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

    @Test
    fun `扫码与投屏码入口可反复切换并可连续重试扫码`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        set(a, "cameraAvailable", true)
        set(a, "entryMode", TwoStepCastPolicy.EntryMode.SCAN)
        set(a, "entryReason", "")
        invoke(a, "refreshEntryVisibility")
        layout(a)
        Shadows.shadowOf(android.os.Looper.getMainLooper()).idle()

        val budget = field(a, "decisions") as TwoStepCastPolicy.Budget
        // 模拟旧回合已用满两步：入口切换属于可逆导航，不能再因此被拦下。
        assertTrue(budget.take())
        assertTrue(budget.take())

        val scanRow = field(a, "scanRow") as View
        val codeRow = field(a, "codeRow") as View
        val scanButton = field(a, "scanButton") as Button
        val scanToCode = field(a, "scanToCodeButton") as Button
        val codeToScan = field(a, "codeToScan") as TextView

        repeat(4) { round ->
            assertEquals("第 ${round + 1} 轮应从扫码入口开始", View.VISIBLE, scanRow.visibility)
            scanToCode.performClick()
            assertEquals(TwoStepCastPolicy.EntryMode.CODE, field(a, "entryMode"))
            assertEquals(View.VISIBLE, codeRow.visibility)
            assertEquals(View.GONE, scanRow.visibility)
            assertEquals("切投屏码开启新回合，不继承旧计数", 0, budget.used)
            assertFalse("反复切换不能出现步骤超限提示", stepLimitToastShown())

            codeToScan.performClick()
            assertEquals(TwoStepCastPolicy.EntryMode.SCAN, field(a, "entryMode"))
            assertEquals(View.VISIBLE, scanRow.visibility)
            assertEquals(View.GONE, codeRow.visibility)
            assertEquals(0, budget.used)
            assertFalse(stepLimitToastShown())
        }

        repeat(3) { round ->
            scanButton.performClick()
            val started = Shadows.shadowOf(a).nextStartedActivity
            assertNotNull("第 ${round + 1} 次点击扫码连接必须能打开扫码页", started)
            assertEquals(QrScanActivity::class.java.name, started.component?.className)
            assertFalse(stepLimitToastShown())

            // 扫码失败自动回退投屏码，返回扫码后仍能立刻重试。
            handleQrScanResult(a, QrScanActivity.RESULT_SCAN_ERROR, Intent().putExtra(QrScanActivity.EXTRA_SCAN_ERROR, "相机权限被拒绝"))
            assertEquals(TwoStepCastPolicy.EntryMode.CODE, field(a, "entryMode"))
            assertEquals("扫码失败自动回退不消耗步骤计数", 0, budget.used)
            assertFalse(stepLimitToastShown())

            codeToScan.performClick()
            assertEquals(TwoStepCastPolicy.EntryMode.SCAN, field(a, "entryMode"))
        }

        // 取消扫码后连续重试也保持可用，不会被历史步数锁死。
        repeat(2) {
            scanButton.performClick()
            assertNotNull("取消后再次点击扫码连接仍必须打开扫码页", Shadows.shadowOf(a).nextStartedActivity)
            handleQrScanResult(a, android.app.Activity.RESULT_CANCELED, null)
            assertEquals(TwoStepCastPolicy.EntryMode.SCAN, field(a, "entryMode"))
            assertEquals(0, budget.used)
            assertFalse(stepLimitToastShown())
        }
    }

    @Test
    fun `步骤计数耗尽后仍可切换设备并重新展开`() {
        val a = Robolectric.buildActivity(SenderActivity::class.java).setup().get()
        val rowA = io.github.wangnan05563.airmirror.net.DeviceRegistry.Row(
            "fp-a", "客厅电视", listOf("AMRC"), true, null,
        )
        val rowB = io.github.wangnan05563.airmirror.net.DeviceRegistry.Row(
            "fp-b", "卧室电视", listOf("AMRC"), true, null,
        )
        val actions = listOf(DeviceCardPolicy.CardAction.MIRROR)
        val click = a.javaClass.getDeclaredMethod(
            "handleHeaderClick",
            io.github.wangnan05563.airmirror.net.DeviceRegistry.Row::class.java,
            List::class.java,
        ).apply { isAccessible = true }
        val budget = field(a, "decisions") as TwoStepCastPolicy.Budget
        assertTrue(budget.take())
        assertTrue(budget.take())

        click.invoke(a, rowA, actions)
        assertEquals("旧计数耗尽也不能阻断展开设备", "fp-a", field(a, "expandedFingerprint"))
        assertEquals("展开设备开启新回合并记第 1 步", 1, budget.used)
        assertFalse(stepLimitToastShown())

        click.invoke(a, rowB, actions)
        assertEquals("可直接换选另一台设备", "fp-b", field(a, "expandedFingerprint"))
        assertEquals(1, budget.used)
        assertFalse(stepLimitToastShown())

        click.invoke(a, rowB, actions)
        assertEquals(null, field(a, "expandedFingerprint"))
        assertEquals(0, budget.used)
    }

    private fun handleQrScanResult(activity: android.app.Activity, resultCode: Int, data: Intent?) {
        activity.javaClass.getDeclaredMethod(
            "handleQrScanResult",
            Int::class.javaPrimitiveType,
            Intent::class.java,
        ).apply { isAccessible = true }.invoke(activity, resultCode, data)
    }

    private fun stepLimitToastShown(): Boolean =
        ShadowToast.getTextOfLatestToast()?.contains("本次投屏已用 2 步") == true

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

    private fun visibleDesc(root: View, description: String): Boolean {
        val view = findByDescription(root, description) ?: return false
        return isShownUpTo(view, root)
    }

    private fun findByDescription(root: View, description: String): View? {
        if (root.contentDescription?.toString() == description) return root
        if (root is android.view.ViewGroup) for (i in 0 until root.childCount) {
            findByDescription(root.getChildAt(i), description)?.let { return it }
        }
        return null
    }

    private fun isShownUpTo(v: View, root: View): Boolean {
        var cur: View? = v
        while (cur != null) {
            if (cur.visibility != View.VISIBLE) return false
            if (cur === root) return true
            cur = cur.parent as? View
        }
        return false
    }

    private fun findText(root: View, target: String): TextView? {
        if (root is TextView && root.text?.toString() == target) return root
        if (root is android.view.ViewGroup) for (i in 0 until root.childCount) {
            findText(root.getChildAt(i), target)?.let { return it }
        }
        return null
    }
}
