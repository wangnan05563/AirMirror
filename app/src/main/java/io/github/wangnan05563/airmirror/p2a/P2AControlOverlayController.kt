package io.github.wangnan05563.airmirror.p2a

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import androidx.annotation.RequiresApi

/**
 * 只挂在 AccessibilityService 上的 P2A overlay 宿主：
 * 使用 TYPE_ACCESSIBILITY_OVERLAY（不申请 SYSTEM_ALERT_WINDOW），一次创建、反复复用；
 * 授权 30 秒倒计时与「拒绝/允许/停止」全部走这里，服务只处理状态机与网络结果。
 */
@RequiresApi(Build.VERSION_CODES.LOLLIPOP_MR1)
class P2AControlOverlayController(private val service: AccessibilityService) {

    var onAllow: (() -> Unit)? = null
    var onDeny: (() -> Unit)? = null
    var onTimeout: (() -> Unit)? = null
    var onStop: (() -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val windowManager = service.getSystemService(WindowManager::class.java)
    private var view: P2AControlOverlayView? = null
    private var remaining = 0
    private var terminalHide: Runnable? = null

    private val tick = object : Runnable {
        override fun run() {
            remaining -= 1
            if (remaining <= 0) {
                remaining = 0
                view?.updateCountdown(0)
                onTimeout?.invoke()
                return
            }
            view?.updateCountdown(remaining)
            handler.postDelayed(this, 1000L)
        }
    }

    fun showRequest(from: String, seconds: Int = P2AControlOverlayCopy.COUNTDOWN_SECONDS): Boolean {
        // P2A 的 control_request 从 socket 读线程进来，addView 必须回主线程，否则
        // ViewRootImpl 直接抛 CalledFromWrongThreadException（实测 attach failed: RuntimeException）。
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showRequest(from, seconds) }
            return true
        }
        if (!ensureView()) return false
        terminalHide?.let(handler::removeCallbacks)
        remaining = seconds
        view?.showRequest(from, seconds)
        handler.postDelayed(tick, 1000L)
        return true
    }

    fun showActive(from: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showActive(from) }
            return
        }
        stopCountdown()
        if (!ensureView()) return
        view?.showActive(from)
    }

    fun showTerminal(reason: String, autoHideMs: Long = 2500L) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showTerminal(reason, autoHideMs) }
            return
        }
        stopCountdown()
        if (!ensureView()) return
        view?.showTerminal(reason)
        val hide = Runnable { view?.hideAll() }
        terminalHide = hide
        handler.postDelayed(hide, autoHideMs)
    }

    fun hide() {
        stopCountdown()
        terminalHide?.let(handler::removeCallbacks)
        terminalHide = null
        view?.hideAll()
    }

    fun destroy() {
        hide()
        view?.let { runCatching { windowManager.removeView(it) } }
        view = null
    }

    private fun stopCountdown() {
        handler.removeCallbacks(tick)
        remaining = 0
    }

    private fun ensureView(): Boolean {
        view?.let { return true }
        val next = P2AControlOverlayView(service).apply {
            onAllow = { this@P2AControlOverlayController.onAllow?.invoke() }
            onDeny = { this@P2AControlOverlayController.onDeny?.invoke() }
            onStop = { this@P2AControlOverlayController.onStop?.invoke() }
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        return try {
            windowManager.addView(next, params)
            view = next
            true
        } catch (error: Throwable) {
            Log.w(TAG, "p2a overlay attach failed: ${error.javaClass.simpleName}: ${error.message}")
            false
        }
    }

    companion object {
        private const val TAG = "AirMirrorP2AOverlay"
    }
}
