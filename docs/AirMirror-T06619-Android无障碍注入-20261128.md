# T06619 Android 无障碍注入服务 — 代码与设备验证（2026-11-28）

## 实现

- `P2AGestureTranslator`：把 CONTROL `input` 翻译为 `dispatchGesture` 路径或 `performGlobalAction`。
  - TAP DOWN/UP → 80ms 点按；
  - DRAG MOVE 聚合 → 200ms 路径，最多 10 点；
  - LONG → 600ms；
  - SCROLL 按 `dy` 生成屏幕中央 280ms 纵向滑动；
  - GLOBAL BACK/HOME/RECENTS → 全局动作；
  - 坐标越界返回 `coordinate_out_of_bounds`。
- `P2AInjectionPolicy`：API 24+、`ENABLED_ACCESSIBILITY_SERVICES` 精确匹配、`onServiceConnected` 已连接、屏幕交互且未锁屏；拒绝码依次 `unsupported`/`accessibility_revoked`/`desktop_locked`。
- `P2AAccessibilityService`：实现 `P2AInputSink`，内部路由 `P2AControlRouter`；`onInput` 注入前二次执行策略门禁；`dispatchGesture` 失败/取消最多重试 1 次；`onUnbind`/`onDestroy` 回调 `accessibility_revoked`；日志不输出坐标。
- `res/xml/airmirror_accessibility.xml`：`canPerformGestures=true`、`canRetrieveWindowContent=false`、`typeWindowStateChanged`、`notificationTimeout=100`。
- `AndroidManifest.xml`：注册 `BIND_ACCESSIBILITY_SERVICE` 服务及 meta-data。

## 单测

```
:app:testDebugUnitTest --tests '*P2AGestureTranslatorTest*' --tests '*P2AInjectionPolicyTest*'
P2AGestureTranslatorTest tests=7 failures=0 errors=0
P2AInjectionPolicyTest tests=6 failures=0 errors=0
BUILD SUCCESSFUL
```

## 模拟器实测（Android 14 / API 34）

安装 `AirMirror-0.1.0-m0-universal-debug.apk` 后启用服务：

```
adb shell settings put secure enabled_accessibility_services \
  io.github.wangnan05563.airmirror/io.github.wangnan05563.airmirror.p2a.P2AAccessibilityService
adb shell settings put secure accessibility_enabled 1
```

`adb shell dumpsys accessibility`：

```
Bound services:{Service[label=AirMirror 控制服务, feedbackType[FEEDBACK_GENERIC], capabilities=32,
  eventTypes=TYPE_WINDOW_STATE_CHANGED, notificationTimeout=100, requestA11yBtn=false]}
Enabled services:{{io.github.wangnan05563.airmirror/io.github.wangnan05563.airmirror.p2a.P2AAccessibilityService}}
Binding services:{}
Crashed services:{}
```

`capabilities=32` 即 `CAPABILITY_CAN_PERFORM_GESTURES`，无窗口内容读取能力；服务无崩溃。

`adb logcat -s AirMirrorP2AInput`：

```
11-28 11:03:26.382 20810 20810 I AirMirrorP2AInput: accessibility connected api=34
```

## 验证缺口

- 尚未通过真实 P2A 会话触发 `dispatchGesture` 注入（需要 PC 端发起控制请求并由 Android 授权页授权）；本轮已验证服务绑定、门禁逻辑与手势翻译单测，`verified=false` 待人工复验。
