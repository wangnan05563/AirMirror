package io.github.wangnan05563.airmirror.pc

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.Callback
import com.sun.jna.ptr.IntByReference

/**
 * 可投屏的顶层窗口。
 *
 * `hwnd` 用十进制保存，传给 FFmpeg gdigrab 时转十六进制；`title` 只用于列表展示和
 * title 回退，不参与协议。窗口由用户显式选择，本类不自动挑“最像目标”的窗口。
 */
data class CapturableWindow(
    val hwnd: Long,
    val title: String,
    val width: Int,
    val height: Int,
    val processId: Int,
) {
    fun displayLine(): String = "0x${hwnd.toString(16)}  ${width}x${height}  $title"
}

/**
 * Win32 顶层窗口枚举：只读取可见、有标题、面积足够大的窗口。
 *
 * 不枚举子窗口、不做窗口内容截图；真正的单窗口捕获由 FFmpeg gdigrab 的 hwnd/title 输入完成。
 * WGC helper 后续接入时复用同一份 [CapturableWindow] 选择结果。
 */
object WindowCatalog {
    private interface User32 : Library {
        fun EnumWindows(callback: WndEnumProc, lParam: Pointer?): Boolean
        fun IsWindowVisible(hwnd: Pointer): Boolean
        fun IsIconic(hwnd: Pointer): Boolean
        fun GetWindowTextLengthW(hwnd: Pointer): Int
        fun GetWindowTextW(hwnd: Pointer, text: CharArray, maxCount: Int): Int
        fun GetWindowRect(hwnd: Pointer, rect: WinRect): Boolean
        fun GetWindowThreadProcessId(hwnd: Pointer, processId: IntByReference): Int
    }

    @Structure.FieldOrder("left", "top", "right", "bottom")
    class WinRect : Structure() {
        @JvmField var left: Int = 0
        @JvmField var top: Int = 0
        @JvmField var right: Int = 0
        @JvmField var bottom: Int = 0
    }

    private class WndEnumProc(private val onWindow: (Pointer) -> Unit) : Callback {
        @Suppress("unused")
        fun callback(hwnd: Pointer, lParam: Pointer?): Boolean {
            onWindow(hwnd)
            return true
        }
    }

    private val user32: User32 by lazy { Native.load("user32", User32::class.java) }

    fun list(): List<CapturableWindow> {
        val windows = ArrayList<CapturableWindow>()
        val callback = WndEnumProc { hwnd ->
            if (!user32.IsWindowVisible(hwnd) || user32.IsIconic(hwnd)) return@WndEnumProc
            val titleLength = user32.GetWindowTextLengthW(hwnd)
            if (titleLength <= 0) return@WndEnumProc
            val chars = CharArray(titleLength + 1)
            val read = user32.GetWindowTextW(hwnd, chars, chars.size)
            if (read <= 0) return@WndEnumProc
            val title = chars.concatToString(0, read).trim()
            if (title.isEmpty() || title == "Program Manager") return@WndEnumProc
            val rect = WinRect()
            if (!user32.GetWindowRect(hwnd, rect)) return@WndEnumProc
            val width = rect.right - rect.left
            val height = rect.bottom - rect.top
            if (width < 160 || height < 120) return@WndEnumProc
            val pid = IntByReference()
            user32.GetWindowThreadProcessId(hwnd, pid)
            windows += CapturableWindow(
                hwnd = Pointer.nativeValue(hwnd),
                title = title,
                width = width,
                height = height,
                processId = pid.value,
            )
        }
        user32.EnumWindows(callback, null)
        return windows.distinctBy { it.hwnd }.sortedBy { it.title.lowercase() }
    }
}
