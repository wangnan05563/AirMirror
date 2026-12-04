# T06915 发声时钟源取证（2026-12-05，A 档真机）

## 结论

**该真机的 `AudioTrack.getTimestamp` 可用，发声时钟源成立。** 此前 T06821/T06877 的
「`钟领先发声` 438/438 UNKNOWN = 设备取不到发声时间戳」是**构建代次错配**，不是设备能力：

- T06821 A/B 的 fixed 腿 APK 来自分支提交 `811fa02`（2026-12-01 03:37）。
- 提供 `clockLeadMs()` 与 `钟领先发声=` 字段的对耳口径提交是 `91fc418`（2026-12-01 03:50），
  **不是** `811fa02` 的祖先；`811fa02` 源码里检索 `clockLeadMs` / `钟领先发声` 均无命中。
- 用该份缺少探针字段的 logcat 统计「字段命中 438/438、UNKNOWN 100%」，口径不成立。

## 实测（当前 main，真实 `AudioOut`）

| 口径 | 样本 | getTimestamp 成功 | 钟领先发声（played − sounded） |
| --- | --- | --- | --- |
| 应用进程内真实 `AudioOut`（`ClockProbeActivity`） | n=161 | **161/161** | p50 45ms / p90 78ms / max 159ms |
| shell 进程，复刻应用同款 AudioTrack 参数 | n=60 | **60/60** | 42–161ms（稳态约 150ms） |
| shell 进程 + `PERFORMANCE_MODE_LOW_LATENCY` | n=60 | **60/60** | **20–24ms** |
| 媒体音量置 0（排除静音假设） | n=60 | **60/60** | 71–160ms |

要点：

1. 应用内探针跑的是**当前 main 的真实 `AudioOut` 类**，不是复刻代码；`clockLeadMs()` 返回非空。
2. 系统媒体音量为 0 时时间戳仍可用，可排除「测试时静音导致 AudioFlinger 不给时间戳」。
3. 默认构造下「钟领先发声」中位 45ms、p90 78ms；这不是噪声，是输出管线里尚未播出的样本水位。
4. 开启低延迟性能模式后该水位压到约 21ms，可作为后续补偿/判定的候选（已建派生单）。

## 对下游任务的意义

- **T06877（对耳补测）**：阻塞原因消失。真实发声时钟可用，可直接采「对耳」口径；
  此前「只能走外置时钟估计」的结论需要撤回。
- **T06825（固定滞后偏置补偿）**：补偿量可以来自可测的 `clockLeadMs()`，
  p50 45ms / p90 78ms 是首批可用的真实分布。
- **AC-03 95%**：结构性不可测的说法不成立；需要改用含 T06823 双口径打点的当前 main 包复测，
  而不是 `811fa02` 代次的包。

## 复现

```powershell
# 应用内探针（debug 专用 Activity，不与线上包冲突）
.\gradlew.bat :app:assembleDebug -PairmirrorProbeIdSuffix=.clockprobe
adb install -r release\build\app\outputs\apk\debug\AirMirror-0.1.0-m0-universal-debug.apk
adb shell am start -n io.github.wangnan05563.airmirror.clockprobe/io.github.wangnan05563.airmirror.debug.ClockProbeActivity
adb logcat -s AirMirrorClockProbe

# 进程外对照（无需装包）
javac --release 11 -cp "%ANDROID_HOME%\platforms\android-35\android.jar" -d build\classes AudioClockProbe.java
d8 --min-api 23 --lib "%ANDROID_HOME%\platforms\android-35\android.jar" --output build\dex build\classes\*.class
# 打包 classes.dex 为 jar 后 push 到 /data/local/tmp，用 app_process 运行
```

## 文件

- `inapp-probe.txt`：应用进程内真实 `AudioOut` 的 161 条 `LEAD` 采样与 SUMMARY。
- `shell-baseline.txt`：复刻应用参数（48kHz/2ch、MODE_STREAM、minBuffer×2）的进程外对照。
- `shell-perf.txt`：同参数 + `PERFORMANCE_MODE_LOW_LATENCY` 的对照。
- `build-generation.txt`：`811fa02` 与 `91fc418` 的祖先关系、源码检索结果。

> 设备标识按 SLO 规范 §04 脱敏：本目录不记录机型、USB 序列号、局域网 IP；
> 探针日志只含时间戳与毫秒值。
