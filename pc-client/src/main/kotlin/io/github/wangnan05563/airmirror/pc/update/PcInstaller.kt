package io.github.wangnan05563.airmirror.pc.update

import java.nio.charset.StandardCharsets
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path

/**
 * 在旧进程真正退出后再生效安装器。
 *
 * NSIS 的 `SetOverwrite on` 遇到被占用的 `app/lib` 不会报错，而是静默保留旧文件并返回 0。
 * 固定睡 2 秒再拉起安装器存在竞态：JVM 稍慢退出，安装器就会「成功」地什么都没换。
 * 这里让一个独立 cmd 轮询当前 PID，确认进程消失后再启动安装器，避免用时间猜。
 *
 * 边界：
 * - 等待有上限（[MAX_WAIT_TICKS] ≈ 90s）；超时写日志并仍然尝试安装（最坏保留旧文件，但不会无声卡死）。
 * - 安装器缺失/被隔离时写日志并以 exit 2 结束，不再悄悄自删脚本。
 * - 同一安装目录用锁文件互斥，避免双开客户端时两个 NSIS 同时覆盖同一份 `app/lib`。
 */
object PcInstaller {

    /** 轮询上限：每次 `ping -n 2` 约 1 秒，90 次约 90 秒。 */
    internal const val MAX_WAIT_TICKS = 90

    /** 超过这个时间的锁文件视为上次异常退出留下的，允许抢占。 */
    private const val STALE_LOCK_MS = 10 * 60 * 1000L

    internal const val LOG_NAME = ".airmirror-update.log"
    internal const val LOCK_NAME = ".airmirror-update.lock"

    /**
     * 生成等待脚本。脚本与安装器放在同一目录，用 `%~dp0` 定位安装器，
     * 避免把可能含中文的用户目录写进 cmd 后再受代码页影响。
     */
    internal fun waitScript(pid: Long, installerFileName: String): String {
        require(pid > 0) { "PID 非法：$pid" }
        require(installerFileName.isNotBlank()) { "安装器文件名为空" }
        require(!installerFileName.contains('"')) { "安装器文件名不能包含双引号" }
        require(!installerFileName.contains('/') && !installerFileName.contains('\\')) {
            "安装器文件名不能包含路径分隔符"
        }
        // 脚本按 US-ASCII 落盘；非 ASCII 名字会被编码器悄悄替换成 '?'，这里先拒绝而不是静默写错。
        require(installerFileName.all { it.code in 0x20..0x7E }) { "安装器文件名必须是 ASCII" }
        val escapedName = installerFileName.replace("%", "%%")
        val lines = listOf(
            "@echo off",
            "setlocal",
            "set \"LOG=%~dp0$LOG_NAME\"",
            "set /a tries=0",
            ":wait",
            // 每轮先清空：否则进程退出后 running 还留着上一轮的值，会一直等到超时。
            "set \"running=\"",
            // CSV 第二列就是 PID；逐个 token 精确比对，避免 find 的子串匹配把别的进程算进来。
            "for /f \"tokens=2 delims=,\" %%A in ('tasklist /FI \"PID eq $pid\" /NH /FO CSV 2^>nul') do if \"%%~A\"==\"$pid\" set \"running=1\"",
            "if not defined running goto run",
            "set /a tries+=1",
            "if %tries% GEQ $MAX_WAIT_TICKS goto timeout",
            "ping -n 2 127.0.0.1 >nul",
            "goto wait",
            ":timeout",
            "echo [%date% %time%] wait timeout after $MAX_WAIT_TICKS ticks for pid $pid>>\"%LOG%\"",
            "goto run",
            ":run",
            "if not exist \"%~dp0$escapedName\" (",
            "  echo [%date% %time%] installer missing: $escapedName>>\"%LOG%\"",
            "  del \"%~dp0$LOCK_NAME\" >nul 2>nul",
            "  del \"%~f0\" >nul 2>nul",
            "  exit /b 2",
            ")",
            // /wait：安装器真正退出前不释放锁，避免第二个客户端在 NSIS 覆盖中途再次启动安装器。
            "start \"\" /wait \"%~dp0$escapedName\"",
            // 先释放锁再删脚本自身：cmd 删除正在执行的批处理文件后会立刻停下，后面的命令不会执行。
            "del \"%~dp0$LOCK_NAME\" >nul 2>nul",
            "del \"%~f0\" >nul 2>nul",
        )
        return lines.joinToString("\r\n", postfix = "\r\n")
    }

