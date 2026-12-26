# T09278 USB 直连投屏 —— 模拟器设备腿取证（2026-12-26）

## 1. 环境与链路

| 项 | 值 |
|---|---|
| 主机 | Windows 11，PC 客户端 `release/build/pc-client/install/pc-client`（`installDist`，由 HEAD 构建） |
| 设备腿 | Android 模拟器 AVD `am_t07194`（Android 14 / API 34，`Google APIs x86_64`，`emulator-5554`） |
| 手机端 APK | 本仓库 HEAD 的 `assembleDebug` 产物（`versionName=0.1.0-m0`） |
| adb | Android SDK `platform-tools/adb.exe`（由 `AdbLocator` 从 `ANDROID_HOME` 解析） |
| 链路 | 主机侧 `--receive ... usb auto`：轮询 `adb devices -l` → `getprop` 识别 → `adb reverse tcp:41523 tcp:41523` → `am start` 带 host/port/投屏码拉起 `SenderActivity` → 手机确认录屏 → 采集服务经 `127.0.0.1:41523`（USB 反向隧道）连回 PC 接收端 |

> 模拟器经 adb 暴露为 USB 调试设备，`adb reverse` / `am start` / 系统录屏授权弹窗 / 采集回连与真机走的是同一套 adb 命令和同一条手机端路径；但**模拟器不作为性能基准**（软件渲染，帧率/时延仅证明链路连通），真机多品牌矩阵与 24h soak 仍是验证缺口。

## 2. 已执行用例与结果

| # | 用例 | 命令 / 动作 | 实际结果 | 证据文件 |
|---|---|---|---|---|
| 1 | USB 设备识别 | `pc-client --usb list`（模拟器已安装 AirMirror） | `vendor="Google" model="sdk_gphone64_x86_64" system="Android 14 (API 34)" casting=true`，`devices=1 eligible=1` | `usb-list.txt` |
| 2 | 自动投屏全链路（无需 Wi-Fi） | `--receive port 41523 seconds 75 headless 1 usb auto advertise 0`；弹窗点 `Start now` | `phase=CONNECTING` → `USB 通道已建立` → `[auth] peer=… ver=1 caps=0x03 secure=true` → `phase=CASTING`；`[stats] size=864x1920 open=true decoded>0`（画面经 USB 隧道到达并解码） | `pc-auto.txt`、`e2e-transcript.txt` |
| 3 | 拔出（模拟拔线：`adb emu kill`） | 投屏中杀掉模拟器 | 先 `[session] closed`，随后 `phase=STOPPED text=USB 投屏已停止：USB 数据线已断开，投屏已停止`；`[stats] … open=false`；`adb devices` 为空；检出耗时 8.4s（含 adb 自身掉线判定） | `pc-unplug.txt`、`e2e-transcript.txt` |
| 4 | 手动确认模式 | `--receive … usb manual` | `phase=READY text=检测到 USB 设备 Google sdk_gphone64_x86_64 · 点击「开始 USB 投屏」`；`adb reverse --list` 为空（未点击不建通道、不拉起手机） | `pc-manual.txt` |
| 5 | 仅文件传输模式 | `--receive … usb file` | `phase=FILE_ONLY text=USB 设备 Google sdk_gphone64_x86_64 · 仅文件传输`；`adb reverse --list` 为空 | `pc-file.txt` |
| 6 | 通道建立命令耗时 | `adb reverse tcp:41523 tcp:41523` + `am start …` 冷/热各测一次 | 冷启动：reverse 841ms + am start 1890ms = 2730ms；热启动：reverse 704ms + am start 1081ms = 1785ms（均 <3s；模拟器 swiftshader 偏慢，真机通常更快） | `e2e-transcript.txt` |
| 7 | 会话建立耗时口径 | `pc-auto.txt` `通道就绪 18119ms` | 该数字包含**人工/脚本等待手机点「开始录屏」的时间**（本次为脚本轮询 UI 的 18.1s、13.9s、28.9s 三次），不是 adb/USB 通道耗时；通道耗时见 #6 | — |
| 8 | 单测回归 | `gradlew :pc-client:test :protocol-core:test --offline` | pc-client 472 条（其中新增 USB 39 条）、protocol-core 218 条，失败 0 / 跳过 0 | `test-summary.txt` |

说明：`pc-auto.txt` 里 `[qr]` 行与 `peer/device` 的设备标识在入库前已脱敏为 `<PC-LAN-IP>` / `<HOST-ID>` / `<DEVICE-ID>` / `<HOSTNAME>`；`pc-manual.txt` 取自第二次运行（首次运行时上一实例 75s 窗口未结束占用 41523，属测试脚本时序问题，非功能缺陷）。

## 3. 未覆盖 / 验证缺口（真实性与边界）

1. **真机（物理 USB 线）**：仅模拟器 adb 设备腿，未接物理手机；真机首次插线的 `unauthorized` → 授权弹窗 → `device` 状态切换、以及不同厂商 ROM 的 `am start` 行为待在真机复验。
2. **多品牌矩阵**：未覆盖 Samsung / Xiaomi / OPPO / vivo / HUAWEI 等品牌机型（本会话无这些设备）。
3. **24h 稳定性 / 延迟 / 帧率**：未做 24h soak；模拟器渲染与屏幕静置（约 1fps）不作为 1080p30 性能证据；`<3s` 仅指主机侧通道建立命令耗时，端到端首帧还受手机端录屏确认与硬编码耗时影响。
4. **PC GUI 实操**：主窗口「USB 投屏」状态指示/按钮、`设置 → USB 连接行为` 对话框由桌面 Swing 单测（`UsbSettingsUiTest`）真实创建窗口并点击验证，但本会话没有人工点击 GUI 按钮并截图留档（GUI 需要桌面会话人工操作）。
5. **控制反控（P2A over USB）**：本次只验证画面投送；反向控制的既有 `p2a` 参数未在 USB 路径下单独取证。

## 4. 复核方式

```powershell
# 1) 启动任一已安装 AirMirror 的 Android 设备并开启 USB 调试（模拟器亦可）
adb devices -l
# 2) 识别 USB 设备（不投屏、不写配置）
release\build\pc-client\install\pc-client\bin\pc-client.bat --usb list
# 3) 自动投屏（headless 只收流，落地日志）
release\build\pc-client\install\pc-client\bin\pc-client.bat --receive port 41523 seconds 60 headless 1 usb auto advertise 0
#    手机上点「立即开始」后应看到 [auth] / [usb] phase=CASTING / [stats] decoded>0
# 4) 单测
.\gradlew.bat :pc-client:test --tests "*Usb*" --tests "*AdbDeviceParserTest*" --offline
```