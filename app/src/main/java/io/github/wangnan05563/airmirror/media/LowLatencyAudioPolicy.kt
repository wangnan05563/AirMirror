package io.github.wangnan05563.airmirror.media

import android.os.Build
import java.security.MessageDigest
import java.util.Locale

/**
 * T07247：低延迟 AudioTrack 的设备白名单。
 *
 * 背景：T07246 在 A 档真机上跑完两档各 10 分钟，低延迟档 `钟领先发声` 从 150ms
 * 压到 22ms，但 `underrunCount` 是默认档的 3.3 倍（345 vs 104），`对耳` 最大 461ms。
 * 按 T07194 边界，低延迟不能无条件作为生产默认。
 *
 * 口径：只有通过 10 分钟、1080p30、双档 A/B 且低延迟档欠载不高于默认档 1.5 倍的机型，
 * 才把它的设备键加入 [ALLOWLIST]；白名单外一律走普通 AudioTrack。
 *
 * 设备键只用 `manufacturer|model|device` 的 SHA-256 前 8 字节（16 位十六进制），
 * 不在代码/日志里记录原始机型、序列号、局域网地址，符合 SLO §04 的脱敏口径。
 * 不能用 `Build.SERIAL`/ANDROID_ID：前者需要权限且会变，后者不是稳定的机型维度。
 */
internal object LowLatencyAudioPolicy {

    private val KEY_PATTERN = Regex("^[0-9a-f]{16}$")

    /**
     * 当前没有机型通过 T07247 的复测门槛，因此白名单为空，所有设备先回退普通 AudioTrack。
     * 后续新增条目必须同时留下 10 分钟 A/B 证据，不能凭单次短会话说“听感正常”。
     */
    private val ALLOWLIST: Set<String> = normalizeAllowlist(emptySet())

    /** 设备键只算一次；异常时返回 unknown，日志和策略都不应阻断音频初始化。 */
    private val cachedDeviceKey: String by lazy {
        runCatching { deviceKey(Build.MANUFACTURER, Build.MODEL, Build.DEVICE) }
            .getOrDefault("unknown")
    }

    /** 生产路径的唯一入口：API 26+ 且设备键在白名单内才请求低延迟。 */
    fun isEnabledForCurrentDevice(): Boolean {
        // 空白名单是当前产品口径，提前返回既避免无谓哈希，也避免初始化异常扩大。
        if (ALLOWLIST.isEmpty()) return false
        return isEnabledFor(
            key = cachedDeviceKey,
            sdk = Build.VERSION.SDK_INT,
            allowlist = ALLOWLIST,
        )
    }

    /** 纯函数入口，便于 JVM 单测；[allowlist] 只传测试用的假键。 */
    internal fun isEnabledFor(key: String, sdk: Int, allowlist: Set<String>): Boolean =
        sdk >= Build.VERSION_CODES.O && key in allowlist

    /** 当前设备的脱敏键；日志只允许打印前 8 位。 */
    fun currentDeviceKey(): String = cachedDeviceKey

    /** 统一大小写/空白并丢掉非法键，避免手填白名单时静默命中失败。 */
    internal fun normalizeAllowlist(keys: Set<String>): Set<String> =
        keys.mapNotNull { raw ->
            raw.trim().lowercase(Locale.ROOT).takeIf { it.matches(KEY_PATTERN) }
        }.toSet()

    internal fun deviceKey(manufacturer: String?, model: String?, device: String?): String {
        val raw = listOf(manufacturer, model, device)
            .joinToString("|") { it.orEmpty().trim().lowercase(Locale.ROOT) }
        val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        return digest.take(8).joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 0xff) }
    }
}
