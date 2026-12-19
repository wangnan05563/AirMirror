package io.github.wangnan05563.airmirror.ui

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.hardware.Camera
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.wangnan05563.airmirror.R
import io.github.wangnan05563.airmirror.pairing.PairingLink
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * T09180 实时扫码页：进入即开相机预览，连续自动对焦并逐帧解析二维码，
 * 像微信扫码一样把电视上的投屏码放进取景框即可识别，无需按快门后再确认。
 *
 * 仅申请 CAMERA 权限；拒绝/无相机/打开失败时通过 [EXTRA_SCAN_ERROR] 回传原因，
 * 由 SenderActivity 自动切回投屏码输入，不把用户锁死在扫码页。
 */
class QrScanActivity : Activity(), SurfaceHolder.Callback {

    private lateinit var surfaceView: SurfaceView
    private lateinit var overlay: ScanOverlayView
    private lateinit var hintText: TextView
    private lateinit var mainHandler: Handler
    private val decodeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "airmirror-qr-decode").apply { isDaemon = true }
    }
    private val decoding = AtomicBoolean(false)

    private var camera: Camera? = null
    private var cameraId = -1
    private var previewWidth = 0
    private var previewHeight = 0
    private var autoFocusFallback: Runnable? = null
    private var permissionGranted = false
    private var surfaceReady = false
    private var resumed = false
    private var finishedWithResult = false
    private var lastDecodeAt = 0L
    private var lastInvalidHintAt = 0L
    private var hintToken = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SecureWindow.protect(this)
        mainHandler = Handler(Looper.getMainLooper())
        if (!QrDecoder.hasCamera(this)) {
            finishWithError(getString(R.string.qr_scan_no_camera))
            return
        }
        buildContent()
        permissionGranted = hasCameraPermission()
        if (!permissionGranted) requestCameraPermission()
    }

    private fun buildContent() {
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        surfaceView = SurfaceView(this).apply {
            holder.addCallback(this@QrScanActivity)
        }
        root.addView(
            surfaceView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )

        overlay = ScanOverlayView(this)
        root.addView(
            overlay,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT),
        )

        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(20), dp(12), dp(12), dp(12))
        }
        val title = TextView(this).apply {
            text = getString(R.string.qr_scan_title)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val cancel = TextView(this).apply {
            text = getString(R.string.qr_scan_cancel)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(64)
            setPadding(dp(16), dp(10), dp(16), dp(10))
            isFocusable = true
            A11y.describe(this, getString(R.string.qr_scan_cancel))
            setOnClickListener { finish() }
        }
        topBar.addView(title)
        topBar.addView(cancel)
        root.addView(
            topBar,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP),
        )

        hintText = TextView(this).apply {
            text = getString(R.string.qr_scan_hint)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        root.addView(
            hintText,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER_HORIZONTAL or Gravity.BOTTOM).apply {
                bottomMargin = dp(72)
            },
        )
        SystemBars.inset(root)
        setContentView(root)
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun hasCameraPermission(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    private fun requestCameraPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_CAMERA)
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray,
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_CAMERA) return
        permissionGranted = grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED
        if (permissionGranted) {
            if (resumed && surfaceReady) openCamera()
        } else {
            finishWithError(getString(R.string.qr_scan_no_permission))
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        if (permissionGranted && surfaceReady) openCamera()
    }

    override fun onPause() {
        resumed = false
        releaseCamera()
        super.onPause()
    }

    override fun onDestroy() {
        mainHandler.removeCallbacksAndMessages(null)
        releaseCamera()
        decodeExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        surfaceReady = true
        if (resumed && permissionGranted) openCamera()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        surfaceReady = false
        releaseCamera()
    }

    private fun openCamera() {
        if (camera != null || finishedWithResult) return
        if (!hasCameraPermission()) return
        val selected = selectCameraId()
        if (selected < 0) {
            finishWithError(getString(R.string.qr_scan_no_camera))
            return
        }
        cameraId = selected
        val opened = runCatching { Camera.open(selected) }.getOrNull()
        if (opened == null) {
            finishWithError(getString(R.string.qr_scan_open_failed))
            return
        }
        try {
            val params = opened.parameters
            val size = pickPreviewSize(params.supportedPreviewSizes.orEmpty())
            if (size != null) {
                previewWidth = size.width
                previewHeight = size.height
                params.setPreviewSize(size.width, size.height)
            }
            configureFocus(params)
            opened.parameters = params
            opened.setDisplayOrientation(displayOrientation(selected))
            opened.setPreviewDisplay(surfaceView.holder)
            opened.setPreviewCallback { data, _ ->
                if (!finishedWithResult && previewWidth > 0 && previewHeight > 0) {
                    onPreviewFrame(data, previewWidth, previewHeight)
                }
            }
            opened.startPreview()
            camera = opened
            scheduleFallbackAutoFocus(opened, params.focusMode)
        } catch (e: Exception) {
            runCatching { opened.release() }
            finishWithError(getString(R.string.qr_scan_open_failed))
        }
    }

    private fun selectCameraId(): Int {
        val count = runCatching { Camera.getNumberOfCameras() }.getOrDefault(0)
        var fallback = -1
        for (index in 0 until count) {
            val info = Camera.CameraInfo()
            if (runCatching { Camera.getCameraInfo(index, info) }.isFailure) continue
            if (info.facing == Camera.CameraInfo.CAMERA_FACING_BACK) return index
            if (fallback < 0) fallback = index
        }
        return fallback
    }

    private fun pickPreviewSize(sizes: List<Camera.Size>): Camera.Size? {
        if (sizes.isEmpty()) return null
        val targetArea = 1280 * 720
        val candidates = sizes.filter { it.width >= 640 && it.height >= 480 }
        return (candidates.ifEmpty { sizes }).minByOrNull { size ->
            val area = size.width.toLong() * size.height.toLong()
            val aspectPenalty = kotlin.math.abs(size.width.toFloat() / size.height - 16f / 9f) * 200_000L
            kotlin.math.abs(area - targetArea) + aspectPenalty.toLong()
        }
    }

    private fun configureFocus(params: Camera.Parameters) {
        val modes = runCatching { params.supportedFocusModes }.getOrNull().orEmpty()
        val mode = when {
            modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE) -> Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
            modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO) -> Camera.Parameters.FOCUS_MODE_CONTINUOUS_VIDEO
            modes.contains(Camera.Parameters.FOCUS_MODE_AUTO) -> Camera.Parameters.FOCUS_MODE_AUTO
            else -> null
        }
        if (mode != null) runCatching { params.focusMode = mode }
    }

    /** 仅支持单次 AUTO 的老机型定时重新对焦，模拟连续对焦；连续对焦机型不额外打扰。 */
    private fun scheduleFallbackAutoFocus(opened: Camera, focusMode: String?) {
        if (focusMode != Camera.Parameters.FOCUS_MODE_AUTO) return
        val tick = object : Runnable {
            override fun run() {
                if (camera !== opened || !resumed) return
                runCatching { opened.autoFocus(null) }
                mainHandler.postDelayed(this, AUTO_FOCUS_RETRY_MS)
            }
        }
        autoFocusFallback = tick
        mainHandler.postDelayed(tick, AUTO_FOCUS_RETRY_MS)
    }

    private fun displayOrientation(id: Int): Int {
        val info = Camera.CameraInfo()
        runCatching { Camera.getCameraInfo(id, info) }.onFailure { return 0 }
        val degrees = when (@Suppress("DEPRECATION") windowManager.defaultDisplay.rotation) {
            android.view.Surface.ROTATION_90 -> 90
            android.view.Surface.ROTATION_180 -> 180
            android.view.Surface.ROTATION_270 -> 270
            else -> 0
        }
        return if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            (info.orientation + degrees) % 360
        } else {
            (info.orientation - degrees + 360) % 360
        }
    }

    private fun releaseCamera() {
        autoFocusFallback?.let { mainHandler.removeCallbacks(it) }
        autoFocusFallback = null
        val current = camera ?: return
        camera = null
        runCatching { current.setPreviewCallback(null) }
        runCatching { current.stopPreview() }
        runCatching { current.release() }
    }

    private fun onPreviewFrame(data: ByteArray, width: Int, height: Int) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastDecodeAt < DECODE_INTERVAL_MS.toLong()) return
        if (width <= 0 || height <= 0 || data.size < width * height) return
        if (!decoding.compareAndSet(false, true)) return
        lastDecodeAt = now
        val yPlane = data.copyOf(width * height)
        decodeExecutor.execute {
            try {
                val text = QrDecoder.decodeYuv(yPlane, width, height)
                if (text != null) mainHandler.post { handleDecoded(text) }
            } finally {
                decoding.set(false)
            }
        }
    }

    private fun handleDecoded(text: String) {
        if (finishedWithResult || isFinishing) return
        val link = PairingLink.parse(text)
        if (link == null || link.host.isBlank() || link.port !in 1..65_535) {
            showInvalidHint()
            return
        }
        finishedWithResult = true
        setResult(RESULT_OK, Intent().putExtra(EXTRA_QR_TEXT, text))
        finish()
    }

    private fun showInvalidHint() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastInvalidHintAt < INVALID_HINT_INTERVAL_MS) return
        lastInvalidHintAt = now
        hintText.text = getString(R.string.qr_scan_invalid)
        val token = ++hintToken
        mainHandler.postDelayed(
            {
                if (token == hintToken && !isFinishing) {
                    hintText.text = getString(R.string.qr_scan_hint)
                }
            },
            INVALID_HINT_MS,
        )
    }

    private fun finishWithError(message: String) {
        if (finishedWithResult) return
        finishedWithResult = true
        setResult(RESULT_SCAN_ERROR, Intent().putExtra(EXTRA_SCAN_ERROR, message))
        finish()
    }

    /** 取景框遮罩：四周压暗、中间透明，四角用主题强调色提示扫码区域。 */
    private inner class ScanOverlayView(context: Context) : View(context) {
        private val dimPaint = Paint().apply { color = Theme.SCRIM }
        private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Theme.ACCENT
            style = Paint.Style.STROKE
            strokeWidth = dp(3).toFloat()
            strokeCap = Paint.Cap.ROUND
        }
        private val frame = RectF()
        private val cornerLength = dp(24).toFloat()

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val side = minOf(w * 0.76f, h * 0.44f).coerceAtLeast(dp(180).toFloat())
            val left = (w - side) / 2f
            val top = (h - side) / 2f - h * 0.06f
            frame.set(left, top, left + side, top + side)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (frame.isEmpty) return
            // 四块暗色遮罩围出中间取景框，避免 saveLayer/PorterDuff 在部分硬件层失效
            canvas.drawRect(0f, 0f, width.toFloat(), frame.top, dimPaint)
            canvas.drawRect(0f, frame.bottom, width.toFloat(), height.toFloat(), dimPaint)
            canvas.drawRect(0f, frame.top, frame.left, frame.bottom, dimPaint)
            canvas.drawRect(frame.right, frame.top, width.toFloat(), frame.bottom, dimPaint)
            drawCorners(canvas)
        }

        private fun drawCorners(canvas: Canvas) {
            val l = frame.left
            val t = frame.top
            val r = frame.right
            val b = frame.bottom
            val len = minOf(cornerLength, frame.width() / 4f)
            canvas.drawLine(l, t + len, l, t, cornerPaint)
            canvas.drawLine(l, t, l + len, t, cornerPaint)
            canvas.drawLine(r - len, t, r, t, cornerPaint)
            canvas.drawLine(r, t, r, t + len, cornerPaint)
            canvas.drawLine(l, b - len, l, b, cornerPaint)
            canvas.drawLine(l, b, l + len, b, cornerPaint)
            canvas.drawLine(r - len, b, r, b, cornerPaint)
            canvas.drawLine(r, b, r, b - len, cornerPaint)
        }
    }

    companion object {
        const val EXTRA_QR_TEXT = "io.github.wangnan05563.airmirror.QR_TEXT"
        const val EXTRA_SCAN_ERROR = "io.github.wangnan05563.airmirror.SCAN_ERROR"
        const val RESULT_SCAN_ERROR = RESULT_FIRST_USER
        private const val REQUEST_CAMERA = 11
        private const val DECODE_INTERVAL_MS = 120
        private const val AUTO_FOCUS_RETRY_MS = 1_500L
        private const val INVALID_HINT_INTERVAL_MS = 1_200L
        private const val INVALID_HINT_MS = 2_000L

        fun intent(context: Context): Intent = Intent(context, QrScanActivity::class.java)
    }
}