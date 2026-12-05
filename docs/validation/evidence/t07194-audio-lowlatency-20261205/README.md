# T07194 低延迟音频输出 A/B（2026-12-05，A 档真机）

## 结论

`AudioOut` 已默认请求 `PERFORMANCE_MODE_LOW_LATENCY`（API 26+ 守卫），
同一次构建内跑两条腿的 A/B 成立：

| 口径 | 样本 | getTimestamp | 钟领先发声 p50 | p90 | max |
| --- | --- | --- | --- | --- | --- |
| 默认构造（第 1 轮） | n=164 | 164/164 | 50ms | 68ms | 150ms |
| 低延迟（第 1 轮） | n=155 | 155/156 | **18ms** | 23ms | **24ms** |
| 默认构造（第 2 轮） | n=160 | 160/160 | 47ms | 76ms | 155ms |
| 低延迟（第 2 轮） | n=161 | 161/161 | **19ms** | 23ms | **24ms** |

两轮方向一致：中位水位从 47–50ms 压到 18–19ms，p90 从 68–76ms 压到 23ms，
最大值从 150–155ms 压到 24ms。T06915 的默认档基线（p50 45 / p90 78 / max 159，n=161）
在新构建上复现，说明差距来自 `setPerformanceMode`，不是设备或构建代次漂移。

对 AC-03 的意义：`钟领先发声` 是「主时钟比真实发声超前多少」的水位。
默认档 p90 76ms 会整段吃掉 ±80ms 容差的一半（T06825 记的 −22ms 固定偏置就在这段里），
低延迟档把水位压到 23ms 后，容差里才留得出对称余量。

## 改了什么

- `app/src/main/java/io/github/wangnan05563/airmirror/media/AudioOut.kt`
  - 构造参数 `lowLatency: Boolean = lowLatencyDefault`，生产默认 `true`；
  - `newTrack()` 在 `SDK_INT >= 26` 且 `lowLatency` 时 `setPerformanceMode(PERFORMANCE_MODE_LOW_LATENCY)`，
    低版本与关闭时完全走原路径；
  - 新增 `underrunCount()`（API 24+，低版本返回 -1，不当 0 用）。
- `app/src/debug/java/.../debug/ClockProbeActivity.kt`
  - 同一次运行连跑 default / lowlatency 两条腿（各 6 秒 440Hz 正弦经真实 `AudioOut`），
    每 100ms 采 `clockLeadMs()`，收尾打 `SUMMARY mode=... p50/p90/max underruns=`；
  - 4.5s 处单记一笔 `UNDERRUN mid=` 作稳态参考。

这样 A/B 是**同一构建、同一进程、同一段音频**，只差构造参数，排除了构建代次与签名差异。

## 欠载口径（重要）

`UNDERRUN mid=` 在两轮里都是两位数（default 34 / lowlatency 90），但**这不是设备欠载**：
探针循环每轮只喂 1024 帧（21ms 音频）然后 `sleep 50ms`，喂入速率本身低于实时，
声卡必然打空。该计数只能证明 `getUnderrunCount` 读得到，不能当破音证据。

真实链路的欠载要在「发送端连续出流」的会话里看，本轮没做，原因见下。

## 未完成的部分（为什么本单还不能 done）

单据要求「各 10 分钟 1080p30 的 A/B，采 av-drift 的钟领先发声与 underruns」。两条都卡住：

1. **1080p30 在当前组合下不可达**：`SenderEngine.applyQualityLimit()` 按接收端上报的
   `w/h/fps/br` 夹档（T06870 已定位），实测被夹到 854x480@30；强行用 `--capture auto`
   只会改采集端，不改变夹档结果。要跑 1080p30 得先解决夹档口径（T06870 范围）。
2. **A 档真机不独占**：本轮采样期间前台被外部 UI 测试（MorningBrief debug 包）抢走，
   探针 Activity 一度进入 `SuspendedAppActivity`，需 `pm unsuspend` 才能跑；
   10 分钟连续会话在这种占用下不可信。

## 文件

- `probe-run1.txt` / `probe-run2.txt`：两轮 `LEAD` / `UNDERRUN` / `SUMMARY` 原文（各 300+ 行）。

> 设备标识按 SLO 规范 §04 脱敏：本目录不记录机型、序列号、局域网地址；
> 日志只含时间戳、毫秒值与模式名。

## 复现

```powershell
.\gradlew.bat :app:assembleDebug "-PairmirrorProbeIdSuffix=.clockprobe"
adb install -r release\build\app\outputs\apk\debug\AirMirror-0.1.0-m0-universal-debug.apk
adb shell pm unsuspend io.github.wangnan05563.airmirror.clockprobe
adb shell am start -n io.github.wangnan05563.airmirror.clockprobe/io.github.wangnan05563.airmirror.debug.ClockProbeActivity
adb logcat -s AirMirrorClockProbe:I
```
