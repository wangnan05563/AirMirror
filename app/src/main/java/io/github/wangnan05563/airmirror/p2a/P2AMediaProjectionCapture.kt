package io.github.wangnan05563.airmirror.p2a

import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.view.Surface

/**
 * P2A 采集控制器：只持有 VirtualDisplay，不创建/持有 MediaProjection。
 * MediaProjection 的授权、前台服务和释放由 P2ACaptureLifecycle/Service 负责。
 */
class P2AMediaProjectionCapture(
    private val projection: MediaProjection,
    private val densityDpi: Int,
    private val onRevoked: () -> Unit = {},
) {
    enum class State { IDLE, CAPTURING, RELEASED }
    enum class Result(val wire: String) {
        OK(""),
        PROJECTION_DENIED("projection_denied"),
        ALREADY_RELEASED("projection_revoked"),
    }

    var state: State = State.IDLE
        private set
    private var display: VirtualDisplay? = null
    private var surface: Surface? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            release()
            onRevoked()
        }
    }

    init {
        projection.registerCallback(callback, mainHandler)
    }

    fun start(target: Surface, width: Int, height: Int): Result {
        if (state == State.RELEASED) return Result.ALREADY_RELEASED
        if (width <= 0 || height <= 0) return Result.PROJECTION_DENIED
        return try {
            display?.release()
            display = projection.createVirtualDisplay(
                "AirMirror-P2A",
                width,
                height,
                densityDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                target,
                null,
                null,
            ) ?: return Result.PROJECTION_DENIED
            surface = target
            state = State.CAPTURING
            Result.OK
        } catch (_: SecurityException) {
            runCatching { display?.release() }
            display = null
            Result.PROJECTION_DENIED
        } catch (_: Throwable) {
            runCatching { display?.release() }
            display = null
            Result.PROJECTION_DENIED
        }
    }

    /** 旋转/分辨率切换只 resize 已有虚拟屏，不重建 MediaProjection（Android 14 一次授权一次采集）。 */
    fun resize(width: Int, height: Int): Boolean {
        val current = display ?: return false
        if (state != State.CAPTURING || width <= 0 || height <= 0) return false
        return runCatching {
            current.resize(width, height, densityDpi)
            current.surface = surface
            true
        }.getOrDefault(false)
    }

    fun release() {
        if (state == State.RELEASED) return
        state = State.RELEASED
        runCatching { display?.release() }
        display = null
        runCatching { surface = null }
        runCatching { projection.unregisterCallback(callback) }
    }
}
