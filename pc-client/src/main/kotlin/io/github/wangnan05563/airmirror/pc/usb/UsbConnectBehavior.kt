package io.github.wangnan05563.airmirror.pc.usb

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * T09278：检测到通过 USB 连接的 Android 设备时的行为。
 *
 * [key] 是持久化文件 `connect_behavior` 的枚举值，与设置界面口径一一对应，不要随意改名。
 */
enum class UsbConnectBehavior(val key: String, val label: String, val detail: String) {
    AUTO_CAST(
        "auto_cast",
        "自动投屏",
        "检测到可投屏的 Android 设备后自动建立 USB 通道并拉起手机投屏（手机端仍需点「立即开始」确认录屏）",
    ),
    MANUAL_CONFIRM(
        "manual_confirm",
        "手动确认",
        "检测到设备后在主界面显示「开始 USB 投屏」，由你点击后再建立通道并拉起投屏",
    ),
    FILE_ONLY(
        "file_only",
        "仅文件传输",
        "只把设备当作普通 USB 设备，不建立投屏通道（可用于文件传输）",
    ),
    ;

    companion object {
        fun fromKey(raw: String?): UsbConnectBehavior? {
            val key = raw?.trim() ?: return null
            return entries.firstOrNull { it.key == key }
        }

        /** 命令行 `--usb auto|manual|file` 解析；非法值返回 null。 */
        fun fromCli(raw: String?): UsbConnectBehavior? = when (raw?.trim()?.lowercase()) {
            "auto", "auto_cast", "1" -> AUTO_CAST
            "manual", "manual_confirm" -> MANUAL_CONFIRM
            "file", "file_only" -> FILE_ONLY
            else -> null
        }
    }
}

/** USB 连接行为配置；默认「手动确认」，不替用户擅自拉起手机录屏。 */
data class UsbConnectionPreferences(
    val behavior: UsbConnectBehavior = UsbConnectBehavior.MANUAL_CONFIRM,
)

/**
 * `%APPDATA%\AirMirror\usb-connect.properties` 的读写，与关闭行为、首启向导、配对记录同目录。
 * 读取失败（缺文件、字段缺失、非法枚举值）一律回落默认值；写入走「临时文件 + 原子替换」。
 */
class UsbConnectionPreferenceStore(private val file: Path = defaultPath()) {
    private val lock = Any()

    fun load(): UsbConnectionPreferences = synchronized(lock) {
        if (!Files.isRegularFile(file)) return UsbConnectionPreferences()
        val props = Properties()
        runCatching {
            Files.newBufferedReader(file, Charsets.UTF_8).use { props.load(it) }
        }.getOrNull() ?: return UsbConnectionPreferences()
        val behavior = UsbConnectBehavior.fromKey(props.getProperty(KEY_BEHAVIOR)) ?: UsbConnectBehavior.MANUAL_CONFIRM
        UsbConnectionPreferences(behavior)
    }

    fun save(preferences: UsbConnectionPreferences): UsbConnectionPreferences = synchronized(lock) {
        runCatching {
            file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            val props = Properties()
            props.setProperty(KEY_BEHAVIOR, preferences.behavior.key)
            val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
            Files.newBufferedWriter(temp, Charsets.UTF_8).use {
                props.store(it, "AirMirror PC USB connection behavior")
            }
            runCatching {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.onFailure {
                Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING)
            }
        }
        preferences
    }

    companion object {
        const val KEY_BEHAVIOR = "connect_behavior"

        fun defaultPath(): Path = Paths.get(
            System.getenv("APPDATA") ?: System.getProperty("user.home"),
            "AirMirror",
            "usb-connect.properties",
        )
    }
}

/** 设置界面与 USB 宿主控制器共用同一份行为配置：改完立即生效并落盘。 */
class UsbConnectionSettingsController(
    private val store: UsbConnectionPreferenceStore = UsbConnectionPreferenceStore(),
) {
    private val lock = Any()

    @Volatile
    private var current: UsbConnectionPreferences = store.load()

    fun current(): UsbConnectionPreferences = current

    fun behavior(): UsbConnectBehavior = current.behavior

    fun setBehavior(behavior: UsbConnectBehavior): UsbConnectionPreferences = synchronized(lock) {
        if (current.behavior != behavior) {
            current = store.save(UsbConnectionPreferences(behavior))
        }
        current
    }
}