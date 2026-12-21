package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码守卫（PRD UI-03 / 设计 §10.2）：无障碍接线只允许经 A11y 适配层，
 * 新增交互改动接线点数量必须先更新这里的决策表，强迫作者当场做无障碍决策。
 */
class AccessibilityManifestTest {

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

    private fun source(name: String) = File(uiDir(), name).readText().replace("\r\n", "\n")

    private fun countOf(src: String, needle: String): Int = src.split(needle).size - 1

    /**
     * 真实点击接线点。`return@setOnClickListener` 是提前返回标签，不是接线点，但 substring 计数
     * 会把它算进去：SenderActivity 曾因此虚高 2（见下方决策表说明），ReceiverActivity 现在虚高 3。
     * 只减去标签、不追着数字改预期，避免每次重构都把决策表推高一次。
     */
    private fun clickSites(src: String): Int =
        countOf(src, "setOnClickListener") - countOf(src, "return@setOnClickListener")

    /**
     * 设计基线 34（Main 3 / Sender 11 / Receiver 20）之后的两次产品改动各新增一个接线点：
     * UX-01 空态诊断卡（Sender +1）、UI-02 次要入口折叠（Receiver +1），因此为 36；
     * UI-07 关于页入口（Main +1）与 About 页返回/开源声明/项目主页（+3），当前为 40。
     * T06113 信任中心在 Receiver 新增 8 个接线点：3 档模式行、信任行、清除全部、
     * 详情弹窗改名/撤销、重命名保存，Receiver 由 21 增至 29。
     * T06114 PIN 锁定机制在 Receiver 新增 2 个接线点：设置页 PIN 行、PIN 数字键盘（12 键共用一处循环接线），
     * Receiver 由 29 增至 31。
     * T06104 把空态动作循环从 SenderActivity 迁入 ErrorStateCard（源码 1 处循环，2026-12-21 起先为 2 枚，2026-12-22 起收口为仅重试发现图标 1 枚），
     * Sender 由 12 回到 11；加载卡取消按钮由 LoadingStateCard 自带（源码 1 处）。
     * T06105 新增扫码/改用投屏码/返回扫码三个入口，并给两处步数超限分支加了 return 标签，
     * 源码计数由 11 增至 16；三处新增入口都有 A11y 描述。
     * T06120 诊断指标看板在 Receiver 新增 2 个接线点（设置页指标行、弹窗导出摘要），源码计数由 31 增至 33；
     * 入口与导出按钮都有 A11y 描述，正文保留可读文本。
     * 2026-11-26 S3776 重构：SenderActivity 的设备头/动作按钮点击体抽成命名方法，
     * 两处 `return@setOnClickListener` 标签随之移除（该标签此前被 substring 计入接线点），源码计数由 16 回到 14。
     * 2026-11-30 计数口径改为 [clickSites]：只数真实接线，扣除 `return@` 标签，因此不再被重构标签扰动。
     * 同口径下 Receiver 的两次功能增量为：T06421 画质 HUD 行 +1（31→32）、
     * T06620 P2A 权限向导 +2（控制总开关行、无障碍行，32→34），三处均经 A11y.describe 配名。
     * T06828 明文兼容行 +1（34→35）：这条是「整段会话不加密」的总闸，必须可由读屏用户亲手开合，
     * 因此除 A11y.describe 外还经 A11y.switchRow 标开关态，代价（画面与投屏码明文）随文本一并读出。
     * T06922 PIN 从无障碍树移除，新增「朗读 PIN」入口 +1（35→36），该入口只在用户主动触发时播报。
     * 本节基线之后源码计数由 36 增至 43（含 T08620 投屏轻触切换系统栏等未逐条补记的接线点），
     * 本次 T08597 再 +2：4 张入口卡共用 1 处循环接线、首页「完成」+1；Sheet 标题栏「关闭」
     * 由 BottomSheetPanel 自带，不在此文件计数。当前 Receiver 源码计数为 45，新增接线点均有
     * A11y.describe 或可直接朗读的文本，Sheet 标题另设 accessibilityPaneTitle。
     * T08577（FR-17）再加 +2：设置页「发送文本输入」「发送剪贴板内容」两行独立授权开关（45→47），
     * 两行都经 A11y.describe + A11y.switchRow 配名并上报开关态；浮层里的文本/剪贴板入口
     * 属于 ControlOverlayView，不在本文件计数。
     * T08745 再 +1（47→48）：A2P 控制中「重新显示控制工具栏」行，承接 X 只隐藏工具栏后的恢复路径，
     * 行本身经 A11y.describe 配名；隐藏后的浮标在 ControlOverlayView，不在此文件计数。
     * T09204 再 +1（48→49）：投屏右下角无文字横竖切换图标，经 A11y.describe 随方向更新动作描述。
     * 2026-12-22 按钮反馈再加 +2（49→51）：远程控制 Sheet 的「震动反馈」「音效反馈」两行独立开关，
     * 两行均经 A11y.describe + A11y.switchRow 配名并上报开关态。
     */
    @Test
    fun `点击接线点数量与无障碍决策表一致`() {
        assertEquals(5, clickSites(source("MainActivity.kt")))
        assertEquals(14, clickSites(source("SenderActivity.kt")))
        assertEquals(51, clickSites(source("ReceiverActivity.kt")))
        assertEquals(3, clickSites(source("AboutActivity.kt")))
        assertEquals(1, countOf(source("ReceiverActivity.kt"), "setOnLongClickListener"))
        assertEquals(1, clickSites(source("ErrorStateCard.kt")))
        assertEquals(1, clickSites(source("LoadingStateCard.kt")))
        assertEquals(1, clickSites(source("QrScanActivity.kt")))
    }

