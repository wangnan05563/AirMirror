package io.github.wangnan05563.airmirror.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * UX-01 源码守卫：空态诊断卡必须由固定动作驱动、就地生效、不引扫码。
 * 与 [EmptyDiagnosisTest]（纯逻辑）互补：这里锁「判决真的接进了界面渲染」，
 * 防止只留一个没被调用的映射函数（设计 §07「点击动作就地进入对应输入态，不跳新页面」）。
 */
class EmptyDiagnosisGuardTest {

    private fun projectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(8) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            val parent = dir.parentFile ?: return@repeat
            dir = parent
        }
        throw AssertionError("未定位到项目根，cwd=" + System.getProperty("user.dir"))
    }

    private fun sender(): String =
        File(projectRoot(), "app/src/main/java/io/github/wangnan05563/airmirror/ui/SenderActivity.kt")
            .readText().replace("\r\n", "\n")

    private fun card(): String =
        File(projectRoot(), "app/src/main/java/io/github/wangnan05563/airmirror/ui/ErrorStateCard.kt")
            .readText().replace("\r\n", "\n")

    @Test
    fun `诊断卡由固定动作循环渲染`() {
        val c = card()
        assertTrue(
            "按钮要遍历 EmptyDiagnosis.ACTIONS",
            c.contains("actions.forEachIndexed { index, action ->"),
        )
        assertTrue("默认动作集走统一出口", c.contains("actions: List<ErrorNotice.Action> = EmptyDiagnosis.ACTIONS"))
        assertTrue("文字按钮文案走统一出口", c.contains("text = ErrorNotice.actionLabel(action)"))
        assertTrue("按钮触控高度 ≥48dp", c.contains("minimumHeight = buttonHeight"))
        assertTrue("重试发现必须是开源图标按钮", c.contains("R.drawable.ic_refresh_cw") && c.contains("UiKit.iconButton("))
    }

    @Test
    fun `诊断卡接进列表上方且按判决显隐`() {
        val s = sender()
        assertTrue("卡片要加进列表容器", s.contains("addView(diagnosisCard, matchWidth())"))
        assertTrue("空态要消费结构化判决", s.contains("val cause = EmptyDiagnosis.of(verdict, registry)"))
        assertTrue("有诊断才亮卡", s.contains("diagnosisCard.visibility = View.VISIBLE"))
        assertTrue("无诊断要隐藏", s.contains("diagnosisCard.visibility = View.GONE"))
        assertTrue("诊断原因交给组件统一绑定", s.contains("diagnosisCard.bind(cause, EmptyDiagnosis.ACTIONS)"))
        assertTrue(
            "空列表必须有兜底诊断卡（不能因为判决 Found 或注册表不一致把重试入口藏掉）",
            s.contains("if (list.childCount == 0) {\n            bindDiagnosis(ErrorNotice.Cause.NO_DISCOVERY)"),
        )
        val nsd = s.substringAfter("browser = ServiceBrowser(").substringBefore("onLost = {")
        val selfFilter = nsd.indexOf("service.host in selfAddresses")
        val noteHit = nsd.indexOf("scanner?.noteMulticastHit()")
        assertTrue("NSD 自发现必须先过滤再记命中（否则列表空着判 Found，诊断卡几秒后消失）", selfFilter in 0 until noteHit)
    }

    @Test
    fun `固定动作就地生效不跳页`() {
        val s = sender()
        assertTrue("重试发现重起搜索窗口", s.contains("scanner?.begin()"))
        assertTrue("用投屏码连接切到投屏码入口", s.contains("ErrorNotice.Action.ENTER_CODE -> {"))
        assertTrue("切入口后焦点落在码输入框", s.contains("focusInput(codeInput)"))
        assertTrue("手动输 IP 聚焦地址输入框", s.contains("ErrorNotice.Action.ENTER_IP -> focusInput(addressInput)"))
        assertTrue("组件回调用宿主既有动作处理", s.contains("onAction = ::onDiagnosisAction"))
    }

    @Test
    fun `发送端空态不引扫码`() {
        assertFalse("发送端无相机入口，空态不得给 SCAN_QR（设计 §2.6 / §09）", sender().contains("SCAN_QR"))
        assertFalse("空态组件也不得引扫码", card().contains("SCAN_QR"))
    }
}