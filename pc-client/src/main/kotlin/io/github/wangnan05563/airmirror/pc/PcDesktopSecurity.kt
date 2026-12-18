package io.github.wangnan05563.airmirror.pc

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Windows 交互桌面探测（FR-05 / AC-23）：
 * UAC 安全桌面与锁屏时 `OpenInputDesktop` 不可用；此时必须 0 注入并立即 releaseAll。
 */
object WindowsInteractiveDesktop {

    private const val DESKTOP_SWITCHDESKTOP = 0x0100

    private interface User32 : Library {
        fun OpenInputDesktop(dwFlags: Int, fInherit: Boolean, dwDesiredAccess: Int): Pointer?
        fun CloseDesktop(hDesktop: Pointer?): Boolean
    }

    private val user32: User32 by lazy { Native.load("user32", User32::class.java) }

    fun isAvailable(): Boolean {
        if (!System.getProperty("os.name", "").startsWith("Windows", ignoreCase = true)) return true
        val handle: Pointer? = try {
            user32.OpenInputDesktop(0, false, DESKTOP_SWITCHDESKTOP)
        } catch (_: Throwable) {
            return false
        }
        if (handle == null) return false
        return try {
            user32.CloseDesktop(handle)
            true
        } catch (_: Throwable) {
            false
        }
    }
}

/**
 * 500ms 轮询桌面可用性：一旦进入 UAC/锁屏，同步 releaseAll 并回调 onLocked；
 * 解锁只恢复探测，不恢复控制状态（旧授权必须重新请求）。
 */
class PcDesktopLockWatch(
    private val probe: () -> Boolean = WindowsInteractiveDesktop::isAvailable,
    private val releaseAll: () -> Unit = {},
    private val onLocked: () -> Unit = {},
    val periodMs: Long = 500L,
) {
    @Volatile private var lastAvailable = true
    @Volatile private var interrupted = false
    @Volatile private var running = false
    @Volatile private var executor: ScheduledExecutorService? = null

    init {
        require(periodMs in 1L..1000L) { "period must be within 1..1000ms to meet the 1s release line" }
    }

    @Synchronized
    fun start() {
        if (running) return
        running = true
        val created = Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "airmirror-desktop-lock").apply { isDaemon = true }
        }
        executor = created
        created.scheduleWithFixedDelay({ poll() }, 0L, periodMs, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    fun stop() {
        running = false
        executor?.shutdownNow()
        executor = null
    }

    /** 返回本次探测是否可注入；探测异常按不可用处理。 */
    fun poll(): Boolean {
        val available = try {
            probe()
        } catch (_: Throwable) {
            false
        }
        if (!available) {
            val wasAvailable = lastAvailable
            // 先翻转门禁再回调 stopActiveControl，避免回调/并发输入看到旧的可注入状态。
            interrupted = true
            lastAvailable = false
            if (wasAvailable) {
                releaseAll()
                onLocked()
            }
        } else {
            lastAvailable = true
        }
        return available
    }

    /** 注入门禁：锁屏/UAC 后即使解锁也保持不可注入，直到新授权调用 [markAuthorized]。 */
    fun isInjectable(): Boolean = lastAvailable && !interrupted

    /** 新的 control_result 通过后显式解除闩锁；旧授权不得自动恢复。 */
    fun markAuthorized() {
        lastAvailable = true
        interrupted = false
    }

    fun isLastAvailable(): Boolean = lastAvailable
}