    @Test
    fun `每个点击接线点都配了可访问名`() {
        mapOf(
            "MainActivity.kt" to 5,
            "SenderActivity.kt" to 14,
            "ReceiverActivity.kt" to 51,
            "AboutActivity.kt" to 3,
            "ErrorStateCard.kt" to 1,
            "LoadingStateCard.kt" to 1,
            "QrScanActivity.kt" to 1,
        ).forEach { (file, sites) ->
            val src = source(file)
            // 图标按钮的可访问名在 UiKit.iconButton 内部统一登记，Activity 不必再写一遍同一文案。
            val describes = countOf(src, "A11y.describe(") + countOf(src, "UiKit.iconButton(")
            assertTrue("$file 描述接线 $describes < 接线点 $sites", describes >= sites)
        }
    }

    @Test
    fun `界面层不得直写无障碍属性`() {
        val allowed = setOf("A11y.kt", "A11yCopy.kt")
        val offenders = uiDir().walkTopDown()
            .filter { it.isFile && it.extension == "kt" && it.name !in allowed }
            .filter { file ->
                val src = file.readText()
                src.contains("contentDescription =") ||
                    src.contains("importantForAccessibility =") ||
                    src.contains("accessibilityLiveRegion =") ||
                    src.contains("announceForAccessibility(")
            }
            .map { it.name }
            .toList()
        assertTrue("直写无障碍属性：$offenders", offenders.isEmpty())
    }

    @Test
    fun `文案层不依赖 android`() {
        val src = source("A11yCopy.kt")
        assertFalse("A11yCopy 引入 android 后无法在 JVM 单测里锁文案", src.contains("import android."))
        val frameworkRef = Regex("\\bandroid\\.(content|view|os|app|util|graphics|accessibility)\\.")
        assertFalse("文案层引用了框架类：${frameworkRef.find(src)?.value}", frameworkRef.containsMatchIn(src))
        assertTrue(src.contains("object A11yCopy"))
    }

    @Test
    fun `每秒刷新文本不得接入实时播报`() {
        val src = source("ReceiverActivity.kt")
        listOf("countdownText", "endText", "qualityBadge").forEach { view ->
            assertFalse("$view 每秒变化，不能设 liveStatus", src.contains("A11y.liveStatus($view"))
        }
        assertTrue("倒计时文本仍只更新可见文本", src.contains("countdownText.text ="))
    }

    @Test
    fun `三张图片各有替代描述或标记为装饰`() {
        val src = source("ReceiverActivity.kt")
        assertTrue("投屏二维码缺替代描述", src.contains("A11y.describe(this, A11yCopy.mirrorQr())"))
        assertTrue("浏览器二维码缺替代描述", src.contains("A11y.describe(this, A11yCopy.browserQr())"))
        val dlna = src.substring(src.indexOf("dlnaImageView = ImageView"), src.indexOf("root.addView(\n            dlnaImageView"))
        assertTrue("本地图片层应标记装饰", dlna.contains("A11y.decorative(this)"))
        assertTrue("画面层应标记装饰", src.contains("A11y.decorative(surfaceView)"))
        assertTrue("倒计时环应标记装饰", src.contains("ring = CountdownRingView(this).apply { A11y.decorative(this) }"))
    }

    @Test
    fun `长按捕获层对无障碍隐藏`() {
        val src = source("ReceiverActivity.kt")
        val start = src.indexOf("longPressCatcher =")
        assertTrue("未找到长按捕获层", start >= 0)
        val body = src.substring(start, minOf(src.length, start + 900))
        assertTrue(body.contains("A11y.decorative(this)"))
    }

    @Test
    fun `覆盖层打开时隐藏底页关闭时恢复`() {
        val src = source("ReceiverActivity.kt")
        val showSettings = src.substring(src.indexOf("private fun showSettings"))
            .substringBefore("private fun hideSettings")
        assertTrue(showSettings.contains("A11y.hideSubtree(waiting)"))
        assertTrue(showSettings.contains("A11y.hideSubtree(settingsEntry)"))
        val hideSettings = src.substring(src.indexOf("private fun hideSettings"))
            .substringBefore("private fun buildPromptBar")
        assertTrue(hideSettings.contains("A11y.showSubtree(waiting)"))
        assertTrue(hideSettings.contains("A11y.showSubtree(settingsEntry)"))

        val showOnboarding = src.substring(src.indexOf("private fun showOnboarding"))
            .substringBefore("private fun renderOnboardingStep")
        assertTrue(showOnboarding.contains("A11y.hideSubtree(waiting)"))
        assertTrue(showOnboarding.contains("A11y.hideSubtree(settingsEntry)"))
        val finishOnboarding = src.substring(src.indexOf("private fun finishOnboarding"))
            .substringBefore("private fun renderCode")
        assertTrue(finishOnboarding.contains("A11y.showSubtree(waiting)"))
        assertTrue(finishOnboarding.contains("A11y.showSubtree(settingsEntry)"))
    }

