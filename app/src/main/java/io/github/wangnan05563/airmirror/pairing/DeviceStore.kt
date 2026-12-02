package io.github.wangnan05563.airmirror.pairing

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import io.github.wangnan05563.airmirror.device.DisplayMode
import io.github.wangnan05563.airmirror.device.QualityTier
import io.github.wangnan05563.airmirror.protocol.DeviceIdentity
import io.github.wangnan05563.airmirror.util.Onboarding
import java.util.UUID

/**
 * 授权状态的落盘：设备标识、可信列表快照与「5 秒无操作自动允许」开关。
 * 只存这三样，画面、文件名与 URL 一律不留（PRD 14.4「不保存画面/文件名/URL」）。
 */
class DeviceStore(
    context: Context,
    /** T06832：PIN 快照的落盘加解密。默认走 AndroidKeyStore 不可导出密钥，测试可注入固定密钥。 */
    private val pinVault: PinVault = PinVault.androidKeystore(),
) {
    private val prefs: SharedPreferences = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** 接收端与发送端各自的长期身份，装好后第一次生成，之后重装才变。 */
    fun deviceId(): String {
        val stored = prefs.getString(KEY_ID, null)
        if (!stored.isNullOrEmpty()) return stored
        val fresh = "am-" + UUID.randomUUID().toString().replace("-", "").take(16)
        prefs.edit().putString(KEY_ID, fresh).apply()
        return fresh
    }

    /**
     * 发送端长期身份密钥（T06827）：第一次用到时生成，之后重装才变，与 [deviceId] 同生命周期。
     * 接收端只见过公钥；私钥留在本机应用私有目录里。它保护的是「这台设备是谁」而不是画面内容，
     * 拿到它的进程本来也已能读到可信列表与 deviceId，因此不额外上 Keystore——
     * 上 Keystore 会让备份恢复后 deviceId 还在、密钥却换了，等于把所有已信任设备打回未锚定。
     */
    fun deviceIdentity(): DeviceIdentity.Key {
        val stored = prefs.getString(KEY_DEV_KEY, null)
        if (!stored.isNullOrEmpty()) {
            val parts = stored.split(':')
            val priv = parts.getOrNull(0)?.let { DeviceIdentity.fromHex(it) }
            val pub = parts.getOrNull(1)?.let { DeviceIdentity.fromHex(it) }
            if (priv != null && pub != null) return DeviceIdentity.Key(priv, pub)
        }
        val fresh = DeviceIdentity.generate()
        prefs.edit()
            .putString(KEY_DEV_KEY, DeviceIdentity.toHex(fresh.privatePkcs8) + ":" + DeviceIdentity.toHex(fresh.publicSpki))
            .commit()
        return fresh
    }

    /** 接收端与发送端共用这一份身份：大屏把公钥记进可信列表时也用它认自己。 */
    fun devicePublicKeyHex(): String = DeviceIdentity.toHex(deviceIdentity().publicSpki)

    fun trustedSnapshot(): String = prefs.getString(KEY_TRUSTED, "").orEmpty()

    fun saveTrustedSnapshot(snapshot: String) {
        prefs.edit().putString(KEY_TRUSTED, snapshot).apply()
    }

    /** 最近连过的接收端（设备名 + 局域网地址 + 端口），供 FS-07 缓存展示与直连降级探测使用。 */
    fun recentTargets(): String = prefs.getString(KEY_RECENT, "").orEmpty()

    fun saveRecentTargets(snapshot: String) {
        prefs.edit().putString(KEY_RECENT, snapshot).apply()
    }

    /** T06105：上次真正出过首帧的电视；自动选中只认这一份记录，不把失败尝试当成功。 */
    fun lastCastTarget(): LastCastTarget.Record? = LastCastTarget.decode(prefs.getString(KEY_LAST_CAST, "").orEmpty())

    fun saveLastCastTarget(record: LastCastTarget.Record) {
        prefs.edit().putString(KEY_LAST_CAST, LastCastTarget.encode(record)).apply()
    }

    fun deviceName(fallback: String): String = prefs.getString(KEY_NAME, null) ?: fallback

    fun saveDeviceName(name: String) {
        prefs.edit().putString(KEY_NAME, name).apply()
    }

    /**
     * 首次启动标记（PRD §1.2 三步引导）：未跑过引导时为 true，引导结束（含全部跳过）后置 false。
     * 仅控制是否弹引导页，不影响任何功能开关。
     */
    fun firstLaunch(): Boolean = prefs.getBoolean(KEY_FIRST_LAUNCH, true)

    fun setFirstLaunch(done: Boolean) {
        // 引导结束会立即改 UI；用 commit 而不是 apply，保证随后读到的就是新值，
        // 避免同一进程内调用方/测试在磁盘队列落地前读到旧标记。
        prefs.edit().putBoolean(KEY_FIRST_LAUNCH, done).commit()
    }

    /**
     * 确保落盘里有一份默认设备名：没有时才按 PRD §1.2 生成「机型 + 随机两位」（机型为空/杂乱时回落「电视 + 随机两位」）
     * 并落盘。随机后缀只在第一次生成时取一次，落盘后稳定，避免每次进程启动都换名。
     * 在 [io.github.wangnan05563.airmirror.receiver.ReceiverHost.get] 里调用，
     * 因此无论接收端从 Activity 还是开机自启 Service 进入，默认名都会先就位。
     */
    fun ensureDefaultDeviceName(): String {
        val existing = prefs.getString(KEY_NAME, null)
        if (!existing.isNullOrEmpty()) return existing
        val fresh = Onboarding.defaultDeviceName(Build.MODEL)
        prefs.edit().putString(KEY_NAME, fresh).apply()
        return fresh
    }

    /** 首次连接自动允许：仅对递过有效凭据的会话有意义；无凭据会话一律由大屏显式确认（T04496 裁决），故该开关当前不影响匿名发现的确认方式。 */
    fun autoAllowEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_ALLOW, true)

    fun saveAutoAllowEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_ALLOW, enabled).apply()
    }

    /** P2A 被控总开关，默认关闭（PRD FR-14：每次会话都确认，总开关也必须显式开启）。 */
    fun controlEnabled(): Boolean = prefs.getBoolean(KEY_CONTROL_ENABLED, false)

    fun saveControlEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_CONTROL_ENABLED, enabled).apply()
    }

    /**
     * 明文兼容开关（T06828），默认关闭：老发送端不交换临时公钥，整段会话既不加密、AUTH 里的投屏码
     * 也走明文——同网段抓一次包就能同时拿到码和画面。要接老版本时由用户在大屏显式打开，
     * 每一次命中都会留一行告警，不静默降级。
     */
    fun plainLegacyEnabled(): Boolean = prefs.getBoolean(KEY_PLAIN_LEGACY, false)

    fun savePlainLegacyEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PLAIN_LEGACY, enabled).apply()
    }

    /** 访问控制模式（T06113）：默认「每次确认」，T06114 读取同一份值接入 PIN。 */
    fun accessMode(): AccessMode =
        AccessMode.parse(prefs.getString(KEY_ACCESS_MODE, null))

    fun saveAccessMode(mode: AccessMode) {
        prefs.edit().putString(KEY_ACCESS_MODE, mode.name).apply()
    }

    /**
     * T06832：PIN 快照落盘后只剩密文。读不到密文时才回退看 v1 明文（老版本升级上来的机器），
     * 下一次 persist 会自动改写成 v2 密文并把明文键清掉。
     */
    fun pinState(): String {
        val sealed = prefs.getString(KEY_PIN_STATE_V2, "").orEmpty()
        pinVault.open(sealed)?.let { return it }
        val legacy = prefs.getString(KEY_PIN_STATE, "").orEmpty()
        // 迁移：老机器上的明文快照一被读到就改写成密文，并清掉明文键，不等下一次写。
        if (legacy.isNotEmpty()) savePinState(legacy)
        return legacy
    }

    fun savePinState(snapshot: String) {
        if (snapshot.isEmpty()) {
            // 空快照 = 清空（测试与「换新 PIN 前重置」都走这条），不能只当加密失败。
            prefs.edit().remove(KEY_PIN_STATE_V2).remove(KEY_PIN_STATE).apply()
            return
        }
        val sealed = pinVault.seal(snapshot)
        if (sealed.isEmpty()) return
        prefs.edit()
            .putString(KEY_PIN_STATE_V2, sealed)
            .remove(KEY_PIN_STATE)
            .apply()
    }

    /** 显示模式按设备持久化，重启后保持（PRD FS-08 验收「设置持久」）。 */
    fun displayMode(): DisplayMode =
        DisplayMode.parse(prefs.getString(KEY_DISPLAY_MODE, null))

    fun saveDisplayMode(mode: DisplayMode) {
        prefs.edit().putString(KEY_DISPLAY_MODE, mode.name).apply()
    }

    fun followRotation(): Boolean = prefs.getBoolean(KEY_FOLLOW_ROTATION, true)

    fun saveFollowRotation(follow: Boolean) {
        prefs.edit().putBoolean(KEY_FOLLOW_ROTATION, follow).apply()
    }

    fun portraitLabel(): Boolean = prefs.getBoolean(KEY_PORTRAIT_LABEL, true)

    fun savePortraitLabel(show: Boolean) {
        prefs.edit().putBoolean(KEY_PORTRAIT_LABEL, show).apply()
    }

    /** 开机自启默认开启（PRD FS-13）；系统拦截时降级为「从应用列表手动打开」。 */
    fun autoStartEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_START, true)

    fun saveAutoStartEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_START, enabled).apply()
    }

    /** 镜像是否带声音，默认开启（PRD FS-01 参数「音频：开启/关闭（默认开启）」）。 */
    fun mirrorAudioEnabled(): Boolean = prefs.getBoolean(KEY_MIRROR_AUDIO, true)

    fun saveMirrorAudioEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MIRROR_AUDIO, enabled).apply()
    }

    /**
     * 画质档位锁定（PRD FS-05「手动锁定」）：null 表示自动升降档。
     * 认不出的落盘值一律按自动处理——宁可自动降档，也不要锁在一个已被四道门判不可达的档上。
     */
    fun qualityLock(): QualityTier? {
        val stored = prefs.getString(KEY_QUALITY_LOCK, null)
        if (stored.isNullOrEmpty() || stored == AUTO) return null
        return QualityTier.entries.firstOrNull { it.name == stored && it.isUsable }
    }

    fun saveQualityLock(tier: QualityTier?) {
        prefs.edit().putString(KEY_QUALITY_LOCK, tier?.name ?: AUTO).apply()
    }

    /** 画面标识（PRD FS-05「默认不显示画质信息；用户可开启角标」），默认关。 */
    fun qualityBadgeEnabled(): Boolean = prefs.getBoolean(KEY_QUALITY_BADGE, false)

    fun saveQualityBadgeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_QUALITY_BADGE, enabled).apply()
    }

    /** TV 画质/延迟 HUD（REQ-018）：只读浮层，默认关闭；不改变采集链路与投屏协议。 */
    fun perfHudEnabled(): Boolean = prefs.getBoolean(KEY_PERF_HUD, false)

    fun savePerfHudEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PERF_HUD, enabled).apply()
    }

    /**
     * 是否已经向系统为这项权限发起过申请。必须落盘：`shouldShowRequestPermissionRationale` 在
     * 「从未问过」与「已被不再询问」两种情况下都返回 false，只有这份记录能把它们分开；
     * 放在内存里会在进程重启后失效，于是永久拒绝的用户又会被弹一次假装还能申请的框。
     */
    fun permissionAsked(key: String): Boolean = prefs.getBoolean(KEY_PERMISSION_ASKED + key, false)

    fun savePermissionAsked(key: String) {
        prefs.edit().putBoolean(KEY_PERMISSION_ASKED + key, true).apply()
    }

    /**
     * 跨网信令端点（PRD FS-04）。空串表示未配置，跨网整体关闭——
     * 不填一个默认公网地址，是因为信令服务由部署方决定，写死等于把用户数据送给一个他不知情的第三方。
     */
    fun signalingUrl(): String = prefs.getString(KEY_SIGNALING, "").orEmpty()

    fun saveSignalingUrl(url: String) {
        prefs.edit()
            .putString(KEY_SIGNALING, io.github.wangnan05563.airmirror.crossnet.SignalingSettings.normalize(url))
            .apply()
    }

    /** NAT 映射探测用的 STUN 服务器；给一个国内可达的默认值，用户不填也能拿到 SRFLX 候选。 */
    fun stunHost(): String = prefs.getString(KEY_STUN, DEFAULT_STUN_HOST).orEmpty()

    fun saveStunHost(host: String) {
        prefs.edit().putString(KEY_STUN, host.trim()).apply()
    }

    private companion object {
        const val FILE = "airmirror-pairing"
        const val KEY_ID = "device_id"
        const val KEY_TRUSTED = "trusted"
        const val KEY_RECENT = "recent_targets"
        const val KEY_LAST_CAST = "last_cast_target"
        const val KEY_NAME = "device_name"
        const val KEY_DEV_KEY = "device_identity_key"
        const val KEY_FIRST_LAUNCH = "first_launch"
        const val KEY_AUTO_ALLOW = "auto_allow"
        const val KEY_DISPLAY_MODE = "display_mode"
        const val KEY_ACCESS_MODE = "access_mode"
        const val KEY_CONTROL_ENABLED = "control_enabled"
        const val KEY_PLAIN_LEGACY = "plain_legacy"
        const val KEY_PIN_STATE = "pin_state_v1"
        const val KEY_PIN_STATE_V2 = "pin_state_v2"
        const val KEY_FOLLOW_ROTATION = "follow_rotation"
        const val KEY_PORTRAIT_LABEL = "portrait_label"
        const val KEY_AUTO_START = "auto_start"
        const val KEY_MIRROR_AUDIO = "mirror_audio"
        const val KEY_QUALITY_LOCK = "quality_lock"
        const val KEY_QUALITY_BADGE = "quality_badge"
        const val KEY_PERF_HUD = "perf_hud"
        const val KEY_PERMISSION_ASKED = "permission_asked_"
        const val KEY_SIGNALING = "signaling_url"
        const val KEY_STUN = "stun_host"
        const val AUTO = "auto"
        const val DEFAULT_STUN_HOST = "stun.qq.com"
    }
}
