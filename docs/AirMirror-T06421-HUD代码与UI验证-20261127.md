# AirMirror T06421：画质/延迟 HUD 代码与 UI 验证

| 项 | 内容 |
| --- | --- |
| 任务 | T06421 `[PRD] P1 画质/延迟 HUD（TV 只读，默认关闭）` |
| 日期 | 2026-11-27 |
| 范围 | TV 接收端只读 HUD；不新增采集链路，不改投屏协议 |
| 结论 | 代码级与模拟器 UI 验证通过；物理 TV 1080p 可读性/遮挡与独立性能开销仍待实机 |

## 1. 实现

- `app/src/main/java/io/github/wangnan05563/airmirror/perf/PerfHud.kt`：`PerfHudSnapshot` 与 `PerfHudText`，固定四行 `帧率 / 首帧 / 丢帧 / 延迟`；无样本显示 `--`，不把 0 当有效值。
- `receiver/ReceiverSession.kt`：每秒复用现有 `stats.received`、`droppedUntilKey + droppedLate`、`FrameLatency.percentile` 生成快照；首帧时延在 `logFirstFrame()` 写入；没有新增采集链路。
- `receiver/ReceiverHost.kt`：`Ui.onPerfHud()` 默认空实现，会话回调 post 到 UI 线程。
- `pairing/DeviceStore.kt`：新增 `perf_hud`，默认 `false`。
- `ui/ReceiverActivity.kt`：左上角等宽字体 HUD，`Theme.SCRIM_STRONG` 圆角底，不可聚焦；仅在 `perfHudEnabled && isCasting` 时显示；设置页新增「画质 HUD：开（只读）/关（默认）」开关，读屏状态同步。
- 未改投屏协议、未抢焦点；设置遮罩打开时 HUD 被覆盖，符合只读叠层预期。

## 2. 验证

### 2.1 JVM 单测

命令：

```powershell
gradlew.bat -p D:\code\otherProjects\AirMirror :app:testDebugUnitTest --tests io.github.wangnan05563.airmirror.perf.PerfHudTest
```

结果：`BUILD SUCCESSFUL in 4m 16s`；覆盖空快照四行 `--`、固定指标顺序、整数帧率无尾零、`firstFrameAuthMs=0` 为有效值。

### 2.2 APK 与设置开关

- `:app:assembleDebug` 成功，HUD 版 APK 安装到 `emulator-5554`。
- 打开「显示设置」后可见「画质 HUD：关（默认）」；点击后变为「画质 HUD：开（只读）」，说明默认关闭和开关生效。

### 2.3 投屏 UI

- 本地 PC 客户端 `:pc-client:installDist` 构建成功，连接 `127.0.0.1:41533`，投屏码授权后进入采集。
- 接收端截图：`docs/assets/t06421-hud-20261127/hud-emulator-1080x2340.png`。
- 实测 HUD 文本（uiautomator）：`帧率 1.31 fps / 首帧 5743 ms / 丢帧 0 / 收 54 / 延迟 P90 4999 ms`；截图中四行可读，位于左上角，未遮挡设备名、设置入口和画面主体。
- 该轮无 FFmpeg，PC 回退 JCodec，帧率仅约 1.4 fps；HUD 数值反映真实链路，非 HUD 引入的采集开销。

### 2.4 证据

- `docs/assets/t06421-hud-20261127/hud-emulator-1080x2340.png`
- `docs/assets/t06421-hud-20261127/hud-ui.xml`
- `docs/assets/t06421-hud-20261127/pc-jcodec-cast.log`

## 3. 未完成/风险

- 未在物理 Android TV 或电视盒子上完成 1920×1080 实测；本轮为 1080×2340 手机模拟器，不能宣称 TV 1080p 验收通过。
- 未做 HUD 开/关的同场景性能对照，缺少独立开销数据；当前只能确认 HUD 不新增采集链路、仅 1Hz 更新 TextView。
- 设置遮罩覆盖 HUD 的行为已按布局推断，未单独截图验证；物理 TV 的焦点/遮挡仍需实机确认。
- 结论：代码级与模拟器 UI 通过，任务保持待办，待 TV 实机补证后再 verified。
