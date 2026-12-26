# AirMirror USB 连接直接投屏 —— 测试报告（T09278，2026-12-26）

## 1. 结论摘要

- **已实现**：PC 主机侧 USB 直连投屏（手机经 USB 数据线投到电脑，无需 Wi-Fi）：`adb devices -l` 插拔监听与状态机、设备信息识别（厂商/型号/系统/是否具备投屏条件）、`adb reverse` 反向隧道 + 投屏码鉴权拉起手机端投屏页、自动/手动/仅文件传输三态、拔出自动停流与友好提示、超时自动重试一次、主界面「USB 投屏」状态指示与开始/停止按钮、设置菜单「USB 连接行为」。
- **已验证**：JVM 单测 39 条全绿（新增 `usb` 包 4 个测试类）；Android 模拟器设备腿（Android 14 / API 34）实测「自动识别 → 建通道 → 拉起 → 手机确认录屏 → PC 收到授权与画面 → 拔出停机提示」全链路通过；主机侧通道建立命令冷启 2.73s、热启 1.79s。
- **未验证（缺口）**：真机物理 USB 线、多品牌矩阵、24h soak、1080p30 性能结论、PC GUI 人工点击截图、USB 通道下的反控（P2A）。详见 §6，已按验证缺口处理，不冒充已验收。

## 2. 实现范围

| 能力 | 落地内容 |
|---|---|
| USB 事件监听 | `pc-client/.../pc/usb/AdbUsbMonitor`：每 1.5s 轮询 `adb devices -l`，区分 USB 与无线 adb 设备，识别 `device / unauthorized / offline / no permissions` 等状态 |
| 设备信息识别 | `AdbDeviceParser`：解析 `adb devices -l` 与 `getprop`，输出厂商、型号、`Android x (API n)`；TV/盒子与未安装 AirMirror 的设备给出明确「不支持投屏」原因 |
| 通道与拉起 | `AdbClient`：`adb reverse tcp:41523 tcp:41523`（先清同端口旧映射保证幂等）+ `am start` 带 `TARGET_HOST/PORT/CREDENTIAL` 拉起手机 `SenderActivity` 直连入口 |
| 行为配置 | `UsbConnectBehavior`：`自动投屏 / 手动确认（默认）/ 仅文件传输`，持久化到 `%APPDATA%\AirMirror\usb-connect.properties` |
| 状态机与异常 | `UsbCastCoordinator`：READY / CONNECTING / CASTING / FAILED / STOPPED 等 10 态；等待确认超时 30s 自动重试一次；拔出停止会话并撤隧道；切换行为即时生效 |
| 主界面指示 | `PcMainLayout` + `PcSenderFrame`：连接卡底部「USB 投屏」状态行（USB 图标 + 文案）+ 开始/重试/停止按钮 |
| 设置入口 | `设置(S) → USB 连接行为…`：三选一单选，切换即时持久化并通知 USB 宿主控制器 |
| CLI | `--usb list`（识别当前 USB 设备，不投屏不写配置）；`--receive ... --usb auto|manual|file`（无界面模式供脚本/排障） |
| 与 Wi-Fi 共存 | USB 模式复用既有 PC 接收引擎/协议与投屏码鉴权+加密；不修改 Wi-Fi 投屏路径；USB 拉起的接收引擎关闭 mDNS 通告避免重复广播，端口占用时明确报错 |

## 3. 测试设备列表

| 角色 | 设备 | 系统 | 说明 |
|---|---|---|---|
| 主机 | Windows 11（当前开发机） | Windows 10/11 x64 | `installDist` 产物，Java 17 |
| 手机端 | Android 模拟器 AVD `am_t07194`（`emulator-5554`） | Android 14（API 34） | Google APIs x86_64；经 adb 作为 USB 调试设备；不作为性能基准 |
| 真机矩阵 | 无 | — | 本会话没有物理手机，Samsung / Xiaomi / OPPO / vivo / HUAWEI 等品牌未覆盖（缺口） |

## 4. 功能测试结果

| 用例 | 方式 | 结果 |
|---|---|---|
| 解析混合 `adb devices -l`（含 daemon 提示、unauthorized、offline、no permissions、网络设备） | 单测 | 通过 |
| `getprop`/`pm path` → 厂商/型号/系统/能力判定（TV、未装 App 不支持） | 单测 | 通过 |
| `adb reverse`/`am start` 参数与失败判定（Error/Exception/Permission Denial） | 单测 | 通过 |
| 自动投屏：插线即建通道并拉起，超时重试一次，二次超时失败可重试 | 单测 8 例 + 模拟器实测 | 通过：模拟器实测 `[usb] phase=CASTING`、`[auth] … secure=true`、`decoded>0` |
| 手动确认：仅 READY 不建通道，点击后才建通道/拉起 | 单测 4 例 + 模拟器 `--usb manual` 实测 | 通过（CLI 模式无按钮，只验证 READY 与未建隧道；按钮点击由 Swing 单测覆盖） |
| 仅文件传输：不建隧道、不拉起、不可开始 | 单测 3 例 + 模拟器 `--usb file` 实测 | 通过 |
| 拔出：投屏中/连接中拔线 → 停会话、撤隧道、提示「USB 数据线已断开，投屏已停止」 | 单测 4 例 + 模拟器 `adb emu kill` 实测 | 通过（8.4s 内出现断开提示，含 adb 掉线判定） |
| 未授权 / 离线 / 无权限 / 探测失败 / reverse 失败 / 拉起失败 / 接收服务启动失败 | 单测 6 例 | 通过，均有明确中文提示与可重试按钮判定 |
| 行为切换即时生效（含投屏中切到仅文件传输会停流） | 单测 2 例 | 通过 |
| 设置对话框与菜单入口、主界面 USB 状态行挂载 | Swing UI 单测（非 headless） | 通过 |
| 非 USB（无线 adb）设备忽略、非 USB 等待态下的 Wi-Fi 会话不串台 | 单测 2 例 | 通过 |

