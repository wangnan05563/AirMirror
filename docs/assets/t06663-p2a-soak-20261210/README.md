# T06663 P2A 30 分钟 soak 证据（2026-12-10）

## 环境

- 仓库：`D:\code\AirMirror`，基线 `c730b5f`（含 T08702 PC 端 P2A 入口）
- Android：AVD `mb_clean_34`（API 34，540×1200，density 210，`emulator-5554`），独占，无外部 monkey/force-stop
- PC：`pc-client --receive p2a 1 p2a-home 1 p2a-soak 5 port 41523 seconds 0 metrics-file <json> advertise 0`
- 连接：`adb reverse tcp:41524 tcp:41523`，手机填 `127.0.0.1:41524` + 投屏码；P2A 授权浮层点“允许”

## 结果

- 会话：`state=active` 00:13:20 → 00:44:35（约 31 分钟），随后点浮层“停止”，PC `state=stopped`
- 输入：soak 驱动 5Hz 目标，实际 7208 次 tap / 约 14417 个输入包；`inputCount` 为最近 512 个样本窗口
- 输入 P95：913 个 2s 采样中最大 **19ms**（阈值 100ms）；单次最大 404ms（1 次抖动）
- 视频：`videoReceived=5415`、`videoDecoded=5413`、`videoDrop=2`（全程最大 3，均在前 240 帧预热/静止页切换）；`decodeFail=0`；`gapMaxMs=17671` 是静态页面不发帧导致，不是解码失败
- PC 进程 CPU（含 JCodec 软解）：2s 采样 913 点，均值 16.9%、中位 10.8%、P95 60.1%；独立 18 分钟采样（41 点）均值 23.67%、最大 87.2%
- Android PSS：39 个有效点，79.7–90.6MB；采样窗口（00:29–00:43）首末 79.7MB→87.8MB（+8.2MB，≤10MB）
- Android 画面：控制中切到时钟页并旋转横屏、再切到设置页，PC 端收流未断、`decodeFail=0`；截图见本目录

## 口径说明

`P2AMetrics.cpuPercent` 是整个 PC 进程 CPU，不是 P2A 控制线程；本机无 FFmpeg，JCodec 软解占主导，因此不能把该值直接当作 FR-11「PC CPU 增量 ≤3%（相对空闲）」的判定。FR-11 的该口径对应 A2P `Robot` 注入路径，本单是 P2A 反向控制；本单可确认的是输入 P95 与视频解码稳定性，CPU 项留待人工裁决/独立指标。

## 文件

- `t08702-p2a-metrics.csv` / `t08702-p2a-metrics-summary.txt`：PC 指标 + Android PSS/PID/前台采样（18 分钟）
- `p2a-active-clock-rotated.png`：控制中、时钟页横屏（P2A 浮层可见）
- `p2a-active-settings.png`：控制中、切到设置页（P2A 浮层可见）
