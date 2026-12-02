package io.github.wangnan05563.airmirror.pc.update

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * 当前 PC 版本号从哪来。
 *
 * 打包产物在包根写一个 `VERSION` 文件（`scripts/package-pc.ps1`），内容形如
 * `0.1.0-m0.20261202-003`。安装器把它原样装进 `$LOCALAPPDATA\Programs\AirMirror-PC`，
 * 便携 ZIP 解压后也在根目录，所以「从 jar 位置向上找 VERSION」对两种分发形态都成立。
 *
 * 开发态（`gradlew run`、IDE 直接跑）没有这个文件——此时返回 null，由调用方明确告知
 * 「开发运行，版本未知」，而不是拿一个假版本号去比，比出一个必然是更新的结论。
 */
object PcVersionFile {
    const val FILE_NAME = "VERSION"

    /** 系统属性优先：便于测试与将来由启动脚本注入版本，不必依赖文件布局。 */
    const val PROPERTY_NAME = "airmirror.version"

    /** jar 到包根最多差几层：`app\lib\pc-client.jar` 是 3 层（lib → app → 根）。 */
    private const val MAX_UP_LEVELS = 4

    /**
     * 依次尝试：系统属性 → 给定候选目录里的 VERSION。
     * 返回的字符串已去掉 `v` 前缀与首尾空白，保证能与 `tag_name` 直接比较。
     */
    fun resolve(propertyValue: String?, candidates: List<Path>): String? {
        propertyValue?.let { normalize(it) }?.let { return it }
        for (dir in candidates) {
            val file = dir.resolve(FILE_NAME)
            readFirstLine(file)?.let { return it }
        }
        return null
    }

    /** 读 VERSION 的首行；文件不存在、读不出或内容不像版本号时返回 null。 */
    fun readFirstLine(file: Path): String? {
        if (!Files.isRegularFile(file)) return null
        val text = runCatching {
            // 打包脚本写的是 UTF-8 无 BOM；带 BOM 的编辑器另存也不会毁掉首行（trim 掉 \uFEFF）
            Files.readAllBytes(file).toString(StandardCharsets.UTF_8)
        }.getOrNull() ?: return null
        return normalize(text.lineSequence().firstOrNull().orEmpty())
    }

    /**
     * 包的安装根目录：从 jar（或 classes 目录）向上找第一个含 VERSION 的目录。
     * 找不到就返回 null——开发态本来就没有包根。
     */
    fun appHome(codeSourceLocation: Path?, maxUpLevels: Int = MAX_UP_LEVELS): Path? {
        val start = codeSourceLocation ?: return null
        var dir = if (Files.isDirectory(start)) start else start.parent ?: return null
        repeat(maxUpLevels) {
            if (Files.isRegularFile(dir.resolve(FILE_NAME))) return dir
            dir = dir.parent ?: return null
        }
        return null
    }

    /** 运行时实际用的候选目录：包根（若能定位）+ 当前工作目录（便携版直接双击启动时的兜底）。 */
    fun defaultCandidates(): List<Path> {
        val home = appHome(codeSource())
        val workingDirectory = Paths.get("").toAbsolutePath()
        return listOfNotNull(home, workingDirectory).distinct()
    }

    fun current(): String? = resolve(System.getProperty(PROPERTY_NAME), defaultCandidates())

    private fun codeSource(): Path? = runCatching {
        val location = PcVersionFile::class.java.protectionDomain.codeSource.location
        Paths.get(location.toURI())
    }.getOrNull()

    /**
     * 归一化：去空白、去 `v` 前缀、去 BOM。
     * 版本至少含一段数字才算数——把「乱码」当成版本来比，结论必然是错的。
     */
    private fun normalize(raw: String): String? {
        val text = raw.trim().trimStart('\uFEFF').removePrefix("v").removePrefix("V").trim()
        if (text.isEmpty()) return null
        if (text.none { it.isDigit() }) return null
        return text
    }
}
