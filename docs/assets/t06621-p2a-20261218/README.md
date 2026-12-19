# T06621 P2A 被控 overlay 标识 — 真机复核证据（2026-12-18）

关联任务：T06621「[PRD] 实现 P2A 被控 overlay 标识」；验收项 AC-15、AC-19。
代码基线：`f0a750c79e57eef1b1ecbaf84dfd157c7f2a5a13`（本轮只补验证证据，无生产代码改动）。
环境：物理真机 Samsung A2-sha256-86941738（`R5CR716VVEM`，Android 15 / API 35）+ PC `DESKTOP-N204S3J`（Windows 11）；`adb reverse tcp:41524 tcp:41523`；debug APK 由 `f0a750c` 构建。

## 文件索引

| 文件 | 内容 |
| --- | --- |
| `01-phone-timeout-auth.png` | 常规字体（`font_scale=0.9`，1440×3200@640dpi）P2A 授权卡全字段 + 30 秒倒计时 |
| `02-phone-timeout-terminal.png` | 30 秒不操作后手机顶部终止横幅「远程控制已停止：授权超时」 |
| `03-pc-timeout-terminal.png` | PC 窗口 `P2A · 被拒绝 · timeout`，投影帧同步显示超时终态 |
| `04-phone-active-normal.png` | 常规字体点击允许后：顶部紧凑横幅「电脑正在控制本机」+ 红色无文字停止圆钮 |
| `05-pc-active-normal.png` | 常规字体 PC 窗口 `P2A · 已授权 · ok` |
| `06-phone-stop-normal.png` | 常规字体点击手机停止按钮后，overlay 已隐藏 |
| `07-phone-200-authcard.png` | 系统 `font_scale=2.0`（200% 字体）授权卡：标题/设备/来源/操作范围/倒计时/拒绝/允许全部显示，无省略截断（标题与正文自动换行） |
| `08-phone-200-active.png` | 200% 字体控制态横幅与停止圆钮完整显示，无截断 |
| `09-phone-talkback-auth.png` | 开启 TalkBack 后授权卡带蓝色焦点框（29 秒倒计时全字段可见） |
| `10-phone-talkback-active.png` | 开启 TalkBack 后控制态顶部横幅（含停止按钮）带蓝色焦点框 |
| `11-phone-tv-auth.png` | 模拟 TV 布局（`wm size 1920x1080`、`wm density 320`）P2A 授权卡全字段 + 拒绝/允许按钮 |
| `12-phone-tv-active.png` | 模拟 TV 布局控制态：24sp 横幅「电脑正在控制本机」+ 红色停止圆钮，全屏无裁切 |
| `13-pc-tv-active.png` | 模拟 TV 布局连接成功后 PC 窗口 `P2A · 已授权 · ok` |
| `pc-p2a-dpad-timeout.log.txt` | 模拟 TV 布局会话的 PC 原始日志（含 30.147s 超时自动拒绝） |
| `phone-p2a-dpad-timeout.logcat.txt` | 同一会话的手机 logcat（`control_request`、`allowAt=1656,724 size=176x96`、`screen=1920x1080`） |

## 已实测结论

### AC-15 授权 / 标识 / 30 秒超时 / 1 秒停止

- **30 秒超时自动拒绝（真机双端）**：常规布局 PC 日志 `14:20:44.437 [p2a] state=requesting` → `14:21:14.623 [p2a] state=denied 被拒绝 · timeout`，耗时 **30.186s**（早于 PC 35s 兜底）；手机 logcat `AirMirrorCapture: p2a control op=control_request error=none`、`AirMirrorP2AOverlay: allowAt=912,1869 size=352x192`；超时后手机顶部显示「远程控制已停止：授权超时」，PC 窗口同步显示 `P2A · 被拒绝 · timeout` 且投影帧为同一终态横幅（`01`～`03`）。
- **30 秒超时原始日志复证（模拟 TV 布局）**：`pc-p2a-dpad-timeout.log.txt` 中 `14:40:34.510 [p2a] state=requesting` → `14:41:04.657 [p2a] state=denied 被拒绝 · timeout`，耗时 **30.147s**；`phone-p2a-dpad-timeout.logcat.txt` 显示 `14:40:55.150 p2a control op=control_request error=none`、`allowAt=1656,724 size=176x96`、`14:41:25.277 ... screen=1920x1080`（手机时钟比 PC 快约 20.6s，与 PC 超时时刻对应）。
- **常规字体授权→控制→停止**：PC `14:18:51.199 requesting` → `14:18:52.160 active 已授权 · ok`（约 0.96s）；点击手机停止圆钮中心 `(908,196)`（1440×3200）后 PC `14:19:35.428 state=stopped 被控端已停止 · user`，从 adb 注入到 PC 日志约 **198ms**（含 adb 注入耗时）。截图 `04`～`06`。
- **200% 字体授权→控制→停止**：`14:26:46.312 active 已授权 · ok`；点击停止 `(1115,163)` → `14:27:03.102 state=stopped 被控端已停止 · user`（约 **189ms**）。截图 `07`、`08`。
- **双端可见**：手机授权卡/紧凑控制横幅、PC 窗口 `P2A · 已授权 · ok` 及被控端停止后的 `P2A · 被拒绝/被控端已停止` 均同屏可见；超时终态横幅同时出现在手机投影帧与 PC 窗口。
- **说明**：手机在 Android 15 的系统 MediaProjection 权限对话框（AirMirror overlay 之前的一层系统 UI）在 200% 字体下按钮被系统布局挤出屏幕，需要上滑后点「开始」；这是系统权限对话框行为，不是 AirMirror 的 P2A 授权卡，P2A 授权卡本身在 200% 字体下无截断。

