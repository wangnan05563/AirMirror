package io.github.wangnan05563.airmirror.pc

import io.github.wangnan05563.airmirror.protocol.ControlErrorCode
import io.github.wangnan05563.airmirror.protocol.ControlPacketCodec
import io.github.wangnan05563.airmirror.protocol.ControlSessionStateMachine
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Toolkit
import java.awt.datatransfer.Clipboard
import java.awt.datatransfer.StringSelection
import java.awt.event.InputEvent
import java.awt.event.KeyEvent
import kotlin.math.roundToInt

/**
 * PC 端 `java.awt.Robot` 输入注入器（PRD v1.2 FR-05 / AC-04 / AC-09）。
 *
 * - 只在 `GRANTED/ACTIVE` 且 direction + requestId 匹配时注入；
 * - 只支持主显示器，坐标由 0..1 归一化映射到主屏；
 * - 左/右键 + 滚轮为 MVP；中键不提供入口；
 * - 停止/断线/异常统一 `releaseAll()`，避免卡键；
 * - 不记录轨迹、不读窗口文本。
 */
class PcInputInjector(
    private val session: ControlSessionStateMachine,
    private val backend: Backend = AwtRobotBackend(),
    private val desktopAvailable: () -> Boolean = { true },
    private val screenBounds: () -> Rectangle = {
        GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds
    },
    private val onDesktopUnavailable: () -> Unit = {},
) {

    enum class Button { LEFT, RIGHT }

    enum class Result(val wire: String) {
        OK(""),
        NOT_AUTHORIZED("injection_not_authorized"),
        DESKTOP_UNAVAILABLE("desktop_locked"),
        BAD_EVENT("bad_event"),
        INJECTION_FAILED("injection_failed"),
    }

    interface Backend {
        fun move(x: Int, y: Int)
        fun press(button: Button)
        fun release(button: Button)
        fun wheel(notches: Int)

        /**
         * 后端是否原生支持 A2P 双指缩放（Ctrl+滚轮）。不支持时 [mouseZoom] 返回
         * [Result.INJECTION_FAILED]，绝不静默退化成普通滚轮去滚动页面。
         */
        fun supportsZoom(): Boolean = false

        /** A2P 双指缩放：由支持缩放的后端覆写（AWT 后端为 Ctrl+滚轮）。 */
        fun zoom(notches: Int) {
            throw UnsupportedOperationException("zoom_unsupported")
        }

        /**
         * 键入文本（T08577 / FR-17）。**只写不读**：不读系统剪贴板，也不读窗口内容。
         * [allowClipboardFallback] 为 false 时，含当前键位打不出的字符（如中文）整段拒绝，
         * 绝不借剪贴板绕过「剪贴板同步」独立授权。返回空串表示成功，否则返回 [ControlErrorCode] 的 wire 码。
         */
        fun typeText(text: String, allowClipboardFallback: Boolean): String

        /**
         * 写入系统剪贴板（T08577 / FR-17）。**只写不读**：从不读取或回填原有内容。
         * 返回空串表示成功，否则返回 [ControlErrorCode] 的 wire 码。
         */
        fun setClipboard(text: String): String

        /**
         * 执行协议白名单里的组合键（CrossDesk 风格快捷键面板）。
         * 返回 false 表示后端不支持该组合；默认不注入，便于测试替身保持只实现旧接口。
         */
        fun keyShortcut(shortcut: String): Boolean = false

        /** 异常收口时释放可能按住的修饰键，默认无操作。 */
        fun releaseModifiers() {}
    }

    /** 归一化坐标 (0..1) 转主屏像素；边界取 width-1/height-1，避免越界到副屏。 */
    fun toPixel(x: Double, y: Double): Pair<Int, Int>? {
        if (x !in 0.0..1.0 || y !in 0.0..1.0) return null
        val bounds = screenBounds()
        if (bounds.width <= 0 || bounds.height <= 0) return null
        return (bounds.x + x * (bounds.width - 1)).roundToInt() to
            (bounds.y + y * (bounds.height - 1)).roundToInt()
    }

    fun mouseMove(
        direction: ControlPacketCodec.Direction,
        requestId: String,
        x: Int,
        y: Int,
    ): Result {
        if (!allowed(direction, requestId)) return gateResult()
        return runInjection { backend.move(x, y) }
    }

    fun mouseMoveNormalized(
        direction: ControlPacketCodec.Direction,
        requestId: String,
        x: Double,
        y: Double,
    ): Result {
        if (!allowed(direction, requestId)) return gateResult()
        val pixel = toPixel(x, y) ?: return Result.BAD_EVENT
        return runInjection { backend.move(pixel.first, pixel.second) }
    }

    fun mousePress(direction: ControlPacketCodec.Direction, requestId: String, button: Button): Result {
        if (!allowed(direction, requestId)) return gateResult()
        return runInjection { backend.press(button) }
    }

    fun mouseRelease(direction: ControlPacketCodec.Direction, requestId: String, button: Button): Result {
        if (!allowed(direction, requestId)) return gateResult()
        return runInjection { backend.release(button) }
    }

    fun mouseWheel(direction: ControlPacketCodec.Direction, requestId: String, notches: Int): Result {
        if (!allowed(direction, requestId)) return gateResult()
        if (notches !in -10..10) return Result.BAD_EVENT
        return runInjection { backend.wheel(notches) }
    }

    /** A2P 双指捏合缩放：PC 端映射 Ctrl+滚轮，与滚轮共用授权/限幅/异常收口。 */
    fun mouseZoom(direction: ControlPacketCodec.Direction, requestId: String, notches: Int): Result {
        if (!allowed(direction, requestId)) return gateResult()
        if (notches !in -10..10) return Result.BAD_EVENT
        // 协议的 DOWN/UP 帧按约定补 dy=0：不能为 0 格去按一次 Ctrl，避免注入无意义的修饰键事件。
        if (notches == 0) return Result.OK
        if (!backend.supportsZoom()) return Result.INJECTION_FAILED
        return runInjection { backend.zoom(notches) }
    }

    /** A2P 快捷组合键：只接受协议白名单，与鼠标输入共用控制授权和停止收口。 */
    fun keyShortcut(direction: ControlPacketCodec.Direction, requestId: String, shortcut: String): Result {
        if (!allowed(direction, requestId)) return gateResult()
        if (shortcut !in ControlPacketCodec.KEY_SHORTCUTS) return Result.BAD_EVENT
        return runInjection {
            if (!backend.keyShortcut(shortcut)) throw IllegalArgumentException("shortcut_unsupported")
        }
    }

    /**
     * 键入文本（T08577 / FR-17）。授权由 [io.github.wangnan05563.airmirror.protocol.TextClipboardSession]
     * 逐帧判定，**不走控制状态机**：控制授权不会带出文本能力，反之亦然。
     * 返回空串表示成功，否则返回错误码 wire。
     */
    fun typeText(text: String, allowClipboardFallback: Boolean): String =
        runTextInjection { backend.typeText(text, allowClipboardFallback) }

    /** 写入系统剪贴板（只写不读）；返回空串表示成功，否则返回错误码 wire。 */
    fun setClipboard(text: String): String = runTextInjection { backend.setClipboard(text) }

    /** 停止当前控制并释放全部按键；即使会话状态不匹配也先释放，避免卡键。 */
    fun stop(requestId: String, direction: ControlPacketCodec.Direction? = null): Boolean {
        val stopped = session.stop(requestId, direction).ok
        releaseAll()
        return stopped
    }

    /** 断线/异常/窗口关闭统一调用；左/右键与修饰键都释放，重复调用安全。 */
    fun releaseAll() {
        runCatching { backend.release(Button.LEFT) }
        runCatching { backend.release(Button.RIGHT) }
        runCatching { backend.releaseModifiers() }
    }

    private fun allowed(direction: ControlPacketCodec.Direction, requestId: String): Boolean {
        if (!desktopAvailable()) return false
        val snapshot = session.snapshot()
        val state = snapshot.state
        return (state == ControlSessionStateMachine.State.GRANTED ||
            state == ControlSessionStateMachine.State.ACTIVE) &&
            snapshot.direction == direction &&
            snapshot.requestId == requestId
    }

    private fun gateResult(): Result =
        if (!desktopAvailable()) {
            onDesktopUnavailable()
            Result.DESKTOP_UNAVAILABLE
        } else {
            Result.NOT_AUTHORIZED
        }

    private inline fun runInjection(block: () -> Unit): Result =
        try {
            block()
            Result.OK
        } catch (_: Throwable) {
            releaseAll()
            onDesktopUnavailable()
            Result.INJECTION_FAILED
        }

    /** 文本/剪贴板注入失败一律收敛成 injection_failed；异常里不带任何正文。 */
    private inline fun runTextInjection(block: () -> String): String =
        try {
            block()
        } catch (_: Throwable) {
            ControlErrorCode.INJECTION_FAILED.wire
        }

    /**
     * `java.awt.Robot` 后端：鼠标注入 + 文本键入 + 剪贴板写入。
     *
     * 文本按 US 键位逐字符键入；当前布局打不出来的字符（如中文）改走「写剪贴板 + Ctrl+V」。
     * 两条路径都只写不读：整个类没有任何读取剪贴板内容的调用。
     *
     * [clipboardProvider] 与 [keyTap] 是单测用的替换点，默认走真实 Robot / 系统剪贴板。
     */
    class AwtRobotBackend(
        private val clipboardProvider: () -> Clipboard = { Toolkit.getDefaultToolkit().systemClipboard },
        private val keyTap: KeyTap? = null,
    ) : Backend {
        private val robot: Robot by lazy { Robot() }

        private val tap: KeyTap = keyTap ?: KeyTap { code, shift, control ->
            if (shift) robot.keyPress(KeyEvent.VK_SHIFT)
            if (control) robot.keyPress(KeyEvent.VK_CONTROL)
            try {
                robot.keyPress(code)
                robot.keyRelease(code)
            } finally {
                if (control) robot.keyRelease(KeyEvent.VK_CONTROL)
                if (shift) robot.keyRelease(KeyEvent.VK_SHIFT)
            }
        }

        /** 一次按键敲击：主键 + 修饰键。抽成接口是为了让单测不必依赖真实桌面。 */
        fun interface KeyTap {
            fun tap(keyCode: Int, shift: Boolean, control: Boolean)
        }

        override fun move(x: Int, y: Int) = robot.mouseMove(x, y)

        override fun press(button: Button) = robot.mousePress(mask(button))

        override fun release(button: Button) = robot.mouseRelease(mask(button))

        override fun wheel(notches: Int) = robot.mouseWheel(notches)

        override fun supportsZoom(): Boolean = true

        override fun zoom(notches: Int) {
            robot.keyPress(KeyEvent.VK_CONTROL)
            try {
                robot.mouseWheel(notches)
            } finally {
                robot.keyRelease(KeyEvent.VK_CONTROL)
            }
        }

        override fun keyShortcut(shortcut: String): Boolean {
            val codes = shortcutKeyCodes(shortcut) ?: return false
            val modifiers = codes.dropLast(1)
            val key = codes.last()
            try {
                modifiers.forEach { robot.keyPress(it) }
                robot.keyPress(key)
                robot.keyRelease(key)
            } finally {
                modifiers.asReversed().forEach { runCatching { robot.keyRelease(it) } }
            }
            return true
        }

        override fun releaseModifiers() {
            listOf(KeyEvent.VK_CONTROL, KeyEvent.VK_SHIFT, KeyEvent.VK_ALT, KeyEvent.VK_META).forEach {
                runCatching { robot.keyRelease(it) }
            }
        }

        override fun typeText(text: String, allowClipboardFallback: Boolean): String {
            if (text.isEmpty()) return ""
            // 打不出的字符只能靠剪贴板粘贴；未授权剪贴板同步时整段拒绝，不做部分注入。
            if (!allowClipboardFallback && text.any { it != '\r' && resolveKey(it) == null }) {
                return ControlErrorCode.CLIPBOARD_NOT_AUTHORIZED.wire
            }
            val unmappable = StringBuilder()
            for (ch in text) {
                if (ch == '\r') continue
                val key = resolveKey(ch)
                if (key == null) {
                    unmappable.append(ch)
                    continue
                }
                if (unmappable.isNotEmpty()) {
                    paste(unmappable.toString())
                    unmappable.setLength(0)
                }
                tap.tap(key.first, key.second, false)
            }
            if (unmappable.isNotEmpty()) paste(unmappable.toString())
            return ""
        }

        override fun setClipboard(text: String): String {
            writeClipboard(text)
            return ""
        }

        /** 布局打不出来的片段：写剪贴板后 Ctrl+V；旧剪贴板内容不做读取，也不回填。 */
        private fun paste(text: String) {
            writeClipboard(text)
            tap.tap(KeyEvent.VK_V, false, true)
        }

        private fun writeClipboard(text: String) {
            clipboardProvider().setContents(StringSelection(text), null)
        }

        /** 返回键码与是否需要 Shift；当前键位打不出来的字符返回 null，交给粘贴回退。 */
        private fun resolveKey(ch: Char): Pair<Int, Boolean>? = when {
            ch == '\n' -> KeyEvent.VK_ENTER to false
            ch == '\t' -> KeyEvent.VK_TAB to false
            ch == ' ' -> KeyEvent.VK_SPACE to false
            ch in 'a'..'z' -> (KeyEvent.VK_A + (ch - 'a')) to false
            ch in 'A'..'Z' -> (KeyEvent.VK_A + (ch - 'A')) to true
            ch in '0'..'9' -> (KeyEvent.VK_0 + (ch - '0')) to false
            SHIFTED_KEYS.containsKey(ch) -> SHIFTED_KEYS.getValue(ch) to true
            PLAIN_KEYS.containsKey(ch) -> PLAIN_KEYS.getValue(ch) to false
            else -> null
        }

        private fun mask(button: Button): Int = when (button) {
            Button.LEFT -> InputEvent.BUTTON1_DOWN_MASK
            Button.RIGHT -> InputEvent.BUTTON3_DOWN_MASK
        }

        internal companion object {
            fun shortcutKeyCodes(shortcut: String): IntArray? {
                if (shortcut !in ControlPacketCodec.KEY_SHORTCUTS) return null
                val parts = shortcut.split("+")
                val keyName = parts.lastOrNull() ?: return null
                val keyCode = keyCodeOf(keyName) ?: return null
                val modifiers = parts.dropLast(1).map { part ->
                    when (part) {
                        "ctrl" -> KeyEvent.VK_CONTROL
                        "alt" -> KeyEvent.VK_ALT
                        "shift" -> KeyEvent.VK_SHIFT
                        "win" -> KeyEvent.VK_META
                        else -> return null
                    }
                }
                return (modifiers + keyCode).toIntArray()
            }

            private fun keyCodeOf(name: String): Int? = when (name) {
                "esc" -> KeyEvent.VK_ESCAPE
                "tab" -> KeyEvent.VK_TAB
                "enter" -> KeyEvent.VK_ENTER
                "backspace" -> KeyEvent.VK_BACK_SPACE
                "delete" -> KeyEvent.VK_DELETE
                "space" -> KeyEvent.VK_SPACE
                "up" -> KeyEvent.VK_UP
                "down" -> KeyEvent.VK_DOWN
                "left" -> KeyEvent.VK_LEFT
                "right" -> KeyEvent.VK_RIGHT
                "home" -> KeyEvent.VK_HOME
                "end" -> KeyEvent.VK_END
                "pageup" -> KeyEvent.VK_PAGE_UP
                "pagedown" -> KeyEvent.VK_PAGE_DOWN
                "f5" -> KeyEvent.VK_F5
                "f11" -> KeyEvent.VK_F11
                else -> when {
                    name.length == 1 && name[0] in 'a'..'z' -> KeyEvent.VK_A + (name[0] - 'a')
                    name.length == 1 && name[0] in '0'..'9' -> KeyEvent.VK_0 + (name[0] - '0')
                    else -> null
                }
            }

            val PLAIN_KEYS: Map<Char, Int> = mapOf(
                '`' to KeyEvent.VK_BACK_QUOTE,
                '-' to KeyEvent.VK_MINUS,
                '=' to KeyEvent.VK_EQUALS,
                '[' to KeyEvent.VK_OPEN_BRACKET,
                ']' to KeyEvent.VK_CLOSE_BRACKET,
                '\\' to KeyEvent.VK_BACK_SLASH,
                ';' to KeyEvent.VK_SEMICOLON,
                '\'' to KeyEvent.VK_QUOTE,
                ',' to KeyEvent.VK_COMMA,
                '.' to KeyEvent.VK_PERIOD,
                '/' to KeyEvent.VK_SLASH,
            )
            val SHIFTED_KEYS: Map<Char, Int> = mapOf(
                '~' to KeyEvent.VK_BACK_QUOTE,
                '!' to KeyEvent.VK_1,
                '@' to KeyEvent.VK_2,
                '#' to KeyEvent.VK_3,
                '$' to KeyEvent.VK_4,
                '%' to KeyEvent.VK_5,
                '^' to KeyEvent.VK_6,
                '&' to KeyEvent.VK_7,
                '*' to KeyEvent.VK_8,
                '(' to KeyEvent.VK_9,
                ')' to KeyEvent.VK_0,
                '_' to KeyEvent.VK_MINUS,
                '+' to KeyEvent.VK_EQUALS,
                '{' to KeyEvent.VK_OPEN_BRACKET,
                '}' to KeyEvent.VK_CLOSE_BRACKET,
                '|' to KeyEvent.VK_BACK_SLASH,
                ':' to KeyEvent.VK_SEMICOLON,
                '"' to KeyEvent.VK_QUOTE,
                '<' to KeyEvent.VK_COMMA,
                '>' to KeyEvent.VK_PERIOD,
                '?' to KeyEvent.VK_SLASH,
            )
        }
    }
}
