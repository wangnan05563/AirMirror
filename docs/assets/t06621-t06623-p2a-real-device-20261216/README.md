# T06621 / T06622 / T06623 真机 PC↔Android P2A 联调复核（2026-12-16）

本目录是 2026-12-16 在物理 Android 真机上对 P2A 授权、被控标识、PC 远程 Android 窗口/工具条、停止与锁屏停止的实测留证。本轮只做联调核验与缺陷登记，未修改生产代码。T06621 / T06622 / T06623 保持 `done + verified=false`，不补标。

## 环境

- PC：`DESKTOP-N204S3J`，Windows 11 企业版 10.0.26200，JDK 17（`zulu17.52.17`），屏幕 1280×800 @150% DPI。
- 真机：Samsung `A2-sha256-86941738`（`R5CR716VVEM`），Android 15 / API 35，`wm size 1440x3200`、density override 640；应用包 `io.github.wangnan05563.airmirror`。
- 构建基线：`04182d5`，N204 执行 `:app:assembleDebug :pc-client:installDist --offline` 成功并安装 debug APK。
- 传输：LAN，PC 监听 41523，手机通过 `adb reverse tcp:41524 tcp:41523` 连接 `127.0.0.1:41524` + 6 位投屏码；无障碍服务 `io.github.wangnan05563.airmirror/.p2a.P2AAccessibilityService` 已绑定（`dumpsys accessibility` 可见 `capabilities=32`）。
- PC 接收端：`pc-client` 生产 P2A 入口 `--receive p2a 1 p2a-home 0 headless 0 advertise 0 width 432 height 960 fps 6 bitrate 1500 port 41523 seconds 0 metrics-file …`，Java 参数 `-Dsun.java2d.uiScale=1`；窗口标题 `远程 Android · A2-sha256-86941738`。
- 手机时钟比 PC 快约 20.75 秒（下文手机 logcat 时间换算到 PC 时已扣除该偏移）。

## 实测结果

### 1. 认证、能力声明与授权界面（T06621 / T06622）

- PC 日志 `pc5_ts.log` 23:44:00.302：`[auth] peer=A2-sha256-86941738 device=am-c342a9b8ae7a4d57 ver=1 caps=0x13 secure=true`，随后 `[p2a] state=requesting 已发送控制请求`。`caps=0x13` = H264 + AAC + CONTROL_P2A。
- 手机 logcat `phone_p2a_logcat.txt` 23:44:21.049（PC 约 23:44:00.55）：`p2a control op=control_request error=none`；`AirMirrorP2AOverlay: allowAt=912,1869 size=352x192 denyAt=344,56`。
- 授权卡：`t06621-p2a-auth-card.png` 显示「电脑请求控制本机 / 控制设备：DESKTOP-N204S3J / 来源：同一局域网·已通过投屏授权 / 操作范围：点击、拖拽、长按、滚动、返回、Home、最近任务 / 21 秒后自动拒绝 / 拒绝 / 允许」。
- 允许后真机顶部常驻 banner：`t06621-p2a-active-banner.png` 显示「电脑正在控制本机 · 控制设备：DESKTOP-N204S3J · 可随时停止 [停止]」。
- FGS 通知栏：`t06621-fgs-notification.jpg` 可见「AirMirror 正在共享屏幕 — 正在共享屏幕给 PC · 点击停止」。
- 时序异常：本次 PC 于 23:44:05.382 点击真机「允许」，但直到 23:44:51.891 才收到 `state=active`（46.5 秒）；期间 PC 已在 23:44:37.223 触发 `state=timeout 控制请求超时`（`REQUEST_TIMEOUT_MS=35s`），随后迟到的控制回包又把状态切回 `active`。第一次 pc5 会话同样出现 23:39:35.791 requesting → 23:40:12.619 timeout → 23:40:27.646 active。等待期间 `videoDecoded=0`（`FfmpegStreamDecoder` 前 50 帧预热），怀疑低帧率静态画面下控制回包处理被解码预热阻塞，未定位到最终根因。

