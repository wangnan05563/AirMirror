# T09022 / a28f24d 真机复验记录（2026-12-18）

## 复验范围

本轮验证走查修复提交 `a28f24d`（`fix: 按走查清单收口控制并发、视频队列、更新安全与浮层可达性`）后 P2A 被控端提示框的真机表现，重点确认：

- 控制态紧凑提示框默认位置（避让状态栏/挖孔，水平居中）；
- 提示框拖拽与跨安全区边界夹紧；
- 48dp 停止按钮触控容器与 36dp 视觉圆的实际尺寸及点击命中；
- 点击停止后 PC 状态与手机浮层收尾。

## 环境与安装包

- 手机：Samsung A2-sha256-86941738（Galaxy S21 5G），Android 15 / API 35，序列号 `A1-sha256-395146c8`，屏幕 1440×3200，density override 640（1dp=4px）。
- APK：基于 `a28f24d` 构建的 debug 包 `AirMirror-0.1.0-m0-universal-debug.apk`，7,761,199 bytes，`versionCode=261214001`，`versionName=0.1.0-m0`，SHA-256 `782B6A04F6DFA1A564D4817E173ACE33B348A975E613D19B5EF67E0CD42387D9`；`adb install -r` 覆盖安装成功。
- PC 接收端：`pc-client.bat --receive --port 41523 --headless 1 --p2a 1 --width 432 --height 960 --fps 6 --bitrate 1500 --seconds 1800`；手机 `adb reverse tcp:41524 tcp:41523` 转发到 PC 41523，控制请求由 PC 端发起。
- 无障碍：真机开启 AirMirror `P2AAccessibilityService` 后桌面/控制浮层可正常挂载（`TYPE_ACCESSIBILITY_OVERLAY`）。
- 触摸注入：`adb shell input tap/swipe`；窗口位置读取 `dumpsys window windows`；截图使用 `adb exec-out screencap -p`（SenderActivity 因 `FLAG_SECURE` 内容为黑，P2A 浮层窗口正常可见）。

## 复验结果

| 项目 | 实测 | 结论 |
| --- | --- | --- |
| 授权请求卡 | 手机弹出「电脑请求控制本机」授权卡，含控制设备 `DESKTOP-N204S3J`、来源、操作范围、倒计时与「拒绝/允许」；点击允许后 PC 侧 `[p2a] state=active 已授权 · ok` | 通过 |
| 控制态默认位置 | logcat：`banner safe insets top=102 bottom=192 screen=1440x3200`；`dumpsys window windows`：`mAttrs={(419,102)(601x192) gr=TOP START CENTER ... ty=ACCESSIBILITY_OVERLAY}`；窗口中心 x=719.5（屏幕宽 1440 居中），y=102 位于 102px 状态栏下方，底边 294px 未触底 | 通过：顶部居中、避让状态栏与底部导航栏 |
| 默认位置向下拖拽 | 从文案区 `(600,180)` 拖到 `(500,980)`（600ms）；窗口 `(419,102) → (321,893)`，高度保持 `192px`，全程未拉起通知栏/未触发系统手势 | 通过：任意文案区域可拖拽，不误触通知栏 |
| 拖到右下边界 | 从 `(500,989)` 拖到 `(1400,3000)`（800ms）；窗口 `(321,893) → (839,2816)`，即 `x=1440-601=839`、`y=3200-192(提示框)-192(导航栏)=2816` | 通过：右下角精确夹紧，不压导航栏、不出屏 |
| 拖到左上边界 | 从 `(1000,2912)` 拖到 `(6,104)`（800ms）；窗口 `(839,2816) → (0,102)`，即 `x=0`、`y=safeTop=102` | 通过：左上角精确夹紧，不进入状态栏/挖孔区 |
| 48dp 触控容器 / 36dp 视觉圆 | 默认态截图红色视觉圆像素边界 `x=836..979, y=126..269`，`144×144px = 36dp`（4x）；停止按钮窗口占位 `192×192px = 48dp`，即容器 x=812..1004、y=102..294，视觉圆居中内缩 24px（6dp） | 通过：尺寸与代码/走查修复一致 |
| 停止点击（触控容器外环） | 拖到左上角 `(0,102)` 后，在 48dp 触控容器内的外环点 `(400,198)` 点击（该点距视觉圆左缘 17px，位于 36dp 可视圆之外）；PC 日志 `[p2a] state=stopped 被控端已停止 · user`，手机侧 AirMirror 浮层窗口消失，截图仅剩系统栏 | 通过：48dp 触控容器有效，停止点击生效 |

## 截图证据

- 授权请求卡：[`t09022-a28f24d-20261218-auth-card.png`](t09022-a28f24d-20261218-auth-card.png)
- 控制态默认位置（顶部居中，419,102 / 601×192）：[`t09022-a28f24d-20261218-default.png`](t09022-a28f24d-20261218-default.png)
- 拖拽至屏幕中部（321,893）：[`t09022-a28f24d-20261218-drag-mid.png`](t09022-a28f24d-20261218-drag-mid.png)
- 拖拽至右下边界夹紧（839,2816）：[`t09022-a28f24d-20261218-drag-bottom-right.png`](t09022-a28f24d-20261218-drag-bottom-right.png)
- 拖拽至左上边界夹紧（0,102）：[`t09022-a28f24d-20261218-drag-top-left.png`](t09022-a28f24d-20261218-drag-top-left.png)
- 点击停止后浮层隐藏：[`t09022-a28f24d-20261218-stopped.png`](t09022-a28f24d-20261218-stopped.png)

## 结论与未覆盖

- 结论：T09022 在最新修复提交 `a28f24d` 的 debug 包上真机复验通过；默认位置、文本区拖拽、边界夹紧（含顶部安全区与底部导航栏避让）、48dp 触控容器与 36dp 视觉圆、外环点击停止均符合预期，PC 端同步收到 `stopped · user`。
- 未覆盖：多指并行拖拽（pointerId 切换）与横屏/旋转后的位置重算本轮未在真机单独执行，由单测覆盖（`P2AControlOverlay*` 相关测试）。
- 说明：本轮验收 APK 为 `a28f24d` 构建；验收时仓库已前进至 `23fb4c2`，其中 `P2AControlOverlayView.kt`、`P2AControlOverlayController.kt`、`P2AControlOverlayGeometry.kt` 与 `a28f24d` 一致（`git diff` 无差异），结论对当前 HEAD 的浮层布局同样成立。