package io.github.wangnan05563.airmirror.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.wangnan05563.airmirror.net.ProbeResponder
import io.github.wangnan05563.airmirror.net.ProbeScanner
import io.github.wangnan05563.airmirror.net.RecentTargets
import io.github.wangnan05563.airmirror.net.ServiceBrowser
import io.github.wangnan05563.airmirror.net.UdpProbeTransport
import io.github.wangnan05563.airmirror.pairing.DeviceStore
import io.github.wangnan05563.airmirror.privacy.Diagnostics
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 入口页：装完就能用，首次启动没有任何引导或账号流程（PRD M1「安装即用」+ 14.4 无账号）。
 * 手机当发送端，电视/盒子当接收端，两个入口平铺在一屏内。
 */
class MainActivity : Activity() {

    private val recentStatus = RecentConnectionTracker()
    private val recentStatusBadges = mutableMapOf<String, TextView>()
    private val recentCards = mutableMapOf<String, LinearLayout>()
    private var recentTargets: List<RecentTargets.Target> = emptyList()
    private var recentBrowser: ServiceBrowser? = null
    private var recentScanner: ProbeScanner? = null
    /** 每次在线探测的代号；旧探测延迟到达的回调必须丢弃，避免把新一轮状态改错。 */
    private var recentCheckGeneration = 0
    private val mainHandler = Handler(Looper.getMainLooper())
    private val recentSettle = Runnable { settleRecentStatuses() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ThemeRuntime.applySystem(this)
        SecureWindow.protect(this)
        Diagnostics(this).install()
        // PRD §11.5：TV 上按 3 米观看距离取字号，手机端仍用 14sp 正文
        val isTv = TvFocus.isTvMode(this)
        val bodySp = FocusPolicy.bodySp(isTv)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 手机高长屏内容垂直居中；TV 仍按顶部对齐，避免 3 米观看时焦点区漂移。
            gravity = if (isTv) Gravity.CENTER_HORIZONTAL or Gravity.TOP else Gravity.CENTER
            setBackgroundColor(Theme.BACKGROUND)
            val metrics = resources.displayMetrics
            val safe = TvLayoutSpec.safeInsets(metrics.widthPixels, metrics.heightPixels)
            val padH = if (isTv) maxOf(Theme.dp(this@MainActivity, Theme.SPACE_XL_DP), safe.horizontal) else Theme.dp(this@MainActivity, Theme.SPACE_XL_DP)
            val padTop = if (isTv) maxOf(Theme.dp(this@MainActivity, Theme.SPACE_XXL_DP), safe.vertical) else Theme.dp(this@MainActivity, Theme.SPACE_XL_DP)
            val padBottom = if (isTv) maxOf(Theme.dp(this@MainActivity, Theme.SPACE_XL_DP), safe.vertical) else Theme.dp(this@MainActivity, Theme.SPACE_XL_DP)
            setPadding(padH, padTop, padH, padBottom)
        }
        root.addView(TextView(this).apply {
            text = "AirMirror"
            textSize = FocusPolicy.titleSp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
        })
        root.addView(TextView(this).apply {
            text = "同一网络里，把画面投到另一块屏"
            textSize = bodySp
            setTextColor(Theme.TEXT_SECONDARY)
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@MainActivity, Theme.SPACE_SM_DP), 0, Theme.dp(this@MainActivity, Theme.SPACE_XL_DP))
        })
        // 两个入口按钮：统一用 MaterialButton（开源库 UI），上下各留 24dp
        // —— 改造前无间距，两个胶囊直接粘在一起（用户 2026-11-15 截图反馈）。
        root.addView(
            UiKit.button(this, "投到其他设备", UiKit.Kind.Primary).apply {
                setOnClickListener { startActivity(Intent(this@MainActivity, SenderActivity::class.java)) }
                A11y.describe(this, A11yCopy.mainSend())
            },
            UiKit.fullWidth(this, Theme.SPACE_XL_DP, Theme.SPACE_XL_DP),
        )
        root.addView(
            UiKit.button(this, "接收别人投来的画面").apply {
                setOnClickListener { startActivity(Intent(this@MainActivity, ReceiverActivity::class.java)) }
                A11y.describe(this, A11yCopy.mainReceive())
            },
            UiKit.fullWidth(this, 0, Theme.SPACE_XL_DP),
        )
        buildRecentConnections()?.let { section ->
            root.addView(section, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = Theme.dp(this@MainActivity, Theme.SPACE_XL_DP) })
        }
        root.addView(TextView(this).apply {
            text = "局域网直连 · 无广告 · 不需要账号"
            textSize = bodySp
            setTextColor(StatusColors.offlineText())
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@MainActivity, Theme.SPACE_XL_DP), 0, 0)
        })
        // PRD FS-11 首次启动：一句话数据边界说明，不用长文弹窗；「查看完整说明」按需展开
        root.addView(TextView(this).apply {
            text = "内容不出门，数据不落地 · 画面、文件名、地址都不保存"
            textSize = bodySp
            setTextColor(StatusColors.offlineText())
            gravity = Gravity.CENTER
            setPadding(0, Theme.dp(this@MainActivity, Theme.SPACE_SM_DP), 0, 0)
        })
        root.addView(TextView(this).apply {
            text = "查看完整说明"
            textSize = bodySp
            setTextColor(Theme.ACCENT)
            gravity = Gravity.CENTER
            UiKit.touchTarget(this)
            setOnClickListener {
                UiKit.dialog(this@MainActivity)
                    .setTitle("数据边界")
                    .setMessage(PRIVACY_NOTE)
                    .setPositiveButton("知道了", null)
                    .show()
            }
            A11y.describe(this, A11yCopy.mainPrivacy())
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = Theme.dp(this@MainActivity, Theme.SPACE_MD_DP) })
        // UI-07：关于页入口放在主入口底部，版本号/许可证/开源声明集中一页；
        // 与投屏码 QR 分离，避免把扫码主路径挤出视觉中心。
        root.addView(TextView(this).apply {
            text = "关于 AirMirror"
            textSize = bodySp
            setTextColor(Theme.ACCENT)
            gravity = Gravity.CENTER
            UiKit.touchTarget(this)
            setOnClickListener { startActivity(Intent(this@MainActivity, AboutActivity::class.java)) }
            A11y.describe(this, A11yCopy.aboutEntry())
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = Theme.dp(this@MainActivity, Theme.SPACE_SM_DP) })
        // T06839：Android 15 起内容铺到系统栏下，固定 dp 顶部/底部留白不再够用，交给系统栏自适应。
        // 最近连接加入后手机小屏内容可能超出，用 ScrollView 兜底（fillViewport 保留居中）；
        // TV 端保持 LinearLayout 直出，遥控器焦点链与 1080p 安全区尺寸沿用既有口径。
        if (isTv) {
            SystemBars.inset(root)
            setContentView(root)
            // 全站可点控件统一接遥控器焦点（含「查看完整说明」这类 TextView 入口）
            TvFocus.applyTree(root)
            TvFocus.chainVisible(root)
        } else {
            val scroll = ScrollView(this).apply {
                isFillViewport = true
                setBackgroundColor(Theme.BACKGROUND)
                addView(root, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ))
            }
            SystemBars.inset(scroll)
            setContentView(scroll)
            TvFocus.applyTree(scroll)
            TvFocus.chainVisible(scroll)
        }
    }

    /**
     * CrossDesk 风格首页「最近连接」：最多展示最近成功投屏的 3 台设备，整卡一键直连。
     * 只读取真正出过首帧的历史，失败尝试不会污染入口；离线时由发送端页面继续等待发现。
     */
    private fun buildRecentConnections(): LinearLayout? {
        val history = DeviceStore(this).connectionHistory().all()
            .sortedByDescending { it.lastConnectedAt }
            .take(3)
        recentTargets = history
        recentStatus.reset(history.map { it.fingerprint })
        recentStatusBadges.clear()
        recentCards.clear()
        if (history.isEmpty()) return null
        val isTv = TvFocus.isTvMode(this)
        val section = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(this).apply {
            text = "最近连接"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.TEXT_PRIMARY)
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(TextView(this).apply {
            text = "一键直连"
            textSize = FocusPolicy.bodySp(isTv)
            setTextColor(Theme.ACCENT)
        })
        section.addView(header, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { bottomMargin = Theme.dp(this@MainActivity, Theme.SPACE_SM_DP) })
        for (target in history) {
            section.addView(recentConnectionCard(target), LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = Theme.dp(this@MainActivity, Theme.SPACE_SM_DP) })
        }
        return section
    }

    private fun recentConnectionCard(target: RecentTargets.Target): LinearLayout {
        val whenText = historyTimeText(target.lastConnectedAt)
        val initialStatus = recentStatus.stateOf(target.fingerprint)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = Theme.dp(this@MainActivity, 64)
            setPadding(
                Theme.dp(this@MainActivity, Theme.SPACE_MD_DP),
                Theme.dp(this@MainActivity, Theme.SPACE_SM_DP),
                Theme.dp(this@MainActivity, Theme.SPACE_MD_DP),
                Theme.dp(this@MainActivity, Theme.SPACE_SM_DP),
            )
            isClickable = true
            isFocusable = true
            tag = "recent-connect-${target.fingerprint}"
            setOnClickListener {
                startActivity(
                    Intent(this@MainActivity, SenderActivity::class.java)
                        .putExtra(SenderActivity.EXTRA_CONNECT_FINGERPRINT, target.fingerprint),
                )
            }
            A11y.describe(
                this,
                "一键连接 ${target.name}，${RecentConnectionStatus.a11yLabel(initialStatus)}，上次连接 $whenText",
            )
        }
        UiKit.surface(card, color = Theme.component.cardBackground, elevationDp = 1)
        recentCards[target.fingerprint] = card
        card.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = target.name
                    textSize = Theme.PHONE_BUTTON_DENSE_SP
                    setTextColor(Theme.TEXT_PRIMARY)
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                val badge = recentStatusBadge(target.fingerprint, initialStatus)
                recentStatusBadges[target.fingerprint] = badge
                addView(badge, LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = Theme.dp(this@MainActivity, Theme.SPACE_SM_DP) })
            })
            addView(TextView(this@MainActivity).apply {
                text = "上次连接 · $whenText"
                textSize = Theme.PHONE_BODY_SP
                setTextColor(StatusColors.offlineText())
                maxLines = 1
            })
        })
        card.addView(TextView(this).apply {
            text = "一键连接"
            textSize = Theme.PHONE_BUTTON_COMPACT_SP
            setTextColor(Theme.ACCENT)
            gravity = Gravity.CENTER
            setPadding(
                Theme.dp(this@MainActivity, Theme.SPACE_SM_DP),
                Theme.dp(this@MainActivity, Theme.SPACE_XS_DP),
                Theme.dp(this@MainActivity, Theme.SPACE_SM_DP),
                Theme.dp(this@MainActivity, Theme.SPACE_XS_DP),
            )
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = Theme.dp(this@MainActivity, Theme.RADIUS_DIALOG_DP).toFloat()
                setColor(Theme.component.tagProtocolBg)
            }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginStart = Theme.dp(this@MainActivity, Theme.SPACE_SM_DP) })
        return card
    }

    private fun recentStatusBadge(
        fingerprint: String,
        state: RecentConnectionStatus.State,
    ): TextView = DeviceCardTag.chip(
        this,
        DeviceCardPolicy.Tag(RecentConnectionStatus.tagKind(state), RecentConnectionStatus.label(state)),
    ).apply {
        tag = "recent-status-$fingerprint"
        A11y.decorative(this)
    }

    private fun applyRecentStatusBadge(badge: TextView, state: RecentConnectionStatus.State) {
        val kind = RecentConnectionStatus.tagKind(state)
        badge.text = RecentConnectionStatus.label(state)
        badge.setTextColor(DeviceCardTag.textColor(kind))
        (badge.background as? GradientDrawable)?.setColor(DeviceCardTag.backgroundColor(kind))
    }

    private fun renderRecentStatuses() {
        for ((fingerprint, badge) in recentStatusBadges) {
            val state = recentStatus.stateOf(fingerprint)
            applyRecentStatusBadge(badge, state)
            val target = recentTargets.firstOrNull { it.fingerprint == fingerprint } ?: continue
            recentCards[fingerprint]?.let { card ->
                A11y.describe(
                    card,
                    "一键连接 ${target.name}，${RecentConnectionStatus.a11yLabel(state)}，上次连接 ${historyTimeText(target.lastConnectedAt)}",
                )
            }
        }
    }

    internal fun onRecentDeviceFound(fingerprint: String, source: String = "default") {
        if (recentStatus.onSeen(fingerprint, source)) renderRecentStatuses()
    }

    internal fun onRecentDeviceLost(fingerprint: String, source: String = "default") {
        if (recentStatus.onLost(fingerprint, source)) renderRecentStatuses()
    }

    internal fun settleRecentStatuses() {
        if (recentStatus.settle()) renderRecentStatuses()
    }

    override fun onResume() {
        super.onResume()
        startRecentOnlineCheck()
    }

    override fun onPause() {
        stopRecentOnlineCheck()
        super.onPause()
    }

    override fun onDestroy() {
        stopRecentOnlineCheck()
        super.onDestroy()
    }

    /**
     * 首页最近连接只看「现在是否在线」，不沿用历史记录里的旧结论：
     * 与发送端共用 NSD 组播 + UDP 广播/定向探测，命中即在线，发现窗口结束仍未命中则显示离线。
     */
    private fun startRecentOnlineCheck() {
        if (recentTargets.isEmpty()) return
        stopRecentOnlineCheck()
        val generation = ++recentCheckGeneration
        val current = { !isFinishing && !isDestroyed && generation == recentCheckGeneration }
        recentStatus.reset(recentTargets.map { it.fingerprint })
        renderRecentStatuses()
        val probeCache = RecentTargets(ttlMillis = Long.MAX_VALUE)
        val now = System.currentTimeMillis()
        for (target in recentTargets) {
            probeCache.record(target.fingerprint, target.name, target.host, target.port, now)
        }
        val browser = ServiceBrowser(
            this,
            onFound = { service ->
                runOnUiThread {
                    if (current()) onRecentDeviceFound(service.fingerprint, "nsd")
                }
            },
            onLost = { fingerprint ->
                runOnUiThread {
                    if (current()) onRecentDeviceLost(fingerprint, "nsd")
                }
            },
        )
        val scanner = ProbeScanner(
            transport = UdpProbeTransport(),
            sink = object : ProbeScanner.Sink {
                override fun onDevice(
                    fingerprint: String,
                    name: String,
                    host: String,
                    port: Int,
                    protocols: List<String>,
                ) {
                    runOnUiThread {
                        if (current()) onRecentDeviceFound(fingerprint, "udp")
                    }
                }

                override fun onLost(fingerprint: String) {
                    runOnUiThread {
                        if (current()) onRecentDeviceLost(fingerprint, "udp")
                    }
                }

                override fun onNotice(text: String) = Unit

                override fun onChanged() = Unit
            },
            recent = probeCache,
            interfaces = { ProbeResponder.localInterfaces() },
            senderName = "AirMirror",
            selfFingerprint = DeviceStore(this).deviceId(),
        )
        recentBrowser = browser
        recentScanner = scanner
        browser.start()
        scanner.start()
        mainHandler.postDelayed(recentSettle, RECENT_STATUS_SETTLE_MS)
    }

    private fun stopRecentOnlineCheck() {
        recentCheckGeneration++
        mainHandler.removeCallbacks(recentSettle)
        recentBrowser?.stop()
        recentBrowser = null
        recentScanner?.stop()
        recentScanner = null
    }

    private val dayFormat = SimpleDateFormat("yyyyMMdd", Locale.getDefault())
    private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    private val dateTimeFormat = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())

    private fun historyTimeText(at: Long): String {
        if (at <= 0L) return "最近"
        val now = System.currentTimeMillis()
        // 时钟回拨或异常未来时间按“现在”显示，避免出现“明天/跨年”之类的伪文案。
        val safeAt = at.coerceAtMost(now)
        return if (dayFormat.format(Date(now)) == dayFormat.format(Date(safeAt))) "今天 ${timeFormat.format(Date(safeAt))}"
        else dateTimeFormat.format(Date(safeAt))
    }

    private companion object {
        /** 与发现阶梯三轮窗口接近，足够局域网设备应答，又不让离线标拖太久。 */
        const val RECENT_STATUS_SETTLE_MS = 3_000L

        const val PRIVACY_NOTE =
            "投屏内容只在本次会话内使用，不保存画面、文件名与地址。\n\n" +
                "崩溃日志默认关闭；开启后仅在本机记录崩溃堆栈与设备型号，不含画面、文件名和地址，不上传，7 天后自动清除。\n\n" +
                "设备标识与已授权设备只存在本机，卸载即由系统清除，且不允许备份导出。\n\n" +
                "不要求登录，不采集手机号、位置与通讯录。"
    }
}