单测：`AdbDeviceParserTest`（11）、`UsbConnectBehaviorTest`（4）、`UsbCastCoordinatorTest`（20）、`UsbSettingsUiTest`（4），合计 **39 条，失败 0 / 跳过 0**。

## 5. 延迟与帧率实测

| 指标 | 实测值 | 口径与说明 |
|---|---|---|
| 通道建立命令耗时（冷启） | `adb reverse` 841ms + `am start` 1890ms = **2730ms** | 模拟器刚开机、App 冷启；<3s |
| 通道建立命令耗时（热启） | `adb reverse` 704ms + `am start` 1081ms = **1785ms** | 同一模拟器热态；<3s |
| 「通道就绪」日志耗时 | 13.9s / 18.1s / 28.9s（三次） | **包含**等待人工/脚本在手机点「开始录屏」的时间，不是 USB 通道耗时 |
| 模拟器收到/解码帧 | `size=864x1920`，`decoded=2~9`，`fps≈0.2~1.1` | 模拟器为软件渲染且画面静止（屏幕不刷新时编码端按需出帧），**不能作为 1080p30 或延迟结论** |
| 端到端首帧 / 画面延迟 | 未测 | 需真机 + 1080p30 动态画面，属于真机缺口 |
| 24h 稳定性 | **未执行** | 本会话时长与设备条件不满足 24h soak；仅完成约 1 分钟的连续投屏与断电停机观测 |

## 6. 未覆盖与验证缺口

1. 真机物理 USB 线插拔、首次授权（`unauthorized → device`）、厂商 ROM 差异（`am start` 行为、后台保活）——**需真机**。
2. 多品牌设备矩阵（Samsung / Xiaomi / OPPO / vivo / HUAWEI 等）——**需真机**。
3. 24h 稳定性 soak 与 1080p30 延迟/帧率实测——**需真机与环境**。
4. PC GUI 人工点击「开始 USB 投屏」/「设置 → USB 连接行为」并截图留档——**需人工在桌面会话操作**（当前由非 headless Swing 单测真实创建控件并点击验证）。
5. USB 通道下反控（`--receive ... p2a 1 --usb auto`）——既有 P2A 能力，未在本轮单独取证。
6. 端口 41523 被其他实例占用时的提示在实测中触发过一次（`[error] … Address already in use: bind`），UI 侧表现为「电脑端接收服务启动失败（端口被占用或权限不足）」；同一时刻另一个 `--receive` 已占用时，可改为给该实例追加 `usb auto` 复用（已在帮助指南说明）。

> 实现已完成闭环（无未实现验收项），上述均为真机/人工验证缺口；按 MTask 口径以「实现已闭环、验证阻塞 MANUAL/ENV」回传，不将半成品留进待办。

## 7. 发现问题与优化建议

1. **`adb reverse` 非幂等（已修）**：同端口已有映射时重复 `adb reverse` 会 `cannot bind listener: Address already in use`，导致自动重试失败。已改为先 `reverse --remove tcp:PORT` 再建映射（仅清本端口，不动 `--remove-all`），并加单测锁住调用序列。
2. **拔线时序（已修）**：真机拔线/杀模拟器时接收端先收到 socket 关闭（「手机已停止投屏」），约 1~2s 后 adb 快照才丢设备。已把该时序升级为「USB 数据线已断开，投屏已停止」，避免只显示「手机已停止投屏」误导用户。
3. **等待录屏确认超时（已调优）**：默认改为 30s（原 20s 对首次阅读系统弹窗偏紧），超时自动 force-stop 并重试一次，仍失败给出可重试提示。
4. **真机多品牌与 24h soak**：见 §6，建议建派生验证单（需真机与连续 24h 窗口），不要把模拟器数字当性能验收。
5. **反控 over USB**：若要支持触摸反控走 USB，可复用 `--receive --usb auto p2a 1` 并在真机验证输入延迟。

## 8. 证据与复现

- 证据桶：`docs/validation/evidence/t09278-usb-cast-20261226/`（`README.md`、`pc-auto.txt`、`pc-unplug.txt`、`pc-manual.txt`、`pc-file.txt`、`usb-list.txt`、`e2e-transcript.txt`）。
- 单测：`.\gradlew.bat :pc-client:test --tests "*Usb*" --tests "*AdbDeviceParserTest*" --offline`（39 条）。
- 主要代码：`pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/usb/`（`UsbConnectBehavior.kt`、`AdbDeviceParser.kt`、`AdbClient.kt`、`UsbCastCoordinator.kt`、`UsbHostController.kt`）；修改 `PcReceiveEngine.kt`、`PcMainLayout.kt`、`PcSettingsMenu.kt`、`PcIcons.kt`、`Main.kt`。