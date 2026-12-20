package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * CrossDesk 风格交互的截图验证：用 Robolectric 原生图形真实绘制浮层、快捷面板与首页最近连接。
 * 产物写到模块 build 目录，验证通过后复制到 docs/assets/crossdesk-style-20261221/。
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
        captureOverlay("a2p-mouse-bar.png", SYSTEM_OVERLAY_ONLY)
        captureOverlay("a2p-shortcut-panel.png", SYSTEM_SHORTCUT_PANEL)
        listOf("a2p-mouse-bar.png", "a2p-shortcut-panel.png").forEach {
            val file = File(outDir, it)
            assertTrue("missing capture: $it", file.isFile && file.length() > 0)
        }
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

    private fun captureOverlay(name: String, mode: Int) {
        val context: Context = ApplicationProvider.getApplicationContext()
        val black = Color.BLACK
        val host = FrameLayout(context).apply {
            setBackgroundColor(black)
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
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
        host.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
        )
        host.layout(0, 0, width, height)
        when (mode) {
            SYSTEM_OVERLAY_ONLY -> Unit
            SYSTEM_SHORTCUT_PANEL -> {
                overlay.setShortcutPanelOpen(true)
                overlay.selectShortcutTab(ShortcutTab.SYSTEM)
                host.measure(
                    View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY),
                )
                host.layout(0, 0, width, height)
            }
        }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        host.draw(Canvas(bitmap))
        save(name, bitmap)
    }

    private fun save(name: String, bitmap: Bitmap) {
        FileOutputStream(File(outDir, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        println("CAPTURED $name ${bitmap.width}x${bitmap.height} bytes=${File(outDir, name).length()}")
    }

    private companion object {
        const val SYSTEM_OVERLAY_ONLY = 0
        const val SYSTEM_SHORTCUT_PANEL = 1
    }
}