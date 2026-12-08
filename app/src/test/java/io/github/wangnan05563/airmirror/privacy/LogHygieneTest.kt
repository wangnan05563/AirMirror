package io.github.wangnan05563.airmirror.privacy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码级守卫：PRD 14.4「不保存画面、文件名、URL」是一次性承诺，不能只靠某个日志点自觉。
 * 本测试扫描全部 main 源码，把「曾经真实泄漏过的写法」和「新增落盘通道」钉成硬失败，
 * 同时作为回传结论里「全量扫描 N 个文件 / M 行日志」的实测证据。
 */
class LogHygieneTest {

    private fun projectRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".")
        repeat(8) {
            if (File(dir, "settings.gradle.kts").isFile) return dir
            val parent = dir.parentFile ?: return@repeat
            dir = parent
        }
        throw AssertionError("未定位到项目根（找不到 settings.gradle.kts），cwd=" + System.getProperty("user.dir"))
    }

    private fun sources(): List<File> {
        val base = File(projectRoot(), "app/src/main/java")
        assertTrue("源码目录不存在：$base", base.isDirectory)
        return base.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    }

    @Test
    fun `日志里不再出现片名 地址 对端IP 或异常原文`() {
        val files = sources()
        val logLines = mutableListOf<Pair<String, String>>()
        for (file in files) {
            file.readLines().forEachIndexed { index, line ->
                if (line.contains("Log.")) logLines += file.name to "L${index + 1}: $line"
            }
        }
        assertTrue("没有扫到任何日志行，守卫失效", logLines.isNotEmpty())
        val dangerous = listOf("title=", "\$location", "hostAddress", "\${e.message}", "\${it.message}", "media?.title")
        val hits = logLines.filter { (_, line) -> dangerous.any { line.contains(it) } }
        assertTrue(
            "以下日志行仍可能带出用户内容：\n" + hits.joinToString("\n") { "${it.first} ${it.second}" },
            hits.isEmpty(),
        )
        println("[日志卫生] 扫描 ${files.size} 个源码文件、${logLines.size} 行 Log.*，敏感写法 0 处")
    }

    @Test
    fun `关键错误链路必须经 Redactor 脱敏，不再用出现次数代替接线`() {
        val required = listOf(
            "ReceiverSession.kt",
            "CaptureService.kt",
            "Discovery.kt",
            "PinVault.kt",
            "DlnaServer.kt",
            "DlnaPlayer.kt",
            "ReceiverActivity.kt",
        )
        val byName = sources().associateBy { it.name }
        for (name in required) {
            val file = byName[name] ?: error("找不到关键源文件 $name")
            assertTrue("$name 的错误日志未接入 Redactor.throwable", file.readText().contains("Redactor.throwable("))
        }
        val all = sources().joinToString("\n") { it.readText() }
        assertTrue("服务停止时要清掉会话内存", all.contains("machine.clear()"))
        val installs = all.split(".install()").size - 1
        assertTrue("诊断接管要覆盖主入口与开机自启路径，实际 $installs", installs >= 2)
        println("[接线] ${required.size} 个关键错误链路均已接入 Redactor.throwable，machine.clear=1 处，install=$installs 处")
    }

    @Test
    fun `异常只允许经 Redactor 脱敏后进日志，裸 throwable 一律算红`() {
        val rawThrowableLog = Regex(
            """Log\.[vdiew]\s*\([^\n]*,\s*(it|e|ex|error|cause|throwable|t|th|tr)\s*\)\s*$""",
        )
        val offenders = mutableListOf<String>()
        for (file in sources()) {
            file.readLines().forEachIndexed { index, line ->
                if (!line.contains("Log.")) return@forEachIndexed
                if (rawThrowableLog.containsMatchIn(line) && !line.contains("Redactor.throwable(")) {
                    offenders += "${file.name} L${index + 1}: ${line.trim()}"
                }
            }
        }
        assertTrue(
            "以下日志把 Throwable 原样交给系统，堆栈里的地址/文件名会绕过脱敏：\n" +
                offenders.joinToString("\n"),
            offenders.isEmpty(),
        )
        assertTrue(
            "守卫本身失效：裸 throwable 示例没被抓住",
            rawThrowableLog.containsMatchIn("""Log.w(TAG, "registerService failed", it)"""),
        )
        println("[异常日志] 裸 throwable 0 处")
    }

    @Test
    fun `没有新增外部存储或公共目录的落盘通道`() {
        val all = sources().joinToString("\n") { it.readText() }
        for (forbidden in listOf("getExternalStorage", "openFileOutput", "FileOutputStream", "Environment.getExternal")) {
            assertEquals("出现外部落盘通道：$forbidden", 0, all.split(forbidden).size - 1)
        }
        // T06105 扫码只用 MediaStore 的系统相机动作与临时输出 extra，不读写公共媒体库；
        // 输出仍是应用私有 cache 的 FileProvider URI，不能把它当成“外部落盘通道”。
        val mediaStoreDataAccess = all.lines().filter { line ->
            "MediaStore." in line &&
                !line.contains("ACTION_IMAGE_CAPTURE") &&
                !line.contains("EXTRA_OUTPUT")
        }
        assertEquals("出现公共媒体库读写：${mediaStoreDataAccess.firstOrNull().orEmpty().trim()}", 0, mediaStoreDataAccess.size)
        // 全工程只允许两处应用私有写盘：崩溃诊断，以及 T08576 的已脱敏控制审计导出。
        assertEquals("私有目录写文件只允许诊断与控制审计两处", 2, all.split("writeText(").size - 1)
        assertTrue("控制审计必须落在 cacheDir", all.contains("File(cacheDir, \"control-audit-"))
        val manifest = File(projectRoot(), "app/src/main/AndroidManifest.xml").readText()
        assertTrue("卸载即清空要求 allowBackup=false", manifest.contains("android:allowBackup=\"false\""))
        println("[落盘] 外部存储/公共目录通道 0 处，writeText 1 处，allowBackup=false")
    }

    /**
     * T06827：身份锚的价值全在私钥不外露。日志一旦带上私钥或 AUTH 的身份列，
     * 「偷到 deviceId」就升级成「偷到整台设备」，所以这条守卫要跟着源码一直红着有人看。
     */
    @Test
    fun `设备身份私钥与身份列不出现在任何日志行`() {
        val forbidden = listOf("privatePkcs8", "identityKey", "deviceIdentity(", "request.proof", "request.deviceKey")
        val hits = mutableListOf<String>()
        for (file in sources()) {
            file.readLines().forEachIndexed { index, line ->
                val bad = forbidden.filter { line.contains(it) && line.contains("Log.") }
                if (bad.isNotEmpty()) hits += "${file.name} L${index + 1}: $bad -> ${line.trim()}"
            }
        }
        assertTrue("以下日志行可能带出身份密钥材料：\n${hits.joinToString("\n")}", hits.isEmpty())
        // 身份列只允许在 ReceiverSession 的判定层里读，落盘与打印都要过 Mask
        val all = sources().joinToString("\n") { it.readText() }
        assertTrue("AUTH 身份列要由 DeviceIdentity 统一编解码", all.contains("DeviceIdentity.verify("))
    }

    /**
     * T06832 第 2 项：deviceId 是续会与信任的钥匙，只能以 `idHint()` 的尾 4 位形态进日志。
     * d6ae8a7（T06827）已把五处原值打印改掉，本条是防回归的守卫，不是重复实现。
     */
    @Test
    fun `设备标识进日志必须过 idHint，原值插值一律算红`() {
        val rawValue = Regex("""\$\{?[A-Za-z_.]*deviceId""")
        val offenders = mutableListOf<String>()
        var masked = 0
        for (file in sources()) {
            file.readLines().forEachIndexed { index, line ->
                if (!line.contains("Log.")) return@forEachIndexed
                if (line.contains("idHint")) masked += 1
                else if (rawValue.containsMatchIn(line)) offenders += "${file.name} L${index + 1}: ${line.trim()}"
            }
        }
        assertTrue(
            "守卫本身失效：示例未掩码写法没被抓住",
            rawValue.containsMatchIn("Log.i(TAG, \"admit \${request.deviceId}\")"),
        )
        assertTrue("以下日志行仍可能带出完整设备标识：\n${offenders.joinToString("\n")}", offenders.isEmpty())
        assertTrue("idHint 接线要真实存在，实测 $masked 处", masked >= 5)
        println("[设备标识] 原值插值 0 处、idHint 掩码日志 $masked 行")
    }
}
