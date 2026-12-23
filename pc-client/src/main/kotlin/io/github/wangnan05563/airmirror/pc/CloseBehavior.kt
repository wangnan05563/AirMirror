package io.github.wangnan05563.airmirror.pc

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption
import java.util.Properties

/**
 * T09230：点击主窗口关闭按钮时的行为。
 * [key] 是持久化文件 `close_action` 的枚举值，与需求口径一一对应，不要随意改名。
 */
enum class CloseAction(val key: String, val label: String) {
    MINIMIZE_TO_TRAY("minimize_to_tray", "最小化到托盘"),
    EXIT_APP("exit_app", "直接关闭应用"),
    ;

    companion object {
        fun fromKey(raw: String?): CloseAction? {
            val key = raw?.trim() ?: return null
            return entries.firstOrNull { it.key == key }
        }
    }
}

/**
 * 关闭行为配置。
 * 首次运行默认 [CloseAction.MINIMIZE_TO_TRAY] + `rememberChoice = false`：
 * 没记住选择时点关闭先弹窗询问，不替用户做决定。
 */
data class ClosePreferences(
    val closeAction: CloseAction = CloseAction.MINIMIZE_TO_TRAY,
    val rememberChoice: Boolean = false,
)

/** 关闭询问框的一次选择结果：动作 + 是否勾选「记住此选择」。 */
data class CloseChoice(val action: CloseAction, val remember: Boolean)

/** 点击关闭按钮后的处置：直接执行已记住的动作，或先弹窗询问。 */
sealed interface CloseDecision {
    data class Execute(val action: CloseAction) : CloseDecision
    data object Ask : CloseDecision
}

object CloseBehavior {
    fun decide(preferences: ClosePreferences): CloseDecision =
        if (preferences.rememberChoice) CloseDecision.Execute(preferences.closeAction) else CloseDecision.Ask

    /**
     * 询问框返回后的新配置：只有勾选「记住」才改配置并落盘；
     * 未勾选只执行本次动作，配置保持原样，下次关闭仍会弹窗。
     */
    fun afterChoice(current: ClosePreferences, choice: CloseChoice): ClosePreferences =
        if (choice.remember) ClosePreferences(closeAction = choice.action, rememberChoice = true) else current
}

/**
 * `%APPDATA%\AirMirror\close-behavior.properties` 的读写，与首启向导、配对记录同目录。
 *
 * 读失败（缺文件、字段缺失、非法枚举值）一律回落默认值，配置损坏不能阻断启动；
 * 写入走「同目录临时文件 + 原子替换」，同实例内用锁串行化，避免并发读写出现半截文件。
 */
class ClosePreferenceStore(private val file: Path = defaultPath()) {
    private val lock = Any()

    fun load(): ClosePreferences = synchronized(lock) {
        if (!Files.isRegularFile(file)) return ClosePreferences()
        val props = Properties()
        runCatching {
            Files.newBufferedReader(file, Charsets.UTF_8).use { props.load(it) }
        }.getOrNull() ?: return ClosePreferences()
        val action = CloseAction.fromKey(props.getProperty(KEY_CLOSE_ACTION)) ?: CloseAction.MINIMIZE_TO_TRAY
        val remember = props.getProperty(KEY_REMEMBER_CHOICE)?.trim()?.equals("true", ignoreCase = true) ?: false
        ClosePreferences(closeAction = action, rememberChoice = remember)
    }

    fun save(preferences: ClosePreferences): ClosePreferences = synchronized(lock) {
        runCatching {
            file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
            val props = Properties()
            props.setProperty(KEY_CLOSE_ACTION, preferences.closeAction.key)
            props.setProperty(KEY_REMEMBER_CHOICE, preferences.rememberChoice.toString())
            val temp = file.resolveSibling(file.fileName.toString() + ".tmp")
            Files.newBufferedWriter(temp, Charsets.UTF_8).use {
                props.store(it, "AirMirror PC window close behavior")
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
        const val KEY_CLOSE_ACTION = "close_action"
        const val KEY_REMEMBER_CHOICE = "remember_choice"

        fun defaultPath(): Path = Paths.get(
            System.getenv("APPDATA") ?: System.getProperty("user.home"),
            "AirMirror",
            "close-behavior.properties",
        )
    }
}

/**
 * 关闭行为的内存态 + 持久化唯一协调入口（EDT 与托盘线程共同访问）。
 *
 * - 读取走 `@Volatile` 内存快照；
 * - 写入在锁内先算新值，再原子落盘后发布到内存；
 * - 询问框、设置界面都只改这一份状态，避免「设置改了、关闭仍按旧值」。
 */
class CloseBehaviorController(
    private val store: ClosePreferenceStore = ClosePreferenceStore(),
) {
    private val lock = Any()

    @Volatile
    private var current: ClosePreferences = store.load()

    fun current(): ClosePreferences = current

    fun decide(): CloseDecision = CloseBehavior.decide(current)

    /** 询问框返回值：未勾选「记住」时只执行动作，不改内存也不落盘。 */
    fun recordChoice(choice: CloseChoice): ClosePreferences = synchronized(lock) {
        val next = CloseBehavior.afterChoice(current, choice)
        if (next != current) {
            current = store.save(next)
        }
        current
    }

    /**
     * 设置界面切换「关闭窗口行为」：立即更新内存并持久化。
     * 用户在设置里显式选过行为即视为「记住选择」，下次关闭不再弹窗。
     */
    fun setCloseAction(action: CloseAction): ClosePreferences = synchronized(lock) {
        current = store.save(ClosePreferences(closeAction = action, rememberChoice = true))
        current
    }

    /** 设置界面的「记住我的选择」独立开关：关掉后下次关闭重新弹窗。 */
    fun setRememberChoice(remember: Boolean): ClosePreferences = synchronized(lock) {
        current = store.save(current.copy(rememberChoice = remember))
        current
    }
}

/**
 * 关闭按钮的处置流程：记住选择 → 直接执行；没记住 → 询问（取消则什么都不做）→ 执行。
 *
 * 抽出来是为了让「弹窗 / 最小化到托盘 / 退出」三条外部动作可注入，
 * 场景 A（未记住 → 弹窗 → 记住最小化）、B（已记住 → 不弹窗）、C（设置改动 → 直接退出）能在单测里闭环。
 */
class CloseCoordinator(
    private val controller: CloseBehaviorController,
    private val onMinimizeToTray: () -> Unit,
    private val onExit: () -> Unit,
    private val ask: (ClosePreferences) -> CloseChoice?,
) {
    fun requestClose() {
        val action = when (val decision = controller.decide()) {
            is CloseDecision.Execute -> decision.action
            CloseDecision.Ask -> {
                val choice = ask(controller.current()) ?: return
                controller.recordChoice(choice)
                choice.action
            }
        }
        when (action) {
            CloseAction.MINIMIZE_TO_TRAY -> onMinimizeToTray()
            CloseAction.EXIT_APP -> onExit()
        }
    }
}