### 2. PC 远程 Android 窗口与工具条（T06622）

窗口与工具条：`t06622-pc-window-active.png` 显示 `远程 Android · A2-sha256-86941738`、头部 `P2A · 已连接 · A2-sha256-86941738`、底部 5 按钮 `返回 / Home / 最近任务 / 停止 / 退出控制`，视频区与真机画面一致。

| 工具条操作 | PC 操作时刻 | 手机侧证据 | 实际结果 | 判定 |
|---|---|---|---|---|
| Home | 23:45:30.826 | logcat 23:45:51.722 `p2a control op=input error=none`；topResumedActivity 变为 `com.sec.android.app.launcher/.activities.LauncherActivity`；`t06622-pc-toolbar-home.png` | 真机回到桌面，PC 视频同步显示桌面 | 通过 |
| 最近任务 | 23:45:47.739 | logcat 23:46:08.650 `p2a control op=input error=none`；top 变为 `RecentsActivity`；`t06622-pc-toolbar-recents.png`、`t06622-phone-recents.jpg` | 双端均显示三星最近任务界面 | 通过 |
| 返回 | 23:49:54.138（计算器页） | logcat 23:50:15.041 `p2a control op=input error=none`；metrics `inputCount` 5→6；`t06622-pc-toolbar-back-noop.png` | 手机仍停留计算器，页面无变化；此前在最近任务页点返回同样无效果（logcat 23:46:24.839 op=input）。控制：停留在计算器时 `adb shell input keyevent 4` 也无法返回，overlay 消失后普通输入才恢复 | **未通过** |
| 视频区触摸 | 23:51:19.194 点击计算器数字 5 | logcat 23:51:40.123 / 23:51:40.137 两条 `op=input error=none`；metrics `inputCount` 6→8、`inputP95Ms=3ms` | 停止后空闲截图 `t06622-phone-stopped-idle.jpg` 显示计算器仍为空白（PC 点击未落到应用）；随后 adb tap 数字 5 后 `t06622-phone-after-stop-tap5.jpg` 才显示数字 5 | **未通过** |
| 停止 | 23:51:41.820 | PC 23:51:41.964 `[p2a] state=stopped 已停止 · user`（**144ms**）；手机 logcat 23:52:02.699 `p2a control op=control_stop error=none`（约 129ms 后到端）；`t06622-phone-stop-banner.jpg` → `t06622-phone-stopped-idle.jpg` | 手机端显示「远程控制已停止：用户已停止」后自动消失，触摸恢复；PC 端状态变量变 `stopped`，但窗口头部仍是 `已连接 · A2-sha256-86941738`（`t06622-pc-toolbar-stop.png`），未出现 `markStopped()` 的「已停止 · 144ms」文案 | 停止功能通过（144ms ≤1s）；**PC 显示文案未通过** |
| 退出控制 | 23:52:28.102 | 窗口关闭，主窗口 `AirMirror 接收端 · DESKTOP-N204S3J` 恢复；Java 进程仍存活；PC 日志无新状态行；`pc5-metrics.json` 23:52:29.793 `p2aState=stopped`，`videoReceived` 由 3415 增至 3792 | 仅销毁远程 Android 窗口；PC↔手机视频流与采集会话继续，未向手机发送停止/断开 | **未通过** |

补充：`P2AControlOverlayController.kt` 的 overlay 窗口只设置 `FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`，未设置 `FLAG_NOT_FOCUSABLE`，且 `P2AControlOverlayView` 的视图 `isFocusable=true`。与上述「返回键无效、PC 触摸/ADB 触摸在控制中无效、停止后立刻恢复」现象一致，怀疑 active 全屏 overlay 抢占焦点/触摸；需后续隔离复现并修复。

