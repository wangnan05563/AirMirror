# AirMirror T06421：画质/延迟 HUD 代码与 UI 验证

| 项 | 内容 |
| --- | --- |
| 任务 | T06421 `[PRD] P1 画质/延迟 HUD（TV 只读，默认关闭）` |
| 日期 | 2026-11-27 |
| 范围 | TV 接收端只读 HUD；不新增采集链路，不改投屏协议 |
| 结论 | 代码级、手机模拟器与 Android TV 1080p 模拟器 UI 验证通过；物理 TV 实机仍未验证 |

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

### 2.4 Android TV 1080p 模拟器实测（2026-11-28）

- 环境：`hud1080_f`（AVD `tv_1080p`，Android 34 google_apis x86_64，1920×1080，F 盘 `F:\Android\avd`）；`emulator-5556`，`-no-snapshot -no-boot-anim -no-audio -gpu swiftshader_indirect -no-window`。
- APK：`release/build/app/outputs/apk/debug/AirMirror-0.1.0-m0-universal-debug.apk`，安装后完成首启三步引导；`shared_prefs/airmirror-pairing.xml` 写入 `perf_hud=true`。
- 发送端：PC `pc-client`，桌面 GDI 采集，`1920x1080@3`、8000 kbps、音频关闭（本机 WASAPI 报 `Invalid memory access`，与 HUD 无关）。
- 稳定 HUD 截图文本：`帧率 2.99 fps / 首帧 5795 ms / 丢帧 0 / 收 140 / 延迟 P90 4999 ms`；继续运行后为 `3.10 fps / 收 318`。四行均为真实接收链路数据，非占位值。
- 1080p 设置页可见「画质 HUD：开（只读）」；在 TV 设置页用遥控 `ENTER` 切换后变为「画质 HUD：关（默认）」，返回接收端后 HUD 消失，证明 1080p 下开关双向生效。
- 同页「画质」段显示「本机最高支持 1080p60 · 未达 4K」「本机等级：B 级」「最高画质：1080p60」。
- HUD 位于左上角，1080p 下字号可读，未遮挡设备名、设置入口与画面主体；打开设置遮罩时 HUD 被覆盖，符合只读叠层预期。
- 环境备注：冷启动阶段出现过一次 `System UI isn't responding`（点 Wait 后恢复）；AVD 内 `com.morningbrief.app.debug` 会自动抢前台，测试时已 `pm disable-user`，否则接收端会被切后台导致握手断开。

### 2.5 证据

- `docs/assets/t06421-hud-20261127/hud-emulator-1080x2340.png`
- `docs/assets/t06421-hud-20261127/hud-ui.xml`
- `docs/assets/t06421-hud-20261127/pc-jcodec-cast.log`
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-hud.png`（稳定 HUD 四行）
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-hud-setting-on.png`（「画质 HUD：开（只读）」）
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-hud-setting-off.png`（「画质 HUD：关（默认）」）
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-hud-off.png`（关闭后接收端无 HUD）
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-settings-off.xml`
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-quality.png`（1080p60 / B 级）
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-idle.png`
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-sender.log`
- `docs/assets/t06421-hud-20261128-tv1080p/t06421-tv1080p-settings.xml`

## 3. 未完成/风险

- 未在物理 Android TV 或电视盒子上复测；本轮为 Android TV 1080p 模拟器（1920×1080），可证明 TV 布局与 1080p 可读性，不能等同于物理 TV 验收。
- 未做 HUD 开/关的同场景 A/B 性能对照，缺少严格独立开销数据；当前只能确认 HUD 不新增采集链路、仅 1Hz 更新 TextView，且 1080p 模拟器在 3 fps 发送下 HUD 显示 2.99–3.10 fps。
- 设置遮罩覆盖 HUD 已在 1080p TV 设置页截图确认；物理 TV 的遥控焦点仍需实机补充。
- 结论：代码级、手机 1080×2340 模拟器与 Android TV 1920×1080 模拟器均通过，任务可标记 done；物理 TV 与严格开销对照保留为未验证项。
