package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.view.View
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import io.github.wangnan05563.airmirror.pairing.DeviceStore
import io.github.wangnan05563.airmirror.pairing.DeviceStoreVaultSeam
import io.github.wangnan05563.airmirror.pairing.PinVault
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class CrossDeskInteractionTest {

    private val fixedKey: SecretKey by lazy {
        KeyGenerator.getInstance("AES").apply { init(128) }.generateKey()
    }

    @Before
    fun installVault() {
        DeviceStoreVaultSeam.override = { PinVault { fixedKey } }
    }

    @After
    fun restoreVault() {
        DeviceStoreVaultSeam.override = null
    }

    private fun overlay(): ControlOverlayView {
        val context: Context = ApplicationProvider.getApplicationContext()
        return ControlOverlayView(context).apply {
            render(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
            hintCardView.visibility = View.GONE
            measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            )
            layout(0, 0, 1080, 1920)
        }
    }

    @Test
    fun `shortcut catalog only contains protocol whitelisted combos`() {
        assertTrue(ShortcutCatalog.isSupported())
        assertEquals(4, ShortcutTab.entries.size)
        for (tab in ShortcutTab.entries) {
            val items = ShortcutCatalog.items(tab)
            assertEquals("每个分组 3x2 六项", 6, items.size)
            items.forEach {
                assertTrue("${it.combo} 不在协议白名单", it.combo in ControlPacketCodec.KEY_SHORTCUTS)
            }
        }
        assertEquals("切换窗口", ShortcutCatalog.titleOf("alt+tab"))
    }

    @Test
    fun `mouse bar stays visible while quick panel opens independently and hides with toolbar`() {
        val overlay = overlay()
        assertEquals(View.VISIBLE, overlay.mouseBarView.visibility)
        assertEquals(View.VISIBLE, overlay.shortcutAction.visibility)
        assertTrue("左键应铺满背景且无图标", overlay.mouseBarView.leftButtonFillIsOpaqueBlock)
        assertTrue("右键应铺满背景且无图标", overlay.mouseBarView.rightButton.compoundDrawables.all { it == null })
        assertTrue("滚轮应自绘五条横线", overlay.mouseBarView.wheelButtonView.compoundDrawables.all { it == null })
        assertEquals("ACTIVE 默认收起快捷面板", View.GONE, overlay.shortcutPanelView.visibility)

        overlay.shortcutAction.performClick()
        assertTrue(overlay.isShortcutPanelOpen)
        assertTrue(overlay.shortcutAction.isPanelOpen)
        assertEquals(View.VISIBLE, overlay.shortcutPanelView.visibility)
        assertEquals("面板独立于底栏，打开时鼠标条仍可见", View.VISIBLE, overlay.mouseBarView.visibility)
        assertEquals(View.VISIBLE, overlay.bottomRowView.visibility)

        overlay.shortcutPanelView.closeAction.performClick()
        assertFalse(overlay.isShortcutPanelOpen)
        assertEquals(View.GONE, overlay.shortcutPanelView.visibility)
        assertEquals(View.VISIBLE, overlay.mouseBarView.visibility)

        overlay.shortcutAction.performClick()
        overlay.exitAction.performClick()
        assertEquals(View.GONE, overlay.mouseBarView.visibility)
        assertEquals(View.GONE, overlay.shortcutPanelView.visibility)
        assertEquals(View.GONE, overlay.shortcutAction.visibility)
    }

    @Test
    fun `shortcut panel switches tabs and emits selected combo`() {
        val overlay = overlay()
        var sent = ""
        overlay.onShortcut = { sent = it }
        overlay.shortcutAction.performClick()
        assertEquals(ShortcutTab.COMMON, overlay.shortcutPanelView.selectedTab)
        val copy = overlay.shortcutPanelView.tileViews().first { it.contentDescription.toString().contains("Ctrl+C") }
        copy.performClick()
        assertEquals("ctrl+c", sent)

        overlay.selectShortcutTab(ShortcutTab.SYSTEM)
        assertEquals(ShortcutTab.SYSTEM, overlay.shortcutPanelView.selectedTab)
        val desktop = overlay.shortcutPanelView.tileViews().first { it.contentDescription.toString().contains("Win+D") }
        desktop.performClick()
        assertEquals("win+d", sent)

        overlay.setContentToolsAvailable(true, true, true)
        assertEquals(View.VISIBLE, overlay.shortcutPanelView.textActionView.visibility)
        assertEquals(View.VISIBLE, overlay.shortcutPanelView.clipboardActionView.visibility)
        overlay.setContentToolsAvailable(true, false, false)
        assertEquals(View.GONE, overlay.shortcutPanelView.textActionView.visibility)
        assertEquals(View.GONE, overlay.shortcutPanelView.clipboardActionView.visibility)
    }

    @Test
    fun `mouse bar buttons call down and up or wheel callbacks`() {
        val overlay = overlay()
        val events = mutableListOf<String>()
        overlay.onMouseButtonDown = { events += "down:${it.name}" }
        overlay.onMouseButtonUp = { button, cancelled -> events += "up:${button.name}:$cancelled" }
        overlay.onMouseWheel = { events += "wheel:$it" }

        overlay.mouseBarView.leftButton.performClick()
        overlay.mouseBarView.rightButton.performClick()
        overlay.mouseBarView.wheelButtonView.performClick()
        assertEquals(
            listOf("down:LEFT", "up:LEFT:false", "down:RIGHT", "up:RIGHT:false", "wheel:1"),
            events,
        )
    }

    @Test
    fun `virtual mouse explicit buttons drag and wheel map to existing protocol gestures`() {
        val mouse = VirtualMouseController()
        mouse.setEnabled(true, 0)
        val leftDown = mouse.beginButton(ControlGestureRecognizer.Button.LEFT, 10).single()
        assertEquals(ControlGestureRecognizer.Kind.TAP, leftDown.kind)
        assertEquals(ControlGestureRecognizer.Action.DOWN, leftDown.action)
        assertEquals(0.5f, leftDown.x!!, 0.001f)

        val leftMove = mouse.moveButton(ControlGestureRecognizer.Button.LEFT, 10f, 0f, 100, 100, 20).single()
        assertEquals(ControlGestureRecognizer.Kind.TAP, leftMove.kind)
        assertEquals(ControlGestureRecognizer.Action.MOVE, leftMove.action)
        assertEquals(0.6f, leftMove.x!!, 0.001f)
        assertEquals(ControlGestureRecognizer.Button.LEFT, leftMove.button)

        val leftUp = mouse.endButton(ControlGestureRecognizer.Button.LEFT, 30, cancelled = false).single()
        assertEquals(ControlGestureRecognizer.Action.UP, leftUp.action)

        mouse.beginButton(ControlGestureRecognizer.Button.RIGHT, 40)
        val rightMove = mouse.moveButton(ControlGestureRecognizer.Button.RIGHT, 0f, -10f, 100, 100, 50).single()
        assertEquals(ControlGestureRecognizer.Kind.LONG, rightMove.kind)
        assertEquals(ControlGestureRecognizer.Action.MOVE, rightMove.action)
        assertEquals(0.4f, rightMove.y!!, 0.001f)
        val cancel = mouse.setEnabled(false, 60).single()
        assertEquals(ControlGestureRecognizer.Kind.LONG, cancel.kind)
        assertEquals(ControlGestureRecognizer.Action.CANCEL, cancel.action)
        assertEquals(ControlGestureRecognizer.Button.RIGHT, cancel.button)

        mouse.setEnabled(true, 70)
        assertEquals(3, mouse.wheel(3, 80).single().dy)
        assertEquals(10, mouse.wheel(20, 90).single().dy)
        assertEquals(-10, mouse.wheel(-20, 100).single().dy)
    }

    @Test
    fun `recent history persists and home one tap routes to sender`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val store = DeviceStore(context)
        val now = System.currentTimeMillis()
        store.recordConnectionHistory("fp-living", "客厅电视", "192.168.1.20", 47820, now - 60_000)
        store.recordConnectionHistory("fp-office", "书房电脑", "192.168.1.21", 47821, now)
        val loaded = DeviceStore(context).connectionHistory().all().sortedByDescending { it.lastConnectedAt }
        assertEquals(listOf("fp-office", "fp-living"), loaded.map { it.fingerprint })

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2400, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 1080, 2400)
        val card = decor.findViewWithTag<View>("recent-connect-fp-office")
        assertNotNull("首页没有渲染最近连接卡片", card)
        val officeBadge = decor.findViewWithTag<TextView>("recent-status-fp-office")
        val livingBadge = decor.findViewWithTag<TextView>("recent-status-fp-living")
        assertNotNull("最近连接卡片缺在线状态角标", officeBadge)
        assertEquals("检测中…", officeBadge.text.toString())
        assertEquals("检测中…", livingBadge.text.toString())

        activity.onRecentDeviceFound("fp-office")
        assertEquals("在线", officeBadge.text.toString())
        assertTrue(card!!.contentDescription.toString().contains("在线"))
        activity.settleRecentStatuses()
        assertEquals("书房电脑迟到命中后要保持在线", "在线", officeBadge.text.toString())
        assertEquals("未命中的历史设备应收口为离线", "离线", livingBadge.text.toString())
        activity.onRecentDeviceLost("fp-office")
        assertEquals("离线", officeBadge.text.toString())

        card.performClick()
        val started = Shadows.shadowOf(activity).nextStartedActivity
        assertEquals(SenderActivity::class.java.name, started.component?.className)
        assertEquals("fp-office", started.getStringExtra(SenderActivity.EXTRA_CONNECT_FINGERPRINT))
        controller.pause().stop().destroy()
    }
}