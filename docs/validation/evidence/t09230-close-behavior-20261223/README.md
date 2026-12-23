# T09230 AirMirror PC 关闭交互（询问 / 最小化到托盘 / 直接退出）实现与实测取证（2026-12-23）

## 范围与结论

- 目标：PC 发送端主窗口关闭按钮支持交互确认——首次关闭弹询问框，提供「最小化到托盘」「直接关闭应用」两个动作与「记住此选择，下次不再提示」复选框；关闭行为配置原子持久化；菜单栏提供「设置(S) → 关闭窗口行为…」入口（单选按钮组 + 记住选择开关，改动即时生效并落盘）；系统托盘图标管理（显示主窗口 / 退出 AirMirror PC / 双击恢复）。
- 代码基线：`D:\Code\AirMirror`，branch `main`，基线提交 `7f72576`。新增 `CloseBehavior.kt`、`CloseChoiceDialog.kt`、`PcSettingsMenu.kt`、`PcTray.kt` 与单测 `CloseBehaviorTest.kt`，修改 `Main.kt`、`BrandIcon.kt`。
- 结论：16 项新增单测全部通过（`:pc-client:test`，`failures=0 errors=0 skipped=0`）；`installDist` 产物在隔离 `APPDATA` 下完成真实窗口实测：首次关闭弹窗、取消不动作、未勾选只执行不写配置、勾选记住后跨进程重启不再弹窗、托盘图标创建/恢复、设置菜单对话框切换「直接关闭应用」即时持久化且下次关闭进程真实退出（`System.exit(0)`，JVM 正常触发 shutdown hook 退出）。无剩余实现缺口。

## 实现要点

| 文件 | 职责 |
| --- | --- |
| `pc-client/src/main/kotlin/.../pc/CloseBehavior.kt` | `CloseAction`（`minimize_to_tray` / `exit_app`）、`ClosePreferences`、`CloseBehavior.decide/afterChoice`、`ClosePreferenceStore`（`%APPDATA%\AirMirror\close-behavior.properties`，`synchronized` + `.tmp` + 原子替换，损坏/缺字段回落默认）、`CloseBehaviorController`、`CloseCoordinator` |
| `pc-client/src/main/kotlin/.../pc/CloseChoiceDialog.kt` | 模态询问框：标题「关闭 AirMirror PC」，按钮「最小化到托盘」（默认按钮）/「直接关闭应用」，复选框「记住此选择，下次不再提示」；Esc/右上角关闭返回 `null`（取消本次关闭） |
| `pc-client/src/main/kotlin/.../pc/PcSettingsMenu.kt` | `PcSettingsMenu`（`JMenu("设置(S)")` → `关闭窗口行为…`）与 `CloseSettingsDialog`（单选按钮组 + 「记住我的选择，关闭时不再提示」复选框 + 「完成」，改动即时生效并持久化，切换单选自动置记住） |
| `pc-client/src/main/kotlin/.../pc/PcTray.kt` | 系统托盘管理：`SystemTray.isSupported()` 判定、`TrayIcon` 双击/点击恢复、右键菜单「显示主窗口」「退出 AirMirror PC」、`show()` 幂等、图标不可用返回 `false` 由调用方降级为最小化到任务栏 |
| `pc-client/src/main/kotlin/.../pc/Main.kt` | `PcSenderFrame`：`DO_NOTHING_ON_CLOSE`、菜单栏前置「设置(S)」、`windowClosing → closeCoordinator.requestClose()`、`minimizeToTray()` / `restoreFromTray()` / `exitApplication()`（收尾多终端窗口、被控常驻条、投屏会话、发现线程、托盘图标后 `System.exit(0)`） |

持久化文件示例（勾选记住「直接关闭应用」后）：

```properties
remember_choice=true
close_action=exit_app
```

## 单测

命令：`.\gradlew.bat :pc-client:test --console=plain --offline`（`JAVA_HOME` 指向 JDK 17）。`CloseBehaviorTest` 16 项全部通过，报告见 `pc-client-test-CloseBehaviorTest.xml`，覆盖：默认值、键名往返与无残留 `.tmp`、损坏回落、`afterChoice` 语义、场景 A/B/C、未勾选不改配置、取消不动作、关掉记住后重新弹窗、并发更新一致性、询问框三用例、设置对话框即时持久化、菜单顺序（设置(S) 在前、帮助(H) 在后）、托盘显示/隐藏与无图标降级。

## 真实 GUI 实测

环境：Windows，150% 缩放，`javaw -classpath ...\release\build\pc-client\install\pc-client\lib\* io.github.wangnan05563.airmirror.pc.Main`，`APPDATA` 指向隔离目录 `C:\pyfix_tmp\am-t09230-probe\appdata`（预置 `onboarding.json` 跳过首启向导，不改动用户真实配置）。

