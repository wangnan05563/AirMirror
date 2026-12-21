package io.github.wangnan05563.airmirror.ui

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.drawable.GradientDrawable
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewParent
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.drawable.DrawableCompat
import com.google.android.material.button.MaterialButton
import io.github.wangnan05563.airmirror.device.DeviceProbe
import java.util.Collections
import java.util.WeakHashMap

/** 大横屏兜底判 TV 的最小宽度（dp）：手机横屏最小宽度通常 ≤411dp，1080p/720p 盒子普遍 ≥480dp。 */
private const val TV_MIN_SMALLEST_WIDTH_DP = 480f

/**
 * 电视端遥控器焦点（PRD §11.5「TV 焦点态必须有 2px 高对比描边 + 轻微放大」）。
 *
 * 不逐处给控件写 `isFocusable`：全站可点控件有一半是 TextView（默认不可聚焦），
 * 且画质档位行是探完能力后动态 addView 进来的，逐处接线必漏。
 * 这里在 setContentView 之后遍历整棵 View 树统一接管，动态新增的行在 refreshSettings 时再扫一遍；
 * [apply] 用 tag 做幂等，重复扫描不会叠加监听器或覆盖原始 background。
 */
object TvFocus {

    /**
     * 幂等记录用弱引用集合，不要用 `View.setTag` 带 int key 的重载：
     * 后者要求 key 是应用资源 id，`View.generateViewId()` 给的不是，运行期直接抛
     * `IllegalArgumentException: The key must be an application-specific resource id.`（本轮模拟器实测踩到）。
     */
    private val applied: MutableSet<View> = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )

    /**
     * T09203：只负责拦截触摸的装饰容器（BottomSheet 根节点/遮罩/白底面板）不能成为焦点控件。
     * 否则它们被 [apply] 后，触摸会先聚焦容器并把不透明底色替换成半透明 FOCUS_FILL，
     * 造成「点弹窗外部后弹窗/遮罩变半透明、第一下只聚焦不关闭」。
     */
    private val excluded: MutableSet<View> = Collections.synchronizedSet(
        Collections.newSetFromMap(WeakHashMap<View, Boolean>()),
    )

    fun excludeFromFocusChrome(view: View) {
        excluded.add(view)
    }

    /** 聚焦时临时关闭的裁剪开关，失焦要按原值还原（每个控件一份，防止多行互相覆盖）。 */
    private val clipRestore = Collections.synchronizedMap(
        WeakHashMap<View, ArrayList<Triple<ViewGroup, Boolean, Boolean>>>(),
    )

    /**
     * 电视/盒子判定：真正的 TELEVISION uiMode 优先；杂牌盒子常不报 uiMode，
     * 再用「宽度 ≥1024px 且横向」兜底，避免 1080p 盒子落回手机 14sp 字号。
     *
     * T09204：手机横屏后宽高比同样满足 2400x1080，但不能把手机误判成 TV，
     * 否则横屏投屏时设置入口/横竖切换按钮会在自动隐藏后仍常驻，且与全屏状态机不一致。
     * 用最小宽度 dp 区分：手机横屏 sw 仍为 411dp，盒子/电视为 480dp 以上。
     */
    fun isTvMode(context: Context): Boolean {
        val configuration = context.resources.configuration
        val uiModeTv =
            (configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) ==
                Configuration.UI_MODE_TYPE_TELEVISION
        if (uiModeTv) return true
        val metrics = context.resources.displayMetrics
        if (!TvLayoutSpec.isTvLayout(false, metrics.widthPixels, metrics.heightPixels)) return false
        val density = configuration.densityDpi / 160f
        val smallestWidthDp = if (density > 0f) {
            minOf(metrics.widthPixels, metrics.heightPixels) / density
        } else {
            0f
        }
        return smallestWidthDp >= TV_MIN_SMALLEST_WIDTH_DP
    }

    /**
     * [requestInitialFocus] 只在一个页面首次建立时给 true；
     * 设置页刷新时重复扫树不能把焦点从用户当前所在行抢走。
     */
    fun applyTree(root: View, requestInitialFocus: Boolean = true, focusScale: Boolean = true) {
        val animationsEnabled = DeviceProbe.policy(root.context).animationsEnabled
        walk(root, animationsEnabled, focusScale)
        // 优先落在按钮/设备行等可操作控件；整页只有输入框时才落输入框，避免电视端开局进入光标编辑态
        val first = initialFocusable(root)
        // post 到下一帧：布局/设备发现可能改变入口显隐，执行时重新确认目标仍可见
        if (requestInitialFocus && FocusPolicy.shouldRequestInitialFocus()) {
            root.post {
                val target = first?.takeIf { isVisibleInTree(it, root) } ?: initialFocusable(root)
                target?.requestFocus()
            }
        }
    }

    /** 控件自身及所有祖先都处于 VISIBLE 才认为当前可聚焦/可显示。 */
    fun isVisibleInTree(view: View, root: View? = view.rootView): Boolean {
        var current: View? = view
        while (current != null) {
            if (current.visibility != View.VISIBLE) return false
            if (current === root) return true
            current = current.parent as? View
        }
        return false
    }

    /** 首个可见可交互控件；有非输入控件时跳过 EditText，避免遥控器一进页面就被光标吞掉方向键。 */
    fun initialFocusable(root: View): View? {
        val targets = ArrayList<View>()
        collectVisibleCandidates(root, targets)
        return targets.firstOrNull { it !is EditText } ?: targets.firstOrNull()
    }

    /**
     * 输入框内的遥控器方向键：上下始终切焦点；左右在光标到边界（空输入即两端）时切焦点，
     * 输入框内还有可移动光标时保留系统光标移动。返回 true 表示事件已消费。
     */
    fun moveFocusFromInput(input: EditText, keyCode: Int): Boolean {
        val direction = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> View.FOCUS_UP
            KeyEvent.KEYCODE_DPAD_DOWN -> View.FOCUS_DOWN
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (input.selectionStart > 0 || input.selectionEnd > 0) return false
                View.FOCUS_LEFT
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (input.selectionStart in 0 until input.text.length) return false
                View.FOCUS_RIGHT
            }
            else -> return false
        }
        return moveFocus(input, direction)
    }

    /** 优先按 nextFocusXId（视觉链）移动焦点；没有显式链时退回几何 focusSearch。 */
    fun moveFocus(view: View, direction: Int): Boolean {
        val explicitId = when (direction) {
            View.FOCUS_UP -> view.nextFocusUpId
            View.FOCUS_DOWN -> view.nextFocusDownId
            View.FOCUS_LEFT -> view.nextFocusLeftId
            View.FOCUS_RIGHT -> view.nextFocusRightId
            else -> View.NO_ID
        }
        if (explicitId != View.NO_ID) {
            val root = view.rootView ?: return true
            val target = root.findViewById<View>(explicitId)
            if (target != null && target.isFocusable && target.visibility == View.VISIBLE && target.requestFocus()) {
                return true
            }
        }
        val searched = view.focusSearch(direction)
        if (searched != null && searched !== view && searched.requestFocus()) return true
        return true
    }

    /**
     * 显式串接 D-pad 焦点链（API 11+ nextFocusDown/Up/ForwardId）。
     * 视觉顺序与视图层级顺序不一致时（右上角「显示设置」视觉上先于待连接页内「更多信息」，
     * 但深度优先遍历/几何焦点搜索都先落到后者），nextFocusId 直接覆盖几何搜索，
     * 跨子树也按 [views] 先后移动：Down/Forward 走向下一个，Up 回到上一个。
     * 只修 D-pad 输入焦点；TalkBack 线性朗读顺序由 [A11y.traversalOrder] 用 API 22 遍历先后指定，
     * 不读 nextFocusId。真机朗读复验仍归 T04871（R 级）。
     */
    fun chain(vararg views: View) {
        for (v in views) if (v.id == View.NO_ID) v.id = View.generateViewId()
        for (i in 0 until views.size - 1) {
            val a = views[i]
            val b = views[i + 1]
            a.nextFocusDownId = b.id
            a.nextFocusForwardId = b.id
            b.nextFocusUpId = a.id
        }
    }

    /** 同一行的确认/取消、上一步/跳过/下一步等按钮按左右方向串起来。 */
    fun chainHorizontal(vararg views: View) {
        for (v in views) if (v.id == View.NO_ID) v.id = View.generateViewId()
        for (i in 0 until views.size - 1) {
            val a = views[i]
            val b = views[i + 1]
            a.nextFocusRightId = b.id
            b.nextFocusLeftId = a.id
        }
    }

    /**
     * 按当前视图树的深度优先顺序，把一块面板内所有可见可聚焦控件串成一条纵向链。
     * 设置页的行是动态增删的（画质档位、信任设备），每次 refreshSettings 后重串一次，
     * 避免 D-pad 依赖几何搜索在长面板里跳到看不见的行。
     */
    fun chainVisible(root: View) {
        val targets = ArrayList<View>()
        collectVisible(root, targets)
        if (targets.size > 1) chain(*targets.toTypedArray())
    }

    private fun collectVisible(view: View, out: MutableList<View>) {
        if (view.visibility != View.VISIBLE) return
        if (FocusPolicy.isFocusTarget(view.isClickable, view.hasOnClickListeners())) out += view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collectVisible(view.getChildAt(i), out)
        }
    }

    /**
     * 按“行”串接 D-pad 焦点：横向容器内的可聚焦控件左右相连，相邻两行按列号就近上下相连。
     * 发送端页面的按钮行、输入行、设备动作行以及动态重建的设备列表都靠它得到可预测的顺序，
     * 不依赖几何搜索在 ScrollView / 宽屏双栏里自行猜测。
     */
    fun chainRows(root: View) {
        val rows = ArrayList<List<View>>()
        collectRows(root, rows)
        for (row in rows) {
            if (row.size > 1) chainHorizontal(*row.toTypedArray())
        }
        for (i in 0 until rows.size - 1) {
            val upper = rows[i]
            val lower = rows[i + 1]
            for (j in upper.indices) {
                val down = lower[minOf(j, lower.lastIndex)]
                ensureId(upper[j])
                ensureId(down)
                upper[j].nextFocusDownId = down.id
            }
            for (j in lower.indices) {
                val up = upper[minOf(j, upper.lastIndex)]
                ensureId(lower[j])
                ensureId(up)
                lower[j].nextFocusUpId = up.id
            }
        }
    }

    /** 返回一片区域内按视觉顺序的第一个/最后一个可见焦点控件，供跨栏与初始焦点兜底。 */
    fun firstFocusable(root: View): View? {
        val rows = ArrayList<List<View>>()
        collectRows(root, rows)
        return rows.firstOrNull()?.firstOrNull()
    }

    fun lastFocusable(root: View): View? {
        val rows = ArrayList<List<View>>()
        collectRows(root, rows)
        return rows.lastOrNull()?.lastOrNull()
    }

    /** 双栏横屏：左栏首项 → 右栏首项，反向可回，上下仍留在各自栏内。 */
    fun linkColumns(leftRoot: View, rightRoot: View) {
        val left = firstFocusable(leftRoot) ?: return
        val right = firstFocusable(rightRoot) ?: return
        ensureId(left)
        ensureId(right)
        left.nextFocusRightId = right.id
        right.nextFocusLeftId = left.id
    }

    /** 纵向相邻的两块容器（如主体内容 → 底部投屏控制条）补上下回链。 */
    fun linkVertical(upRoot: View, downRoot: View) {
        val up = lastFocusable(upRoot) ?: return
        val down = firstFocusable(downRoot) ?: return
        ensureId(up)
        ensureId(down)
        up.nextFocusDownId = down.id
        down.nextFocusUpId = up.id
    }

    private fun ensureId(view: View) {
        if (view.id == View.NO_ID) view.id = View.generateViewId()
    }

    private fun collectRows(view: View, out: MutableList<List<View>>) {
        if (view.visibility != View.VISIBLE) return
        if (view is ViewGroup && isFocusCandidate(view)) {
            out += listOf(view)
            return
        }
        if (view is LinearLayout && view.orientation == LinearLayout.HORIZONTAL) {
            val targets = ArrayList<View>()
            collectVisibleCandidates(view, targets)
            if (targets.isNotEmpty()) {
                out += targets
                return
            }
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collectRows(view.getChildAt(i), out)
        } else if (isFocusCandidate(view)) {
            out += listOf(view)
        }
    }

    private fun collectVisibleCandidates(view: View, out: MutableList<View>) {
        if (view.visibility != View.VISIBLE) return
        if (isFocusCandidate(view)) {
            out += view
            return
        }
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) collectVisibleCandidates(view.getChildAt(i), out)
        }
    }

    /** 可点控件或可聚焦输入控件；纯展示文本、ScrollView 等容器不抢焦点。 */
    private fun isFocusCandidate(view: View): Boolean {
        if (excluded.contains(view)) return false
        if (FocusPolicy.isFocusTarget(view.isClickable, view.hasOnClickListeners())) return true
        return view !is ViewGroup && view.isFocusable
    }

    /** 给整棵树上所有可交互控件挂统一焦点态；隐藏面板也要照常 [apply]，
     *  后续显示时才能立即具备焦点描边与 touch-mode 可聚焦性（Receiver 授权/结束确认条 / Sender 扫码行）。
     */
    private fun walk(
        view: View,
        animationsEnabled: Boolean,
        focusScale: Boolean,
    ) {
        if (isFocusCandidate(view)) apply(view, animationsEnabled, focusScale)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                walk(view.getChildAt(i), animationsEnabled, focusScale)
            }
        }
    }

    private fun apply(view: View, animationsEnabled: Boolean, focusScale: Boolean) {
        if (!applied.add(view)) return
        view.isFocusable = true
        // 手机普通按钮不留在 touch mode 焦点框里；但 EditText 必须保留 touch-mode 聚焦，
        // 否则手指点输入框不会获焦、也不会弹出输入法（Android 默认输入框为 true）。
        view.isFocusableInTouchMode = if (view is EditText) true else isTvMode(view.context)
        val originalBackground = view.background
        // MaterialButton 的背景着色会盖在焦点描边层上，把 2dp 高对比环染成按钮底色；
        // 聚焦时先摘掉 tint，失焦再原样装回。
        val originalTint = view.backgroundTintList
        // 主按钮的文字色是深色（buttonPrimaryFg=background），而焦点态背景是深蓝半透明；
        // 若只换背景不换字色，TV 1080p 首焦点会出现“只剩两条青色描边”的隐形按钮。
        // 焦点时统一用亮色文字/图标，失焦恢复调用方原色。
        val originalTextColors = (view as? TextView)?.textColors
        val originalIconTint = (view as? MaterialButton)?.iconTint
        view.setOnFocusChangeListener { target, focused ->
            if (focused) {
                target.backgroundTintList = null
                target.background = outline(target.context)
                (target as? TextView)?.setTextColor(Theme.TEXT_PRIMARY)
                (target as? MaterialButton)?.iconTint = ColorStateList.valueOf(Theme.TEXT_PRIMARY)
            } else {
                target.background = originalBackground
                // MaterialButton 的 backgroundTintList setter 在换回原背景后可能来不及
                // 重新着色（1080p 实测会退回黑色默认底），直接给 Drawable 上 tint 更稳。
                val background = target.background
                if (background != null && originalTint != null) {
                    DrawableCompat.setTintList(background, originalTint)
                }
                originalTextColors?.let { (target as? TextView)?.setTextColor(it) }
                originalIconTint?.let { (target as? MaterialButton)?.iconTint = it }
            }
            relaxClipping(target, focused)
            val scale = if (focusScale) FocusPolicy.focusScale(animationsEnabled, focused) else 1f
            val duration = FocusPolicy.focusAnimMs(animationsEnabled)
            if (duration == 0L) {
                target.scaleX = scale
                target.scaleY = scale
            } else {
                target.animate().scaleX(scale).scaleY(scale).setDuration(duration).start()
            }
        }
    }

    /**
     * 铺满父容器的整行控件（设置里的「请求控制电脑」等）按 1.04 放大后左右各溢出一截：
     * 1. 与行等宽的容器默认 `clipChildren` 会从行边缘裁掉首字；
     * 2. 带水平内边距的滚动视口默认 `clipToPadding` 会把内容再裁到内边距边界，同样吃掉首字。
     * 实测证据（T08600）：聚焦行只剩「求控制电脑」「机自启：开」，首字整字消失。
     * 聚焦时临时放开这两类裁剪，失焦原样还原，避免影响滚动视口与其它面板。
     */
    private fun relaxClipping(view: View, focused: Boolean) {
        if (!focused) {
            restoreClipping(view)
            return
        }
        if (view.width <= 0) return
        val saved = ArrayList<Triple<ViewGroup, Boolean, Boolean>>()
        collectClippingParents(view, saved)
        if (saved.isNotEmpty()) clipRestore[view] = saved
    }

    private fun collectClippingParents(view: View, saved: MutableList<Triple<ViewGroup, Boolean, Boolean>>) {
        var parent: ViewParent? = view.parent
        while (parent is ViewGroup) {
            val sameWidth = parent.width > 0 && parent.width <= view.width + 1
            val padded = parent.paddingLeft + parent.paddingRight +
                parent.paddingTop + parent.paddingBottom > 0
            if (sameWidth || padded) {
                saved += Triple(parent, parent.clipChildren, parent.clipToPadding)
                if (sameWidth) parent.clipChildren = false
                if (padded) parent.clipToPadding = false
            }
            parent = parent.parent
        }
    }

    private fun restoreClipping(view: View) {
        clipRestore.remove(view)?.forEach { (group, clip, clipToPadding) ->
            group.clipChildren = clip
            group.clipToPadding = clipToPadding
        }
    }

    /** 聚焦态：半透明深蓝底 + 2dp 青绿高对比描边；失焦时原样还原调用方设的背景。 */
    private fun outline(context: Context): GradientDrawable = GradientDrawable().apply {
        setColor(Theme.FOCUS_FILL)
        setStroke(Theme.dp(context, FocusPolicy.OUTLINE_DP), Theme.ACCENT)
        cornerRadius = Theme.dp(context, Theme.RADIUS_FOCUS_DP).toFloat()
    }
}