### AC-19 无障碍 / 字体 / TV 布局

- **200% 字体不截断**：`font_scale=2.0` 下 `07-phone-200-authcard.png` 中标题、设备、来源、操作范围、29 秒倒计时、拒绝/允许全部完整显示（标题与长句换行，无 `…`/截断）；`08-phone-200-active.png` 中「电脑正在控制本机」与红色停止圆钮完整显示。
- **TalkBack（部分实测，见下方缺口）**：启用 Samsung TalkBack（`com.samsung.android.accessibility.talkback/com.samsung.android.marvin.talkback.TalkBackService`），`dumpsys accessibility` 显示 `touchExplorationEnabled=true`；授权卡与控制态横幅均获得 TalkBack 蓝色焦点框（`09`、`10`）；logcat 捕获 TalkBack 播报「20 秒后自动拒绝」、`TalkBack 已开启`、`SamsungTTS` 合成记录；通过 adb 点击允许/停止可走通 `requesting → active → stopped`（`14:33:19.735 → 14:33:21.775 → 14:33:44.282`）。
- **TV 布局可读性（模拟 1920×1080，非物理 TV）**：通过 `adb shell wm size 1920x1080` + `wm density 320` 模拟横屏 TV 布局；`TvFocus.isTvMode` 在 `width>=1024 && width>height` 时为真，`P2AControlOverlayView.bannerTextSize()` 取 24sp（density 2 时 48px）。`11` 中授权卡全字段与两个按钮完整显示；`12` 中横幅 24sp 单行可读、停止圆钮完整；PC 窗口显示 `P2A · 已授权 · ok`（`13`）。模拟会话 PC 日志 `14:39:29.944 [auth] peer=A2-sha256-86941738 ... caps=0x13`、`14:39:30.021 requesting` → `14:39:31.639 active 已授权 · ok`（约 1.6s，迟发回包问题未复现），手机 logcat `allowAt=1656,724 size=176x96`、`banner safe insets top=136 bottom=96 screen=1920x1080`。

## 尚未闭环 / 诚实边界（保持 `verified=false`）

1. **TalkBack 全流程未完全闭环**：`adb shell input tap` 注入会绕过 TalkBack 触摸探索（桌面单次 tap 直接打开相机），上述授权/停止是“TalkBack 已开启 + adb 直接点击”证据；真实手指双击激活、单指滑动逐项朗读、焦点在授权卡各控件间完整遍历未能用 shell 复现（`sendevent /dev/input/event9` 被 SELinux 拒绝）。可确认无障碍节点描述/播报代码与蓝色焦点框存在，但不能宣称用户真实手势全流程已实测通过。
2. **TV 3 米可读未在物理 TV 实测**：无 Android TV 设备/AVD 可用；只在物理手机上用 1920×1080/320dpi 覆盖模拟 TV 横向布局并截图（24sp 字号与完整布局），无法验证真实 3 米视距、TV 遥控器与 TV 系统焦点行为。
3. **TV D-pad 授权未通过**：在模拟布局的授权请求态发送 `KEYCODE_DPAD_RIGHT` + `KEYCODE_DPAD_CENTER`，未触发允许或拒绝，30 秒后按超时拒绝收场（`pc-p2a-dpad-timeout.log.txt`）。与既有任务记录中“模拟器 `adb shell input keyevent 23` 未触发默认拒绝、判断为 `TYPE_ACCESSIBILITY_OVERLAY` 不接收 adb 注入按键”一致；真实 TV 遥控器/实体键盘需在 TV 环境复验，本轮不把 D-pad 计为通过。
4. **TV 会话日志覆盖**：模拟 TV 成功会话的 PC 原始日志在随后 D-pad 会话重启接收端时被覆盖；该会话有双端截图（`12`、`13`）和手机 logcat 摘录（同布局坐标/屏幕尺寸），D-pad 会话保留完整原始日志。