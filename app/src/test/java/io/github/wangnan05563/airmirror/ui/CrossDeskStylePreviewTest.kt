package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import io.github.wangnan05563.airmirror.pairing.DeviceStore
import io.github.wangnan05563.airmirror.pairing.DeviceStoreVaultSeam
import io.github.wangnan05563.airmirror.pairing.PinVault
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import java.time.Duration
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * CrossDesk 风格交互的截图验证：用 Robolectric 原生图形真实绘制浮层、快捷面板与首页最近连接。
 * 2026-12-21 第二轮优化：验证右上角 Logo 入口、收起/展开状态、底栏单排紧收、无图标鼠标条与按压态。
 * 产物写到模块 build 目录，验证通过后复制到 docs/assets/crossdesk-ui-refine-20261221/。
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-420dpi")
class CrossDeskStylePreviewTest {

    private val outDir = File("build/crossdesk-style")
    private val width = 1080
    private val height = 2400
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

    @Test
    fun `capture a2p mouse bar and shortcut panel`() {
        outDir.mkdirs()
        val context: Context = ApplicationProvider.getApplicationContext()
        val host = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val overlay = ControlOverlayView(context).apply {
            render(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
            setContentToolsAvailable(true, true, true)
            hintCardView.visibility = View.GONE
        }
        host.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        layoutHost(host)

        // 1) ACTIVE 默认态：右上角只有 Logo 圆钮，底部工具栏 + 鼠标条同一排，快捷面板收起。
        val collapsed = draw(host)
        save("a2p-active-collapsed.png", collapsed)
        saveCrop("a2p-mouse-bar-closeup.png", collapsed, host, overlay.mouseBarView, scale = 2.4f)
        saveCropUnion(
            "a2p-bottom-row-closeup.png",
            collapsed,
            host,
            listOf(overlay.bottomToolbar, overlay.mouseBarView),
            scale = 1.8f,
        )

        // 2) 点击 Logo 展开快捷面板：独立右上角，状态与停止按钮在面板内，底栏与鼠标条保持可见。
        overlay.setShortcutPanelOpen(true)
        overlay.selectShortcutTab(ShortcutTab.SYSTEM)
        layoutHost(host)
        save("a2p-shortcut-panel.png", draw(host))

        // 3) 快捷面板按键按下态：卡片缩到 93% + 高亮按压底色（手机键盘按键同等反馈）。
        overlay.selectShortcutTab(ShortcutTab.COMMON)
        layoutHost(host)
        val pressedTile = overlay.shortcutPanelView.tileViews().first()
        pressedTile.isPressed = true
        pressedTile.scaleX = 0.93f
        pressedTile.scaleY = 0.93f
        save("a2p-shortcut-panel-pressed.png", draw(host))

        listOf(
            "a2p-active-collapsed.png",
            "a2p-shortcut-panel.png",
            "a2p-shortcut-panel-pressed.png",
            "a2p-mouse-bar-closeup.png",
            "a2p-bottom-row-closeup.png",
        ).forEach {
            val file = File(outDir, it)
            assertTrue("missing capture: $it", file.isFile && file.length() > 0)
        }
    }

    @Test
    fun `capture a2p dragged layout`() {
        outDir.mkdirs()
        val context: Context = ApplicationProvider.getApplicationContext()
        val host = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val overlay = ControlOverlayView(context).apply {
            render(ControlUiState(ControlUiPhase.ACTIVE, "书房台式机"))
            setContentToolsAvailable(true, true, true)
            hintCardView.visibility = View.GONE
        }
        host.addView(overlay, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT,
        ))
        layoutHost(host)

        // 工具栏拖到左侧偏上，鼠标条长按后拖到右侧偏上，右上角 Logo 拖到左上附近。
        val bar = overlay.bottomToolbar
        drag(
            overlay,
            (bar.left + bar.right) / 2f,
            (bar.top + bar.bottom) / 2f,
            (bar.left + bar.right) / 2f - Theme.dp(context, 70),
            (bar.top + bar.bottom) / 2f - Theme.dp(context, 90),
        )
        measureHost(host)

        val mouse = overlay.mouseBarView
        val mouseX = (mouse.left + mouse.right) / 2f
        val mouseY = (mouse.top + mouse.bottom) / 2f
        val downTime = SystemClock.uptimeMillis()
        overlay.dispatchTouchEvent(
            MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, mouseX, mouseY, 0),
        )
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(380))
        overlay.dispatchTouchEvent(
            MotionEvent.obtain(
                downTime,
                downTime + 400,
                MotionEvent.ACTION_MOVE,
                mouseX + Theme.dp(context, 24),
                mouseY - Theme.dp(context, 60),
                0,
            ),
        )
        overlay.dispatchTouchEvent(
            MotionEvent.obtain(
                downTime,
                downTime + 420,
                MotionEvent.ACTION_UP,
                mouseX + Theme.dp(context, 24),
                mouseY - Theme.dp(context, 60),
                0,
            ),
        )
        measureHost(host)

        val logo = overlay.shortcutAction
        drag(
            overlay,
            (logo.left + logo.right) / 2f,
            (logo.top + logo.bottom) / 2f,
            (logo.left + logo.right) / 2f - Theme.dp(context, 120),
            (logo.top + logo.bottom) / 2f + Theme.dp(context, 40),
        )
        measureHost(host)
        save("a2p-dragged-layout.png", draw(host))
        val file = File(outDir, "a2p-dragged-layout.png")
        assertTrue("missing capture: a2p-dragged-layout.png", file.isFile && file.length() > 0)
    }

    private fun drag(overlay: ControlOverlayView, fromX: Float, fromY: Float, toX: Float, toY: Float) {
        val downTime = SystemClock.uptimeMillis()
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, fromX, fromY, 0))
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 30, MotionEvent.ACTION_MOVE, toX, toY, 0))
        overlay.dispatchTouchEvent(MotionEvent.obtain(downTime, downTime + 60, MotionEvent.ACTION_UP, toX, toY, 0))
    }

    private fun measureHost(host: FrameLayout) {
        host.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, width, height)
    }

    @Test
    fun `capture home recent connections`() {
        outDir.mkdirs()
        val context: Context = ApplicationProvider.getApplicationContext()
        val now = System.currentTimeMillis()
        val store = DeviceStore(context)
        store.recordConnectionHistory("fp-g10", "DESKTOP-G10O4NL", "192.168.1.30", 47820, now - 2 * 60 * 60_000)
        store.recordConnectionHistory("fp-n204", "书房台式机", "192.168.1.31", 47820, now - 5 * 60_000)
        store.recordConnectionHistory("fp-box", "客厅极光盒子", "192.168.1.32", 47820, now - 26 * 60 * 60_000)

        val activity = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        activity.onRecentDeviceFound("fp-n204")
        activity.settleRecentStatuses()
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, width, height)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        decor.draw(Canvas(bitmap))
        save("home-recent-connections.png", bitmap)
    }

    private fun layoutHost(host: FrameLayout) {
        host.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, width, height)
    }

    private fun draw(host: FrameLayout): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(bitmap))
        return bitmap
    }

    private fun saveCrop(name: String, source: Bitmap, host: View, view: View, scale: Float) {
        saveCropBounds(name, source, locate(view, host), scale)
    }

    private fun saveCropUnion(name: String, source: Bitmap, host: View, views: List<View>, scale: Float) {
        val bounds = Rect()
        views.forEach { view ->
            val located = locate(view, host)
            if (bounds.isEmpty) bounds.set(located) else bounds.union(located)
        }
        saveCropBounds(name, source, bounds, scale)
    }

    private fun saveCropBounds(name: String, source: Bitmap, bounds: Rect, scale: Float) {
        val pad = 10
        val left = (bounds.left - pad).coerceAtLeast(0)
        val top = (bounds.top - pad).coerceAtLeast(0)
        val right = (bounds.right + pad).coerceAtMost(source.width)
        val bottom = (bounds.bottom + pad).coerceAtMost(source.height)
        val crop = Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        val scaled = Bitmap.createScaledBitmap(
            crop,
            (crop.width * scale).toInt(),
            (crop.height * scale).toInt(),
            true,
        )
        save(name, scaled)
    }

    private fun locate(view: View, host: View): Rect {
        var left = 0
        var top = 0
        var current: View? = view
        while (current != null && current !== host) {
            left += current.left
            top += current.top
            current = current.parent as? View
        }
        return Rect(left, top, left + view.width, top + view.height)
    }

    private fun save(name: String, bitmap: Bitmap) {
        FileOutputStream(File(outDir, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("CAPTURED $name ${bitmap.width}x${bitmap.height} bytes=${File(outDir, name).length()}")
    }
}