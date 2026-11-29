# AirMirror 待办处理进展（2026-11-29）

## 本轮已收口

| 任务 | 结论 | 提交/证据 |
| --- | --- | --- |
| T06117 实现 WASAPI 音频采集 | done，verified=false | `8feedec`、`f688d05`；真机 `音帧 1159/已播 939`，WASAPI 无崩溃 |
| T06119 构建本地性能埋点 | done，verified=false | `8feedec`、`f688d05`；`PerfTrace/PerfSummary` 与脱敏导出 |
| T05768 Graphics Capture 1080p30 | done，verified=false；已归档并归并 T05761 | `089c9cd`、`f688d05`；真机 `received=960 rendered=957 p50=1ms` |
| T05770 mDNS/UDP + 扫码 + Windows 安装包 | done，verified=false；已归档并归并 T05761 | `scripts/package-pc.ps1`、`scripts/install.ps1` 等；Win10 安装/卸载/防火墙证据 |

## 本轮未通过

| 任务 | 状态 | 原因 |
| --- | --- | --- |
| T05769 WASAPI loopback + AAC-LC | todo / failed | 音频可听但音画偏差稳定 435–471ms；已排除接收端队列，硬对齐/按样本丢弃/时钟偏移均未收敛；根因指向发送端音频首帧 PTS 与 WASAPI 采集缓冲的时间轴偏移 |
| T06118 音频流同步 | todo | 同 T05769；30 分钟 A/V ≤80ms 未验 |

## 仍被环境阻塞

- 多设备/网络场景：T04264（老人自投无码需第二台同网设备）、T04265（无组播/跨 VLAN）、T04267（无网直连）。
- 验收/Soak/发布：T04301、T04370、T04371、T04373、T04868、T06115、T06121、T06125、T06128、T06130、T06131、T06132；缺 B/C 级物理设备、同网 1080p60、A/V 外部测量、物理电视/Win11。
- 多端：T05757、T05761、T05762（PC 接收端未实现）、T05763（HarmonyOS 未实现）、T05764（依赖前两者）。
- 跨仓库/凭据：T04497（两台不同 IP 真机）、T04593（正式签名密钥）、T04871（真机 3 米抽查）、T06627/T06628（MTask 前端仓库）、T06663（P2A soak 需 PC P2A 入口）。
- 文件互传顺延：T04300 保持 todo，待文件互传实现。

## 构建与测试

- `:app:assembleDebug` 成功（含真机 hard-align 实验回退后的基线）。
- `:app:testDebugUnitTest :pc-client:test`：1046 项中 3 项失败，均为工作区未提交的无障碍/主题 WIP（`AccessibilityManifestTest` 2、`ThemeRenderEvidenceTest` 1），与本轮音频/画质改动无关。
- 真机 1080p30：`received=960 decoded=960 rendered=957`，`p50=1ms p90=1ms p99=3ms`，`等关键帧丢 0 晚到丢 0`。

## 结论

本轮把 4 条有完整代码/真机证据的任务收口；音频同步 1 条明确失败并保留 todo，不伪造 30 分钟达标。剩余验收类任务需要第二台同网设备、B/C 级旧设备、物理电视与正式发布凭据后才能继续。