    /** 外层 cmd 用 /c 打开最小化窗口，内层再显式用 cmd /c 跑批处理。直接 `start "" /min xx.cmd` 会由
     *  `cmd /K` 托管，脚本结束后遗留一个隐藏 cmd 窗口并占住脚本文件，锁与脚本都删不掉。 */
    internal fun launchCommand(script: Path): List<String> =
        listOf("cmd.exe", "/c", "start \"\" /min cmd.exe /c \"$script\"")

    /**
     * 写脚本并以最小化窗口拉起，然后由调用方退出当前进程。
     * 脚本是独立的 cmd 进程，不随当前 JVM 退出而终止。
     *
     * @throws IllegalStateException 同一安装目录已有更新在等待（锁未释放且未过期）
     */
    fun launchAfterExit(installer: Path) {
        val absolute = installer.toAbsolutePath()
        val dir = absolute.parent ?: error("安装器没有父目录：$absolute")
        // 路径里带 % 会被 cmd 在 start 行二次展开，宁可明确失败也不要静默装错。
        require(!dir.toString().contains('%')) {
            "安装目录包含 %，cmd 无法安全转义，请手动运行：$absolute"
        }
        val pid = ProcessHandle.current().pid()
        val lock = acquireLock(dir)
        val script = dir.resolve(".airmirror-update-$pid.cmd")
        try {
            Files.writeString(
                script,
                waitScript(pid, absolute.fileName.toString()),
                StandardCharsets.US_ASCII,
            )
            ProcessBuilder(launchCommand(script)).start()
        } catch (e: Exception) {
            runCatching { Files.deleteIfExists(script) }
            runCatching { Files.deleteIfExists(lock) }
            throw e
        }
    }

    /**
     * 同目录互斥锁：正常由等待脚本在拉起安装器后删除；进程被强杀留下的锁超过
     * [STALE_LOCK_MS] 视为陈旧，允许后来者抢占一次。
     */
    internal fun acquireLock(dir: Path): Path {
        val lock = dir.resolve(LOCK_NAME)
        var attempt = 0
        while (attempt < 2) {
            attempt++
            if (tryCreateLock(lock)) return lock
            val age = runCatching {
                System.currentTimeMillis() - Files.getLastModifiedTime(lock).toMillis()
            }.getOrDefault(Long.MAX_VALUE)
            if (age <= STALE_LOCK_MS) {
                throw IllegalStateException("已有更新正在进行中（$lock），请稍后再试")
            }
            if (reclaimStaleLock(lock)) {
                if (tryCreateLock(lock)) return lock
            }
        }
        throw IllegalStateException("已有更新正在进行中（$lock），请稍后再试")
    }

    private fun tryCreateLock(lock: Path): Boolean = try {
        Files.createFile(lock)
        true
    } catch (_: FileAlreadyExistsException) {
        false
    }

    /**
     * 通过原子改名抢占陈旧锁：两个并发客户端只有一个能 move 成功，另一个回到
     * createFile 竞争，避免「双方都 delete 再 create」互相覆盖锁。
     */
    private fun reclaimStaleLock(lock: Path): Boolean {
        val stale = lock.resolveSibling("${LOCK_NAME}.stale-${ProcessHandle.current().pid()}-${System.nanoTime()}")
        return try {
            Files.move(lock, stale, java.nio.file.StandardCopyOption.ATOMIC_MOVE)
            runCatching { Files.deleteIfExists(stale) }
            true
        } catch (_: Exception) {
            runCatching { Files.deleteIfExists(stale) }
            false
        }
    }
}
