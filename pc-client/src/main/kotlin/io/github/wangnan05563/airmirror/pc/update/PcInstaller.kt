package io.github.wangnan05563.airmirror.pc.update

import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * 在旧进程真正退出后再生效安装器。
 *
 * NSIS 的 `SetOverwrite on` 遇到被占用的 `app/lib` 不会报错，而是静默保留旧文件并返回 0。
 * 固定睡 2 秒再拉起安装器存在竞态：JVM 稍慢退出，安装器就会「成功」地什么都没换。
 * 这里让一个独立 cmd 轮询当前 PID，确认进程消失后再启动安装器，避免用时间猜。
 */
object PcInstaller {

    /**
     * 生成等待脚本。脚本与安装器放在同一目录，用 `%~dp0` 定位安装器，
     * 避免把可能含中文的用户目录写进 cmd 后再受代码页影响。
     */
    internal fun waitScript(pid: Long, installerFileName: String): String {
        require(installerFileName.isNotBlank()) { "安装器文件名为空" }
        require(!installerFileName.contains('"')) { "安装器文件名不能包含双引号" }
        val escapedName = installerFileName.replace("%", "%%")
        val lines = listOf(
            "@echo off",
            "setlocal",
            ":wait",
            "tasklist /FI \"PID eq $pid\" /NH 2>nul | find \"$pid\" >nul",
            "if not errorlevel 1 (",
            "  ping -n 2 127.0.0.1 >nul",
            "  goto wait",
            ")",
            "start \"\" \"%~dp0$escapedName\"",
            "del \"%~f0\" >nul 2>nul",
        )
        return lines.joinToString("\r\n", postfix = "\r\n")
    }

    /**
     * 写脚本并以最小化窗口拉起，然后由调用方退出当前进程。
     * 脚本是独立的 cmd 进程，不随当前 JVM 退出而终止。
     */
    fun launchAfterExit(installer: Path) {
        val absolute = installer.toAbsolutePath()
        val dir = absolute.parent ?: error("安装器没有父目录：$absolute")
        val script = dir.resolve(".airmirror-update-${ProcessHandle.current().pid()}.cmd")
        Files.writeString(
            script,
            waitScript(ProcessHandle.current().pid(), absolute.fileName.toString()),
            StandardCharsets.US_ASCII,
        )
        ProcessBuilder("cmd.exe", "/c", "start \"\" /min \"$script\"").start()
    }
}