其他观察：1280×800 @150% DPI 下默认窗口物理位置 (448,204)-(1472,924) 超出屏幕、底部工具条被切掉；手动 `SetWindowPos` 移到 (0,0) 后完整可见。Settings 页面在投屏中显示黑屏提示「为安全起见，在屏幕共享画面中处于隐藏状态的应用内容」（Android 15 敏感内容遮罩，非本缺陷）。

### 3. 锁屏停止与生命周期（T06623）

- 锁屏停止（pc3 会话，`pc3_ts.log`）：23:29:33.348 `[auth] … caps=0x13 secure=true` → 23:30:24.875 `state=active` → 手机按电源键锁屏（PC 23:31:33.658）→ 手机 logcat 现场观测 `AirMirrorP2AInput: screen locked; stop active request=4f931b8c254f42aa9238306dc57dc2ec` → PC 23:31:35.994 `[p2a] state=stopped 被控端已停止 · lock`（按现场记录，手机停止事件到 PC 约 31ms）→ 23:31:36.560 `[bye]` / `[session] closed`。锁屏后 `t06623-lock-after.jpg` 全黑无控制条；`t06623-unlock-after.jpg` 解锁回桌面，PC 状态保持 stopped，未自动恢复控制。手机侧该次 logcat 原文未单独落盘（后续 `logcat -c` 已清），此处保留 PC 侧原始日志与截图。
- 本机停止（pc2 会话，`pc2_ts.log`）：手机浮层点「停止」23:23:35.300（手机时间），PC 23:23:35.523 `[p2a] state=stopped 被控端已停止 · user`，约 223ms。
- 重连复核：每次 force-stop 手机应用后重新发起 SenderActivity，PC 端日志均重新出现 `[p2a] state=requesting 已发送控制请求`，真机重新弹出授权卡，必须再次点「允许」才进入 active（23:44:00 这一次已记录），未见自动复用上次授权。
- FGS 通知可见性见 `t06621-fgs-notification.jpg`。

## 本轮结论与缺陷登记（未改代码）

1. **P2A active overlay 阻断返回键与触摸注入（高）**：Home/最近任务等 global 操作可用，但返回键与画面触摸均无法作用到下层应用；停止后立即恢复。涉及 `P2AControlOverlayController.kt` 窗口 flags / `P2AControlOverlayView.kt` 焦点属性。
2. **PC 控制请求在解码预热期延迟到 34–55 秒才 active（高）**：`P2A · state=timeout` 35 秒先超时，随后迟到回包又切回 active；影响 AC-15「授权/1 秒停止」体验与状态机正确性。
3. **PC 停止耗时文案不显示（中）**：`PcReceiveEngine` 未调用 `P2AVideoWindow.markStopped()`，窗口头部的停止状态每帧被 `showFrame` 的 `已连接 · peer` 覆盖。
4. **退出控制不结束会话（中）**：`PcReceiveEngine` 未接入 `P2AVideoWindow.onExit/onStop`，点退出只 `dispose()` 窗口，视频流继续。
5. **默认窗口在小屏/150% DPI 下越界（中低）**：工具条初始被裁到屏外。

## 对应任务缺口（保持 `verified=false`）

- **T06621（AC-15 / AC-19）**：本轮补了真实 PC `HELLO_ACK caps=0x13`、真实 control_request/allow/active 异常时序、真机授权卡/常驻 banner/FGS 通知截图；仍缺 30 秒超时自动拒绝的真实双端回包、TalkBack 全流程、TV D-pad/3 米可读复测。
- **T06622（AC-15）**：工具条已在真实 P2A 会话中显示并驱动 Home/最近任务/停止；但返回键与画面触摸被 overlay 阻断、停止文案不显示、退出控制不结束会话，AC-15 未通过；30 秒超时/双端状态文案仍待修后复验。
- **T06623（AC-23 / AC-24）**：本轮补了真实锁屏 `control_stop reason=lock` → PC `state=stopped 被控端已停止 · lock`、FGS 通知截图、重连重新授权；仍缺撤销 MediaProjection、关闭无障碍、进程被杀 1 秒内停注入/PC 对应状态的真实计时。