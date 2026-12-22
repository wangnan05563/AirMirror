package io.github.wangnan05563.airmirror.pc

import java.awt.Component
import java.awt.Container
import java.awt.Rectangle
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.SwingUtilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/**
 * PC 主窗口边框拖拽回归：宽屏双栏 <-> 窄屏单列来回切换后，
 * 字段不能被拉成超宽标签列、输入控件不能被裁到卡片外，授权卡说明也不能把最小宽度越撑越大。
 */
class PcMainResizeLayoutTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun installTheme() {
            SwingUtilities.invokeAndWait { PcTheme.install() }
        }
    }

    @Test
    fun `resizing from wide to narrow keeps fields and cards inside the window`() {
        val controls = previewSampleControls()
        val layout = PcMainLayout(controls)
        val panel = layout.panel

        layoutAt(layout, panel, 1100)
        assertTwoColumn(layout, expected = true)

        // 紧凑首屏 800dp 保持双栏；继续拖窄到 760/700 才折单列，再拖回宽屏恢复双栏。
        listOf(800, 760, 700, 1020, 1100).forEach { width ->
            layoutAt(layout, panel, width)
            assertControlsWithinPanel(panel, controls)
            assertFieldLabelsDoNotEatCard(panel, controls)
            assertCompactFieldWidths(panel, controls)
            assertAuthNotesFit(layout)

            if (width < 780) {
                assertTwoColumn(layout, expected = false)
            } else {
                assertTwoColumn(layout, expected = true)
            }
        }
    }

    @Test
    fun `compact initial window content width keeps cards and controls inside`() {
        val controls = previewSampleControls()
        val layout = PcMainLayout(controls)
        val panel = layout.panel

        // 800×540 窗口扣掉 14dp root border×2 后，内容区为 772×512。
        SwingUtilities.invokeAndWait {
            layout.applyResponsive(PcTheme.scale(800))
            panel.setSize(PcTheme.scale(772), PcTheme.scale(512))
            panel.validate()
            layoutTree(panel)
        }
        assertTwoColumn(layout, expected = true)
        assertControlsWithinPanel(panel, controls)
        assertFieldLabelsDoNotEatCard(panel, controls)
        assertCompactFieldWidths(panel, controls)
        assertAuthNotesFit(layout)
    }

    @Test
    fun `repeated narrow wide round trips do not accumulate preferred width`() {
        val controls = previewSampleControls()
        val layout = PcMainLayout(controls)
        val panel = layout.panel

        layoutAt(layout, panel, 1100)
        val authPrefBefore = layout.authGrid.preferredSize.width
        repeat(3) {
            layoutAt(layout, panel, 720)
            assertControlsWithinPanel(panel, controls)
            layoutAt(layout, panel, 1100)
        }
        assertControlsWithinPanel(panel, controls)
        assertTrue(
            "授权区首选宽度不应随来回拖拽越变越大：before=$authPrefBefore after=${layout.authGrid.preferredSize.width}",
            layout.authGrid.preferredSize.width <= authPrefBefore,
        )
    }

    private fun layoutAt(layout: PcMainLayout, panel: JPanel, width: Int) {
        SwingUtilities.invokeAndWait {
            layout.applyResponsive(width)
            panel.setSize(width, 860)
            panel.validate()
            layoutTree(panel)
        }
    }

    private fun layoutTree(component: Component) {
        if (component is Container) {
            component.doLayout()
            component.components.forEach { layoutTree(it) }
        }
    }

    private fun assertTwoColumn(layout: PcMainLayout, expected: Boolean) {
        val cards = layout.cardsRow.components
        assertEquals("连接卡与画质卡数量", 2, cards.size)
        if (expected) {
            assertEquals("宽屏应双栏并排", cards[0].y, cards[1].y)
            assertTrue("宽屏两卡应左右排列", cards[1].x > cards[0].x)
        } else {
            assertTrue("窄屏应折成单列", cards[1].y > cards[0].y)
        }
    }

    private fun assertControlsWithinPanel(panel: JPanel, controls: PcMainControls) {
        val keyControls = listOf(
            controls.deviceBox,
            controls.refreshButton,
            controls.pairedBox,
            controls.forgetButton,
            controls.hostField,
            controls.portField,
            controls.codeField,
            controls.nameField,
            controls.presetBox,
            controls.audioBox,
            controls.volumeSlider,
            controls.rateBox,
            controls.channelBox,
            controls.bitRateBox,
            controls.allowControlBox,
            controls.allowTextInputBox,
            controls.allowClipboardSyncBox,
            controls.scanButton,
            controls.wizardButton,
            controls.fileButton,
            controls.startButton,
            controls.stopButton,
        )
        val tolerance = PcTheme.scale(2)
        keyControls.forEach { control ->
            val bounds = boundsIn(control, panel)
            assertTrue(
                "${control.javaClass.simpleName}(${control.name}) 超出窗口：x=${bounds.x} w=${bounds.width} panel=${panel.width}",
                bounds.x >= -tolerance && bounds.width > 0 && bounds.x + bounds.width <= panel.width + tolerance,
            )
        }
    }

    private fun assertFieldLabelsDoNotEatCard(panel: JPanel, controls: PcMainControls) {
        // 修正前标签列会拿 grow 吃掉半张卡，把输入控件推到很远；这里锁住首字段起点。
        val limits = listOf(
            controls.deviceBox to 160,
            controls.pairedBox to 160,
            controls.hostField to 160,
            controls.codeField to 160,
            controls.nameField to 260,
            controls.presetBox to 160,
        )
        limits.forEach { (control, maxLeftDp) ->
            val field = fieldPanel(control)
            val bounds = boundsIn(control, field)
            val limit = PcTheme.scale(maxLeftDp)
            assertTrue(
                "${control.javaClass.simpleName}(${control.name}) 被标签列推得过远：x=${bounds.x} limit=$limit",
                bounds.x <= limit,
            )
        }
    }

    /** 录入框锁定在紧凑上限，窗口拉宽也不会重新变成留白很长的输入框。 */
    private fun assertCompactFieldWidths(panel: JPanel, controls: PcMainControls) {
        val limits = listOf(
            controls.deviceBox to 210,
            controls.pairedBox to 210,
            controls.hostField to 150,
            controls.portField to 76,
            controls.codeField to 82,
            controls.nameField to 140,
            controls.presetBox to 210,
            controls.volumeSlider to 100,
            controls.rateBox to 92,
            controls.channelBox to 78,
            controls.bitRateBox to 94,
        )
        val tolerance = PcTheme.scale(4)
        limits.forEach { (control, maxWidthDp) ->
            val bounds = boundsIn(control, panel)
            val limit = PcTheme.scale(maxWidthDp) + tolerance
            assertTrue(
                "${control.javaClass.simpleName}(${control.name}) 录入框过宽：w=${bounds.width} limit=$limit",
                bounds.width <= limit,
            )
        }
    }

    /** 找到 PcUi.field 生成的外层字段面板（带同级 JLabel 标签的父容器）。 */
    private fun fieldPanel(control: Component): JPanel {
        var parent = control.parent
        while (parent != null) {
            if (parent is JPanel && parent.components.any { it is JLabel }) return parent
            parent = parent.parent
        }
        error("找不到字段面板：${control.javaClass.simpleName}")
    }

    private fun assertAuthNotesFit(layout: PcMainLayout) {
        val notes = ArrayList<JLabel>()
        collectHtmlLabels(layout.authGrid, notes)
        assertTrue("授权卡应包含 HTML 说明文案", notes.isNotEmpty())
        notes.forEach { label ->
            val parent = label.parent as? JPanel ?: error("说明文案缺少父卡片")
            val right = label.x + label.width
            assertTrue(
                "授权说明超出卡片：label right=$right card width=${parent.width}",
                label.x >= 0 && label.width > 0 && right <= parent.width + 1,
            )
        }
    }

    private fun collectHtmlLabels(component: Component, out: MutableList<JLabel>) {
        if (component is JLabel && component.text?.startsWith("<html>") == true) out.add(component)
        if (component is Container) component.components.forEach { collectHtmlLabels(it, out) }
    }

    /** 控件在面板坐标系里的矩形，离屏布局下逐级累加父容器位置。 */
    private fun boundsIn(component: Component, ancestor: Component): Rectangle {
        var x = 0
        var y = 0
        var current: Component? = component
        while (current != null && current !== ancestor) {
            x += current.x
            y += current.y
            current = current.parent
        }
        return Rectangle(x, y, component.width, component.height)
    }
}