    @Test
    fun `投屏中移动端仍整屏只留画面`() {
        val src = source("ReceiverActivity.kt")
        val start = src.indexOf("private fun onCasting")
        assertTrue(start >= 0)
        val body = src.substring(start, minOf(src.length, start + 1200))
        assertFalse("TV 接收端也默认隐藏设置入口，不再强制常驻", body.contains("TvFocus.isTvMode(this)"))
        assertTrue("TalkBack 必须保留可达入口", body.contains("A11y.talkBackEnabled(this)"))
        assertTrue(body.contains("settingsEntry.visibility = if (casting && !keepSettingsEntry && systemBarsHidden)"))
    }

    @Test
    fun `码描述只在换码或锁定翻转时改写并播报`() {
        val src = source("ReceiverActivity.kt")
        // 面板先判描述、再改倒计时文本：每秒 tick 不再重写读屏描述（R8）
        val panel = src.substring(src.indexOf("private fun refreshCodePanel"))
            .substringBefore("private fun updateCodeA11y")
        val a11yCall = panel.indexOf("updateCodeA11y(")
        assertTrue("面板必须先判定码描述", a11yCall >= 0)
        val tick = panel.indexOf("countdownText.text =")
        assertTrue("倒计时刷新必须在码描述判定之后", tick > a11yCall)

        val a11y = src.substring(src.indexOf("private fun updateCodeA11y"))
            .substringBefore("private fun refreshBrowserRow")
        assertTrue(a11y.contains("if (a11yKey == lastCodeA11yKey) return"))
        assertTrue(a11y.contains("A11yCopy.codeRotated("))
        assertTrue(a11y.contains("A11yCopy.codeLocked()"))
        assertTrue("首帧不播报", a11y.contains("val first = lastCodeA11yKey == null"))
        val guarded = a11y.indexOf("if (a11yKey == lastCodeA11yKey) return")
        assertTrue("换码播报必须落在变更判定内", a11y.indexOf("A11y.announce(codeSlot, A11yCopy.codeRotated(") > guarded)
        assertTrue("锁定播报必须落在变更判定内", a11y.indexOf("A11y.announce(codeSlot, A11yCopy.codeLocked()") > guarded)
    }

    @Test
    fun `适配层接口保持最小且幂等`() {
        val src = source("A11y.kt")
        listOf(
            "fun describe(",
            "fun switchRow(",
            "fun decorative(",
            "fun hideSubtree(",
            "fun showSubtree(",
            "fun liveStatus(",
            "fun announce(",
            "fun talkBackEnabled(",
            "fun traversalOrder(",
        ).forEach { assertTrue("缺适配接口：$it", src.contains(it)) }
        assertTrue("announce 必须节流", src.contains("THROTTLE_MS"))
        assertFalse("适配层保持最小接口，不引 AccessibilityAction", src.contains("AccessibilityAction."))
        assertFalse("minSdk 22 仍不可用 API 28 标题语义", src.contains("isHeading"))
        assertFalse("适配层不引入 AndroidX", src.contains("androidx."))
        assertTrue("minSdk 22 应启用 API 22 遍历先后（T04908 裁决 1）", src.contains("setAccessibilityTraversalBefore("))
        assertTrue("遍历先后须成对可回退", src.contains("setAccessibilityTraversalAfter("))
    }

    @Test
    fun `待连接页焦点与无障碍遍历顺序按视觉顺序串接（T04908 裁决 1）`() {
        val tv = source("TvFocus.kt")
        assertTrue("TvFocus 缺 D-pad 链助手", tv.contains("fun chain("))
        assertTrue("D-pad 链须用 nextFocusDownId 覆盖几何搜索", tv.contains("nextFocusDownId"))
        assertTrue("D-pad 链须可回退（nextFocusUpId）", tv.contains("nextFocusUpId"))
        val recv = source("ReceiverActivity.kt")
        assertTrue("待连接页须串 显示设置→更多信息", recv.contains("TvFocus.chain(settingsEntry, moreInfoToggle)"))
        assertTrue("待连接页须经 A11y 设 显示设置→更多信息 的无障碍遍历顺序",
            recv.contains("A11y.traversalOrder(settingsEntry, moreInfoToggle)"))
        assertFalse("遍历先后统一走 A11y 适配层，界面层不得直写", recv.contains("setAccessibilityTraversalBefore("))
        assertFalse("遍历先后统一走 A11y 适配层，TvFocus 不得直写", tv.contains("setAccessibilityTraversalBefore("))
    }
}
