package io.github.wangnan05563.airmirror.pc

import java.awt.GraphicsEnvironment
import java.awt.Rectangle

/**
 * PC 显示器目录（T08575）：枚举、边界查询与选择校验。
 *
 * [index] 从 0 开始；-1 表示「全部屏幕并集」，保留旧行为。
 * 纯函数 [pick] 单独暴露，便于不依赖真实多屏环境做单测。
 */
object PcDisplayCatalog {

    data class Display(val index: Int, val bounds: Rectangle, val primary: Boolean)

    fun enumerate(): List<Display> {
        val devices = GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        if (devices.isEmpty()) return listOf(Display(0, Rectangle(0, 0, 1920, 1080), true))
        return devices.mapIndexed { index, device ->
            val bounds = runCatching { device.defaultConfiguration.bounds }
                .getOrDefault(Rectangle(0, 0, 1920, 1080))
            Display(index, bounds, index == 0)
        }
    }

    fun boundsOf(index: Int): Rectangle? = enumerate().firstOrNull { it.index == index }?.bounds

    fun union(): Rectangle {
        val displays = enumerate()
        return displays.drop(1).fold(displays.first().bounds) { acc, display -> acc.union(display.bounds) }
    }

    /** 越界索引回落到并集，避免一条错误指令把画面切到不存在的屏幕。 */
    fun resolve(index: Int): Rectangle =
        if (index < 0) union() else boundsOf(index) ?: union()

    internal fun pick(displays: List<Display>, index: Int): Display? =
        if (index < 0) null else displays.firstOrNull { it.index == index }
}
