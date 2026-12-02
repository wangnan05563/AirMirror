# T06956 A2P 控制态接线证据

日期：2026-12-03
构建：`AirMirror-0.1.0-m0-universal-debug.apk`
设备：API 35 真机，1440 × 3200，系统栏可见

## 结论

`ControlOverlayView` 不再是无调用方的死代码。A2P 控制会话的请求、允许、停止三个节点已经接到
`ReceiverActivity`：页面收到 `control_request` 后记录会话身份，收到 `control_result allow=true`
后渲染 ACTIVE 控制条，收到 `control_stop` 后隐藏控制条；页面上的「停止控制」会把停止动作交回
`P2AAccessibilityService`，由服务收口 router 并回 `control_stop`。

真机上完成了一次不经过调试 UI 注入的真实请求链路：

1. `control_request` 进入 `P2ADebugReceiver`，服务路由返回 `routed error=none`；
2. 页面日志 `control request received id=...`；
3. 系统授权浮层默认聚焦「拒绝」，TAB + DPAD_CENTER 切到并触发「允许控制」；
4. 页面日志 `control active id=...`，同一时刻窗口焦点切到无障碍浮层；
5. 发送 `control_stop` 后，页面日志 `control stopped reason=user`，浮层退出。

## 按钮级证据

真实请求链路无法用 `uiautomator dump` 取按钮 bounds：dump 会注册
`UiTestAutomationService`，系统随即解绑 AirMirror 无障碍服务，授权浮层与页面控制条都会被撤掉。
因此按钮 bounds 使用同版本 APK 的 debug-only 注入入口 `DEBUG_CONTROL_UI` 取得，走的是
`ReceiverActivity` 里同一个 `ControlOverlayView` 实例、同一个 `renderControlState` 路径。

ACTIVE 状态下 uiautomator 读到：

| 节点 | bounds |
| --- | --- |
| 状态条「电脑正在控制本机 · 调试电脑」 | `[42,147][1076,219]` |
| 停止控制 | `[1076,130][1412,298]` |
| 退出控制 | `[412,2843][720,3011]` |
| 手势提示 | `[720,2843][1028,3011]` |

系统栏 Insets 同时为：

- `statusBars frame=[0,0][1440,102] visible=true`
- `navigationBars frame=[0,3032][1440,3200] visible=true`

顶栏停止键距状态栏 28px，底部工具条距导航栏 21px，按钮没有压到系统栏。

重复注入 ACTIVE 三次后，uiautomator 中「停止控制」「退出控制」「手势提示」仍各只有一个文本
节点，未出现重复控件。点击「退出控制」后，控制条文本全部消失，页面回到待连接状态
（`SMG9980-16`、投屏码、更多信息、显示设置）。

## 单元测试

`ControlOverlayUiTest` 8 个用例全部通过，覆盖 ACTIVE 状态条/停止按钮 48dp、点击停止切
STOPPED、REQUESTED 取消、工具栏只有退出与手势、退出隐藏、200% 字号、IDLE 隐藏，以及重复
ACTIVE render 单实例。

## 文件

- `active-debug.xml`：debug 注入 ACTIVE 后的 uiautomator 层级，含上表 bounds。
- `exit-debug.xml`：点击「退出控制」后的层级，控制条已隐藏。
- `active-window-excerpt.txt`：ACTIVE 时 `dumpsys window` 的焦点与系统栏 Insets 摘录。
- `real-flow.txt`：真实请求 → 允许 → ACTIVE → control_stop → 停止的 logcat 摘录。
- `after-stop-window.txt`：停止后的窗口焦点。
- `ControlOverlayUiTest.xml`：单测报告，`tests=8 failures=0 errors=0`。
- `build-and-test.txt`：`assembleDebug` 与 `ControlOverlayUiTest` 的最终构建/测试日志，`BUILD SUCCESSFUL`。

## 说明

- `screencap` 在 `FLAG_SECURE` 下是全黑图，未作为视觉证据入库；uiautomator 层级与窗口
  Insets 是本任务的按钮级证据。
- 真机取证期间临时开启了 AirMirror 无障碍服务与控制开关；原无障碍服务列表已备份，
  取证结束后可恢复。
- 本证据不包含设备序列号、机型名、设备名或内网地址。