1. **首次关闭弹询问框（未记住）**：对主窗口投递 `WM_CLOSE` → 弹出模态对话框（570×252 物理像素，标题/文案/两按钮/复选框正确，默认焦点「最小化到托盘」，见 `01-close-dialog.png`）；对对话框再发 `WM_CLOSE` → 视为取消，主窗口保持可见、进程存活。
2. **未勾选记住只执行不改配置**：再次关闭 → Enter 触发默认按钮「最小化到托盘」→ 主窗口隐藏（`vis=False`）、进程存活、系统出现 `SunAwtTrayIcon` 托盘窗口，`close-behavior.properties` 未创建；双击托盘图标后主窗口恢复可见、托盘图标移除。
3. **勾选记住并选最小化**：鼠标勾选「记住此选择，下次不再提示」（见 `02-dialog-remember-checked.png`）后点击「最小化到托盘」→ 主窗口隐藏、托盘图标出现，配置写入 `remember_choice=true`、`close_action=minimize_to_tray`。
4. **跨重启已记住**：结束进程后同一 `APPDATA` 重新启动，主窗口显示后投递 `WM_CLOSE` → 不再弹窗，直接隐藏到托盘，进程存活。
5. **设置菜单与直接退出路径**：因 RDP 会话下系统鼠标注入被前台窗口抢占（`SetCursorPos` 未生效、`SetForegroundWindow` 返回 `false`），改用进程内 Swing 驱动：调用正式入口 `Main.main` 启动真实 `PcSenderFrame`，在 EDT 上触发真实 `JMenuItem`（`name=settings-close-behavior`）打开真实 `CloseSettingsDialog`，再点击真实单选按钮。结果见 `settings-flow-transcript.txt`：菜单栏为 `设置(S) | 帮助(H)`；对话框初始为「最小化到托盘」选中、「直接关闭应用」未选、记住未选、配置文件不存在（`03-settings-dialog.png`）；点击「直接关闭应用」后立即落盘 `close_action=exit_app`、`remember_choice=true`，界面同步为「直接关闭应用」选中且记住被勾选（`04-settings-exit-selected.png`）；点击「完成」关闭对话框后投递 `WINDOW_CLOSING`，进程不弹窗直接退出并触发 `SHUTDOWN_HOOK_FIRED`（`System.exit(0)` 正常收尾）。

## 证据文件

| 文件 | 说明 |
| --- | --- |
| `00-main-window.png` | 主窗口 `PrintWindow` 截图（1200×810 物理像素），菜单栏可见「设置(S)」「帮助(H)」 |
| `01-close-dialog.png` | 关闭询问框截图：标题「关闭 AirMirror PC」、提示语、「最小化到托盘」「直接关闭应用」按钮与「记住此选择，下次不再提示」复选框 |
| `02-dialog-remember-checked.png` | 询问框勾选「记住此选择，下次不再提示」后的状态 |
| `03-settings-dialog.png` | 「设置(S) → 关闭窗口行为…」对话框初始态（最小化选中、记住未选） |
| `04-settings-exit-selected.png` | 在设置对话框切换「直接关闭应用」后的状态（单选切换为直接关闭、记住自动勾选） |
| `settings-flow-transcript.txt` | Swing 驱动实测日志：菜单结构、对话框打开/初始态/切换后持久化断言、关闭对话框与进程退出（`SHUTDOWN_HOOK_FIRED`） |
| `pc-client-test-CloseBehaviorTest.xml` | `CloseBehaviorTest` 16 项单测 JUnit XML 报告（`tests=16 skipped=0 failures=0 errors=0`） |

截图/日志均来自隔离 `APPDATA` 实测，不含真实投屏码、内网地址或设备序列号。

## 复现命令

```powershell
$env:JAVA_HOME='D:\tools\Java\zulu17.52.17-ca-jdk17.0.12-win_x64'
$env:GRADLE_USER_HOME='D:\UserData\Data_Gradle'
cd D:\Code\AirMirror
.\gradlew.bat :pc-client:test --console=plain --offline
.\gradlew.bat :pc-client:installDist --console=plain --offline
```

## 说明与边界

- 托盘图标双击恢复在 RDP 会话的托盘溢出区定位不稳定（`Shell_NotifyIconGetRect` 坐标随折叠区变化），已成功验证一次双击恢复；该行为亦由单测（托盘显示/隐藏/降级）与 `PcTray` 右键菜单实现覆盖。
- 设置菜单入口的实测为进程内 Swing 驱动（真实生产类与组件），非 OS 级鼠标点击；纯 OS 鼠标点击流程（询问框按钮/复选框）已在步骤 1～3 覆盖。