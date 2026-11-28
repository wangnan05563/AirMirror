# T06621 P2A 被控端 overlay 标识

- 任务：T06621「P2A 被控端 overlay 标识（授权弹窗 + 控制 banner + 停止）」
- 项目：AirMirror三期
- 日期：2026-11-28
- PRD：`AirMirror 跨终端远程控制 PRD v1.2`
- 依据：FR-14 AccessibilityService overlay、FR-15 被控端授权/停止、AC-15 授权 30 秒超时与 1 秒停止、AC-19 TalkBack/200% 字体/TV 可读

## 实现

### 授权弹窗（请求态）

- `P2AControlOverlayCopy`
  - 固定 30 秒超时文案：`N 秒后自动拒绝`
  - 设备名、来源（同一局域网 · 已通过投屏授权）、操作范围（点击/拖拽/长按/滚动/返回/Home/最近任务）
  - 允许/拒绝/停止的无障碍描述
  - 终止原因收敛：`timeout/lock/projection_revoked/accessibility_revoked/conflict/control_disabled/session_ended/error/denied/user`，未知异常只显示「远程控制已停止」，不暴露原始异常文本
- `P2AControlOverlayView`
  - 全屏遮罩 + 居中授权卡，`Button` 最小 48dp；字号使用 SP，正文 `maxLines=Int.MAX_VALUE`、无 ellipsize
  - 默认焦点在「拒绝」：`denyAction.requestFocus()`，并在窗口就绪后 `post`/`postDelayed(120ms)` 兜底重试，避免浮层刚挂载时焦点落空
  - 控制态顶部常驻 banner + 48dp「停止」；终止态隐藏停止按钮，2.5 秒后自动隐藏
  - 全部可访问性文案通过 `A11y.describe`/`A11y.announce`，倒计时用 live region

### Overlay 宿主与状态机

- `P2AControlOverlayController`
  - `WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY`
  - `FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN | FLAG_LAYOUT_NO_LIMITS`
  - 一次 `addView` 后复用；`tick` 每秒递减，30 秒触发 `onTimeout`
  - 不申请 `SYSTEM_ALERT_WINDOW`
- `P2AAccessibilityService`
  - `onServiceConnected` 创建 overlay，注册 `P2AControlInbox.controller`
  - `onRequest` → 弹授权卡；浮层挂载失败时直接 `denyPending("error")`，不允许“无可见授权”的控制
  - 允许 → `router.authorize()` → `showActive()` → 回 `control_result allow=1`
  - 拒绝/超时 → `router.deny()` → `showTerminal()` → 回 `control_result allow=0`
  - 本机停止 → `router.stop(requestId,"user")` → 回 `control_stop reason=user` → 立即 `hide()`
  - `onUnbind/onDestroy` → `teardown()`，清理 controller、overlay 与 pending/active 请求

### 传输层接线

- `P2AControlInbox` 新增 `sender/controller/receive/send`
- `ReceiverSession`
  - 活动连接建立时注册 `sender`，连接释放时清空
  - `onControl` 先按 `ControlPacketCodec` 严格解码；P2A 方向帧交给 `P2AControlInbox.receive()`，旧 pause/resume 继续走 `SessionControl`
- `P2AControlRouter.Request` 增加 `nonce`，用于回包时按原 nonce 校验
- `ControlUiCopy` 按方向拆分 P2A 文案：`电脑请求控制本机` / `电脑正在控制本机 · 设备` / `本机已拒绝电脑控制`，请求态停止标签改为「拒绝控制」

### Debug 复核入口（仅 debug 包）

- `P2ADebugReceiver` + `app/src/debug/AndroidManifest.xml`
- action：`io.github.wangnan05563.airmirror.DEBUG_P2A_ROUTE`
- 支持 `payload`（query 形式，adb shell 易被 `&` 截断）与 `payload64`（Base64，推荐）；后者解决实机注入 `bad_payload` 的载荷截断问题

## 验证

### 单元测试（`:app:testDebugUnitTest --offline`）

| 测试 | 数量 | 结果 |
|---|---:|---|
| `P2AControlOverlayCopyTest` | 3 | 全过 |
| `P2AControlOverlayUiTest` | 5 | 全过 |
| `P2AControlRouterTest` | 8 | 全过 |
| `ControlUiCopyTest` | 8 | 全过 |
| 合计 | 24 | 0 failure / 0 error |

覆盖：30 秒文案、设备/来源/操作范围、默认拒绝焦点、48dp 停止、200% 字体不截断、终止原因不暴露异常、P2A 方向互斥与 requestId 门禁。

### 构建

```powershell
$env:JAVA_HOME='E:\Android\jdk17\jdk-17.0.20.1+1'
.\gradlew.bat :app:assembleDebug --offline --console=plain
```

结果：`BUILD SUCCESSFUL`，产物 `release\build\app\outputs\apk\debug\AirMirror-0.1.0-m0-universal-debug.apk`。

### Android 14 模拟器实测（`emulator-5554`，API 34）

前置：
- 安装 debug APK，启用并绑定 `io.github.wangnan05563.airmirror/.p2a.P2AAccessibilityService`
- `dumpsys accessibility`：`capabilities=32`、无崩溃

注入请求（Base64，载荷 137 字节）：

```text
op=control_request&direction=p2a&role=controller&from=PC&sid=s1
&requestId=req0123456789abcd&nonce=nonce0123456789a&controllerType=desktop
```

实测结果：

1. 授权弹窗：全屏遮罩显示「电脑请求控制本机」、设备/来源/操作范围、`29 秒后自动拒绝`、拒绝/允许按钮；`dumpsys window` 的 `mCurrentFocus` 为 AirMirror overlay 窗口。见 `assets/t06621-p2a-20261128/t06621-p2a-auth-30s.png`。
2. 允许：点击「允许」后授权卡消失，顶部出现「电脑正在控制本机 · 控制设备：PC · 可随时停止」+ 48dp「停止」；可覆盖在其它应用之上。见 `assets/t06621-p2a-20261128/t06621-p2a-active.png`。
3. 本机停止：点击「停止」后 300ms 内 overlay 消失，无残留 banner。见 `assets/t06621-p2a-20261128/t06621-p2a-stop.png`。
4. 授权超时：不操作等待 30 秒，授权卡自动转终止 banner「远程控制已停止：授权超时」，停止按钮隐藏，2.5 秒后自动隐藏。见 `assets/t06621-p2a-20261128/t06621-p2a-timeout.png`。

### 已知限制

- 模拟器上用 `adb shell input keyevent 23`（DPAD_CENTER）未能触发默认「拒绝」按钮；`dumpsys window` 已确认 overlay 持有窗口焦点，Robolectric 也验证 `denyAction.isFocused()`。判断为 `TYPE_ACCESSIBILITY_OVERLAY` 不接收 adb 注入的按键事件，TV 遥控器/实体键盘需在 TV AVD 或真机复测；本轮 AC-19 仅验证可读性（字号/不截断/TalkBack 描述），未验证 D-pad 操作。
- 本轮未接真实 PC 端 `HELLO_ACK` 抓包与真实控制链路；`control_result/control_stop` 的回包编码与发送路径由单测和代码走查覆盖，端到端网络回包仍待 T06622/T06625 联调。
