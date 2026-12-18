package io.github.wangnan05563.airmirror.p2a

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import androidx.annotation.RequiresApi
import kotlin.math.roundToInt

/**
 * 只挂在 AccessibilityService 上的 P2A overlay 宿主：
 * 使用 TYPE_ACCESSIBILITY_OVERLAY（不申请 SYSTEM_ALERT_WINDOW），一次创建、反复复用；
 * 授权 30 秒倒计时与「拒绝/允许/停止」全部走这里，服务只处理状态机与网络结果。
 *
 * T09022：请求态使用全屏可聚焦窗口；控制态/终态切成紧贴内容的小窗口（不抢焦点、窗外触摸穿透），
 * 默认顶部居中，拖拽只更新本窗口 x/y，位置限制在屏幕内。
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
    private var layoutParams: WindowManager.LayoutParams? = null
    private var destroyed = false
    private var remaining = 0
    private var terminalHide: Runnable? = null
    private var bannerMode = false
    private var bannerDragged = false
    private var bannerWidth = 0
    private var bannerHeight = 0
    private var bannerPosition = P2AControlOverlayPosition(0, 0)
    private var bannerSafeTop = 0
    private var bannerSafeBottom = 0
    private var dragStartX = 0
    private var dragStartY = 0

    private val tick: Runnable = Runnable {
        remaining -= 1
        if (remaining <= 0) {
            remaining = 0
            view?.updateCountdown(0)
            onTimeout?.invoke()
            return@Runnable
        }
        view?.updateCountdown(remaining)
        handler.postDelayed(tick, 1000L)
    }

    fun showRequest(
        from: String,
        seconds: Int = P2AControlOverlayCopy.COUNTDOWN_SECONDS,
        onResult: ((Boolean) -> Unit)? = null,
    ): Boolean {
        if (destroyed) {
            onResult?.invoke(false)
            return false
        }
        // P2A 的 control_request 从 socket 读线程进来，addView 必须回主线程，否则
        // ViewRootImpl 直接抛 CalledFromWrongThreadException（实测 attach failed: RuntimeException）。
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showRequest(from, seconds, onResult) }
            return true
        }
        if (destroyed || !ensureView()) {
            onResult?.invoke(false)
            return false
        }
        switchToRequestWindow()
        terminalHide?.let(handler::removeCallbacks)
        terminalHide = null
        remaining = seconds
        view?.showRequest(from, seconds)
        handler.postDelayed(tick, 1000L)
        onResult?.invoke(true)
        return true
    }

    fun showActive(from: String, onResult: ((Boolean) -> Unit)? = null): Boolean {
        if (destroyed) {
            onResult?.invoke(false)
            return false
        }
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showActive(from, onResult) }
            return true
        }
        stopCountdown()
        terminalHide?.let(handler::removeCallbacks)
        terminalHide = null
        if (destroyed || !ensureView()) {
            onResult?.invoke(false)
            return false
        }
        val wasBanner = bannerMode
        view?.showActive(from)
        switchToBannerWindow(resetPosition = !wasBanner)
        onResult?.invoke(true)
        return true
    }

    fun showTerminal(reason: String, autoHideMs: Long = 2500L) {
        if (destroyed) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { showTerminal(reason, autoHideMs) }
            return
        }
        stopCountdown()
        if (destroyed || !ensureView()) return
        val wasBanner = bannerMode
        view?.showTerminal(reason)
        switchToBannerWindow(resetPosition = !wasBanner || !bannerDragged)
        terminalHide?.let(handler::removeCallbacks)
        val hide = Runnable { view?.hideAll() }
        terminalHide = hide
        handler.postDelayed(hide, autoHideMs)
    }

    fun hide() {
        if (destroyed) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { hide() }
            return
        }
        stopCountdown()
        terminalHide?.let(handler::removeCallbacks)
        terminalHide = null
        view?.hideAll()
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        handler.removeCallbacksAndMessages(null)
        stopCountdown()
        view?.let { runCatching { windowManager.removeView(it) } }
        view = null
        layoutParams = null
        bannerMode = false
        onAllow = null
        onDeny = null
        onTimeout = null
        onStop = null
    }

    /** 旋转/字体或安全区变化后重算小窗尺寸并重新夹紧，避免沿用旧方向缓存把提示框留在屏外。 */
    fun onConfigurationChanged() {
        if (destroyed || !bannerMode || view == null) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { onConfigurationChanged() }
            return
        }
        switchToBannerWindow(resetPosition = !bannerDragged)
    }

    private fun stopCountdown() {
        handler.removeCallbacks(tick)
        remaining = 0
    }

    private fun ensureView(): Boolean {
        if (destroyed) return false
        view?.let { return true }
        val next = P2AControlOverlayView(service).apply {
            onAllow = { this@P2AControlOverlayController.onAllow?.invoke() }
            onDeny = { this@P2AControlOverlayController.onDeny?.invoke() }
            onStop = { this@P2AControlOverlayController.onStop?.invoke() }
            onBannerDragStart = {
                if (bannerMode) {
                    dragStartX = bannerPosition.x
                    dragStartY = bannerPosition.y
                }
            }
            onBannerDrag = { dx, dy ->
                if (bannerMode) moveBanner(dragStartX + dx, dragStartY + dy)
            }
        }
        val params = requestWindowParams()
        return try {
            windowManager.addView(next, params)
            view = next
            layoutParams = params
            bannerMode = false
            true
        } catch (error: Throwable) {
            Log.w(TAG, "p2a overlay attach failed: ${error.javaClass.simpleName}: ${error.message}")
            false
        }
    }

    /** 授权弹窗使用全屏聚焦，才能展示完整范围与「拒绝/允许」并让 D-pad/TalkBack 落入。 */
    private fun switchToRequestWindow() {
        bannerMode = false
        val current = view ?: return
        val params = layoutParams ?: return
        params.width = WindowManager.LayoutParams.MATCH_PARENT
        params.height = WindowManager.LayoutParams.MATCH_PARENT
        params.flags = baseFlags()
        params.gravity = Gravity.TOP or Gravity.START
        params.x = 0
        params.y = 0
        applyCutoutMode(params)
        runCatching { windowManager.updateViewLayout(current, params) }
            .onFailure {
                Log.w(TAG, "p2a overlay request relayout failed: ${it.javaClass.simpleName}")
            }
    }

    /**
     * 控制块/终态切成 wrap-content 小窗：
     * - FLAG_NOT_FOCUSABLE + 窗口只覆盖提示框本身，返回键与窗外触摸穿透到底层应用；
     * - 首次进入控制态重置为顶部居中，用户拖拽后跨同一控制会话保留位置；
     * - 宽度按屏幕宽度减去左右安全边距测量，绝不把提示框裁出屏幕。
     */
    private fun switchToBannerWindow(resetPosition: Boolean) {
        val current = view ?: return
        val params = layoutParams ?: return
        val metrics = service.resources.displayMetrics
        val screenWidth = metrics.widthPixels.coerceAtLeast(1)
        val screenHeight = metrics.heightPixels.coerceAtLeast(1)
        val sideMarginPx = (P2AControlOverlayGeometry.DEFAULT_SIDE_MARGIN_DP * metrics.density).roundToInt()
        val insets = systemBarSafeInsets()
        bannerSafeTop = insets.first
        bannerSafeBottom = insets.second
        val defaultTopMarginPx = (P2AControlOverlayGeometry.DEFAULT_TOP_MARGIN_DP * metrics.density).roundToInt()
        val topMarginPx = maxOf(defaultTopMarginPx, bannerSafeTop)
        Log.i(TAG, "banner safe insets top=$bannerSafeTop bottom=$bannerSafeBottom screen=${screenWidth}x${screenHeight}")
        val maxBannerWidth = (screenWidth - sideMarginPx * 2).coerceAtLeast(1)
        current.measure(
            View.MeasureSpec.makeMeasureSpec(maxBannerWidth, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(screenHeight, View.MeasureSpec.AT_MOST),
        )
        bannerWidth = current.measuredWidth.coerceIn(1, maxBannerWidth)
        bannerHeight = current.measuredHeight.coerceIn(1, screenHeight)
        bannerPosition = if (resetPosition) {
            bannerDragged = false
            P2AControlOverlayGeometry.defaultPosition(
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                bannerWidth = bannerWidth,
                bannerHeight = bannerHeight,
                sideMarginPx = sideMarginPx,
                topMarginPx = topMarginPx,
            )
        } else {
            P2AControlOverlayGeometry.clamp(
                raw = P2AControlOverlayPosition(bannerPosition.x, bannerPosition.y),
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                bannerWidth = bannerWidth,
                bannerHeight = bannerHeight,
                safeTopPx = bannerSafeTop,
                safeBottomPx = bannerSafeBottom,
            )
        }
        params.width = bannerWidth
        params.height = bannerHeight
        params.flags = baseFlags() or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        params.gravity = Gravity.TOP or Gravity.START
        params.x = bannerPosition.x
        params.y = bannerPosition.y
        applyCutoutMode(params)
        bannerMode = true
        runCatching { windowManager.updateViewLayout(current, params) }
            .onFailure {
                Log.w(TAG, "p2a overlay banner relayout failed: ${it.javaClass.simpleName}")
            }
    }

    private fun moveBanner(rawX: Int, rawY: Int) {
        val current = view ?: return
        val params = layoutParams ?: return
        if (!bannerMode) return
        val metrics = service.resources.displayMetrics
        val next = P2AControlOverlayGeometry.clamp(
            raw = P2AControlOverlayPosition(rawX, rawY),
            screenWidth = metrics.widthPixels.coerceAtLeast(1),
            screenHeight = metrics.heightPixels.coerceAtLeast(1),
            bannerWidth = bannerWidth,
            bannerHeight = bannerHeight,
            safeTopPx = bannerSafeTop,
            safeBottomPx = bannerSafeBottom,
        )
        if (next == bannerPosition) return
        bannerDragged = true
        bannerPosition = next
        params.x = next.x
        params.y = next.y
        runCatching { windowManager.updateViewLayout(current, params) }
            .onFailure {
                Log.w(TAG, "p2a overlay drag relayout failed: ${it.javaClass.simpleName}")
            }
    }

    private fun requestWindowParams(): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            baseFlags(),
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            applyCutoutMode(this)
        }

    private fun baseFlags(): Int =
        WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS

    private fun applyCutoutMode(params: WindowManager.LayoutParams) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            params.layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
    }

    /**
     * 真机实测（Galaxy S21 / Android 15）：默认 y=0 与状态栏同带，拖拽会被系统通知栏手势抢占；
     * 拖到右下角又会压住三键导航栏。因此控制态默认与拖拽边界均避让系统栏/挖孔安全区。
     */
    private fun systemBarSafeInsets(): Pair<Int, Int> {
        val resources = service.resources
        val density = resources.displayMetrics.density
        val fallbackTop = dimensionPx(resources, "status_bar_height", (24 * density).roundToInt())
        val fallbackBottom = dimensionPx(resources, "navigation_bar_height", (48 * density).roundToInt())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val windowInsets = runCatching {
                windowManager.currentWindowMetrics.windowInsets
            }.getOrNull()
            if (windowInsets != null) {
                val systemBars = windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.statusBars() or WindowInsets.Type.displayCutout()
                )
                val navigationBars = windowInsets.getInsetsIgnoringVisibility(
                    WindowInsets.Type.navigationBars()
                )
                val top = if (systemBars.top > 0) systemBars.top else fallbackTop
                val bottom = if (navigationBars.bottom > 0) navigationBars.bottom else fallbackBottom
                return top to bottom
            }
        }
        return fallbackTop to fallbackBottom
    }

    private fun dimensionPx(
        resources: android.content.res.Resources,
        name: String,
        fallbackPx: Int,
    ): Int {
        val id = resources.getIdentifier(name, "dimen", "android")
        return if (id > 0) resources.getDimensionPixelSize(id) else fallbackPx
    }

    companion object {
        private const val TAG = "AirMirrorP2AOverlay"
    }
}