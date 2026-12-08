package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** T08614：半透明指针的显隐、按键反馈与绘制路径不崩。 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w360dp-h640dp-xhdpi")
class VirtualMouseCursorUiTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun layout(view: View): View {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(1280, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 720, 1280)
        return view
    }

    @Test
    fun `cursor becomes visible on surface and hides again`() {
        val view = VirtualMouseCursorView(context)
        layout(view)
        view.setSurface(0, 0, 720, 1280)
        view.showAt(0.5f, 0.5f)
        assertEquals(View.VISIBLE, view.visibility)

        val bitmap = Bitmap.createBitmap(720, 1280, Bitmap.Config.ARGB_8888)
        view.setPressed(ControlGestureRecognizer.Button.RIGHT)
        view.draw(Canvas(bitmap))
        view.flashLeft()
        view.draw(Canvas(bitmap))

        view.hide()
        assertEquals(View.GONE, view.visibility)
    }
}
