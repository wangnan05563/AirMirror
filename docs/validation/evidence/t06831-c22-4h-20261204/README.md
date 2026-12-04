# T06831 C22 API22 4h 长稳 + C22/B24 no-streaming 安装回归

日期：2026-12-04
结论：4h 连续投屏已达到时长门槛，接收端单 PID、无崩溃、无断流采样；`adb install --no-streaming` 在 API22 x86 与 API24 x86_64 上均成功，未见 `StorageManagerService.allocateBytes` NPE。PSS 曲线与全 4h ≤30s 采样间隔仍缺，故本单按 done + verified=false 回传。

## 环境与安装包

| 项 | 值 |
|---|---|
| C22 AVD | `am_c22_x86.avd`，API22 / x86 / 2048MB / 4 vCPU，`emulator-5556` |
| B24 AVD | `am_soak_b24.avd`，API24 / Android 7.0 / x86_64，`emulator-5558` |
| APK | `AirMirror-0.1.0-m0-universal-debug.apk`，6,886,804 B，mtime 2026-12-03 22:55:29 |
| APK SHA256 | `BA96AAD311B064854C6550D23CAD3731C6B33507B76AED539BE74B987A82F3E8` |
| C22 安装时间 | `2026-12-04 00:55:58`（设备 UTC） |
| B24 全新安装时间 | `2026-12-04 06:52:40`（设备 UTC） |

## 4h 长稳

- 发送端启动：`2026-12-04T10:35:59+08:00`，pid 13396，投屏码 `306564`；参数 `480x800@20`、`3000kbps`、音频关闭。
- 监控窗口：`10:36:53` → `14:37:14`，共 230 个采样，`sender=alive` 230、`sender=dead` 0。
- 接收端最终统计：`received=55770 decoded=55770 rendered=55760`，等关键帧丢 0、晚到丢 0，`p50=8ms p90=329ms p99=819ms avg=100ms max=2421ms`。
- 实际连续时长：`10:36:53` → `14:47:38`（发送端停止、接收端 `peer closed`），共 **4h10m45s**，超过 4h。
- 进程唯一：230 个采样中 PID 集合仅 `{4118}`，无重启；末段 logcat 未见 `FATAL EXCEPTION` / `ANR in io.github.wangnan05563.airmirror`。
- 内存：`ps` RSS 75,468 KB → 79,140 KB，峰值 82,804 KB，线性斜率约 **0.9 MB/h**；无持续爬升。
- 末段 79.5 分钟 logcat 共 633 条 `received=` 统计，最大间隔 **28.3s**（≤30s），帧号从 36,840 单调增至 55,770。

## 安装回归

- C22：同日安装后连续运行 4h10m，包存在、进程稳定，无 allocateBytes NPE。
- B24：先以 `-r` 覆盖安装因设备已有同版本/更高版本包返回 `INSTALL_FAILED_VERSION_DOWNGRADE`（非 NPE）；`pm uninstall` 后全新 `adb install --no-streaming` 返回 `Success`，`firstInstallTime` 与 `lastUpdateTime` 均为 06:52:40，logcat 无 `StorageManagerService` / `allocateBytes` / `FATAL EXCEPTION`。

## 未闭环断言

1. **PSS 曲线缺失**：监控脚本第 13 行对 `Select-String` 结果直接做字符串替换，输出成 `System.Object[]`，4h 内未落 `TOTAL PSS`；现有内存证据是 `ps` RSS，不等价于 PSS。脚本应改为 `$memLine.Line` 后再采样。
2. **全 4h ≤30s 间隔未证**：监控本身 60s 一次，230 个采样最大间隔 96s（`dumpsys meminfo` 慢时）；≤30s 只在末段 79.5 分钟 logcat 成立。
3. **仿真性能口径**：API22 x86 无硬件加速（TCG）下实际约 3.7fps，不能代表 C 级真机性能，只能证明不崩、不漏、不断流。
