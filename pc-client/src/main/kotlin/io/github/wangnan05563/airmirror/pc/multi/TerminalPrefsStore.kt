package io.github.wangnan05563.airmirror.pc.multi

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.StandardCopyOption

/** 持久化的设备池偏好：只保存布局、别名、顺序与画质偏好，不保存令牌 / 授权 / 会话等敏感或临时状态。 */
data class TerminalPrefs(
    val layout: LayoutMode = LayoutMode.GRID_2X2,
    val order: List<String> = emptyList(),
    val aliases: Map<String, String> = emptyMap(),
    val qualityPriority: QualityPriority = QualityPriority.QUALITY,
)

/**
 * `%APPDATA%\AirMirror\terminals.json` 的读写（PRD §6.3）。
 * 手写极简 JSON 读写，避免为了几项展示偏好引入序列化依赖；文件损坏时回退默认值而不是阻断启动。
 */
class TerminalPrefsStore(private val file: Path) {
    constructor() : this(defaultFile())

    private val lock = Any()

    fun load(): TerminalPrefs = synchronized(lock) {
        if (!Files.exists(file)) return TerminalPrefs()
        val text = runCatching { Files.readString(file, Charsets.UTF_8) }.getOrNull() ?: return TerminalPrefs()
        runCatching { parse(text) }.getOrDefault(TerminalPrefs())
    }

    fun save(prefs: TerminalPrefs) {
        synchronized(lock) {
            runCatching {
                file.toAbsolutePath().parent?.let { Files.createDirectories(it) }
                val json = render(prefs)
                val tmp = file.resolveSibling(file.fileName.toString() + ".tmp")
                Files.writeString(tmp, json, Charsets.UTF_8)
                runCatching { Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING) }
                    .onFailure {
                        Files.writeString(file, json, Charsets.UTF_8)
                        runCatching { Files.deleteIfExists(tmp) }
                    }
            }
        }
    }

    private fun render(prefs: TerminalPrefs): String = buildString {
        append("{\n")
        append("  \"version\": 1,\n")
        append("  \"layout\": \"").append(prefs.layout.name).append("\",\n")
        append("  \"qualityPriority\": \"").append(prefs.qualityPriority.name).append("\",\n")
        append("  \"entries\": [")
        val ordered = prefs.order.distinct()
        ordered.forEachIndexed { index, id ->
            if (index > 0) append(',')
            append("\n    {\"deviceId\": \"").append(escape(id))
                .append("\", \"alias\": \"").append(escape(prefs.aliases[id].orEmpty()))
                .append("\", \"order\": ").append(index).append("}")
        }
        prefs.aliases.forEach { (id, alias) ->
            if (id !in ordered) {
                if (ordered.isNotEmpty()) append(',')
                append("\n    {\"deviceId\": \"").append(escape(id))
                    .append("\", \"alias\": \"").append(escape(alias))
                    .append("\", \"order\": ").append(ordered.size).append("}")
            }
        }
        if (ordered.isNotEmpty() || prefs.aliases.isNotEmpty()) append('\n')
        append("  ]\n}\n")
    }

    private fun parse(text: String): TerminalPrefs {
        val layout = Regex("\"layout\"\\s*:\\s*\"([A-Za-z0-9_]+)\"")
            .find(text)?.groupValues?.get(1)
            ?.let { runCatching { LayoutMode.valueOf(it) }.getOrNull() }
            ?: LayoutMode.GRID_2X2
        val qualityPriority = Regex("\"qualityPriority\"\\s*:\\s*\"([A-Za-z0-9_]+)\"")
            .find(text)?.groupValues?.get(1)
            ?.let { runCatching { QualityPriority.valueOf(it) }.getOrNull() }
            ?: QualityPriority.QUALITY
        val entriesIdx = text.indexOf("\"entries\"")
        if (entriesIdx < 0) return TerminalPrefs(layout = layout, qualityPriority = qualityPriority)
        val arrayStart = text.indexOf('[', entriesIdx).takeIf { it >= 0 }
            ?: return TerminalPrefs(layout = layout, qualityPriority = qualityPriority)
        val arrayEnd = text.lastIndexOf(']').takeIf { it > arrayStart }
            ?: return TerminalPrefs(layout = layout, qualityPriority = qualityPriority)
        val body = text.substring(arrayStart + 1, arrayEnd)
        data class Row(val id: String, val alias: String, val order: Int)

        val rows = Regex("\\{([^{}]*)\\}")
            .findAll(body)
            .mapNotNull { m ->
                val obj = m.groupValues[1]
                val id = stringField(obj, "deviceId") ?: return@mapNotNull null
                val alias = stringField(obj, "alias").orEmpty()
                val order = Regex("\"order\"\\s*:\\s*(\\d+)").find(obj)?.groupValues?.get(1)?.toIntOrNull() ?: Int.MAX_VALUE
                Row(id, alias, order)
            }
            .sortedBy { it.order }
            .toList()
        val aliases = rows.mapNotNull { row -> row.alias.takeIf { it.isNotBlank() }?.let { row.id to it } }.toMap()
        return TerminalPrefs(layout = layout, order = rows.map { it.id }, aliases = aliases, qualityPriority = qualityPriority)
    }

    private fun stringField(obj: String, name: String): String? =
        Regex("\"$name\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").find(obj)?.groupValues?.get(1)?.let(::unescape)

    private fun escape(value: String): String = buildString {
        for (ch in value) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> append(ch)
            }
        }
    }

    private fun unescape(value: String): String = buildString {
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch != '\\' || i == value.length - 1) {
                append(ch)
                i++
                continue
            }
            when (val next = value[i + 1]) {
                'n' -> { append('\n'); i += 2 }
                'r' -> { append('\r'); i += 2 }
                't' -> { append('\t'); i += 2 }
                '"' -> { append('"'); i += 2 }
                '\\' -> { append('\\'); i += 2 }
                'u' -> {
                    val hex = if (i + 6 <= value.length) value.substring(i + 2, i + 6) else ""
                    val code = hex.toIntOrNull(16)
                    if (code != null) { append(code.toChar()); i += 6 } else { append(next); i += 2 }
                }
                else -> { append(next); i += 2 }
            }
        }
    }

    companion object {
        fun defaultFile(): Path {
            val appData = System.getenv("APPDATA")
            val base = if (!appData.isNullOrBlank()) {
                Paths.get(appData, "AirMirror")
            } else {
                Paths.get(System.getProperty("user.home"), ".airmirror")
            }
            return base.resolve("terminals.json")
        }
    }
}