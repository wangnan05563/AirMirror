# AirMirror 远程控手机顶部提示框优化（T09022）

> 适用：P2A 被控端「电脑控制手机」控制态顶部提示框（`P2AControlOverlayView` / `P2AControlOverlayController`）。
> 依据：T09022「远程控手机提示框UI优化与拖拽」；对齐 T08730 已签字的顶部提示条紧凑风格。

## 1. 结论与最终设计

| 项 | 取值 |
| --- | --- |
| 默认位置 | 紧贴状态栏/挖孔下方（`y = 顶部系统栏安全 inset`），水平居中；手机/平板左右至少保留 `10dp` 安全边距 |
| 宽度 | 按内容收缩（`WRAP_CONTENT` 实测后显式设置窗口宽度），上限为 `屏宽 - 2×10dp` |
| 高度 | 约 `44dp`（上下内边距各 `4dp` + `36dp` 图标按钮；411dp/420dpi 渲染实测 `404×114px`，约 `154×43dp`） |
| 背景 | `Theme.SCRIM_STRONG`（90% 不透明深色）+ `Theme.RADIUS_DIALOG_DP`（24dp）圆角胶囊，轻量半透明、避免压住画面 |
| 可见文案 | 仅一句核心状态：`电脑正在控制本机`（手机 12sp / TV 24sp，恒白 `Theme.TEXT_ON_DARK`，加粗，最多 2 行不省略） |
| 停止按钮 | 无可见文字的 `36×36dp` 红色圆形图标按钮（`Theme.DANGER`，圆角 18dp），图标复用 `app/src/main/res/drawable/ic_control_stop.xml` 的 24dp 实心圆角方块（几何取自 Lucide，ISC 许可，见 `AirMirror-规范-图标与提示-T08730.md`），图标恒白 |
| 停止按钮可达性 | 长按 tooltip：`停止控制`；读屏：`停止远程控制，立即释放鼠标与手势` |
| 读屏/播报 | 顶部文本读屏描述仍包含控制设备：`电脑正在控制本机，控制设备：<from>。停止远程控制，立即释放鼠标与手势`；播报 `电脑正在控制本机，可点停止立即退出` |

可见设备名与「可随时停止」冗余描述已从顶部横幅移除，设备名仅保留在读屏描述与授权弹窗中。

## 2. 布局实现

- `P2AControlOverlayView.kt`
  - 横幅 `LinearLayout` 改为 `WRAP_CONTENT`，内边距 `12/4/4/4dp`，文字与 36dp 停止按钮间距 `8dp`，不再用 `weight` 铺满整行；
  - 停止按钮 `text=""`，通过 `InsetDrawable` 把 24dp `ic_control_stop` 在 36dp 圆内居中；`TooltipCompat` 配「停止控制」，`A11y.describe` 配动作描述；
  - 可见文案只显示 `P2AControlOverlayCopy.activeTitle()`（`电脑正在控制本机`）。
- `P2AControlOverlayController.kt`
  - **请求态/授权弹窗**：保持全屏 `MATCH_PARENT × MATCH_PARENT` 且可聚焦，展示遮罩、范围与「拒绝/允许」；
  - **控制态/终态**：窗口切成内容大小（按实测宽高设置 `LayoutParams.width/height`），并加 `FLAG_NOT_FOCUSABLE` + `FLAG_NOT_TOUCH_MODAL`，窗口仅覆盖提示框本身——提示框外触摸与返回键穿透到底层应用，同时窗口不抢焦点；
  - 默认位置：`P2AControlOverlayGeometry.defaultPosition()` 按 `x=(screenWidth-bannerWidth)/2` 居中并夹在左右 `10dp` 安全边距内；顶部偏移取状态栏与挖孔安全 inset（API 30+ 读 `WindowManager.currentWindowMetrics.windowInsets`，低版本回退 `status_bar_height` 资源），避免与状态栏同带及向下拖拽被系统通知栏手势抢占；
  - 每次进入控制态重置为顶部居中；同一控制会话内用户拖拽后保留位置，终止提示若未拖拽则重新居中，已拖拽则保留并夹紧。

## 3. 拖拽交互与边界

- 触发范围：提示框任意文案/空白区域（`banner` 根布局 `OnTouchListener`）；`stopAction` 是子按钮，优先消费点击，不会误触发拖拽。
- 判定：`ACTION_DOWN` 记录 `rawX/rawY`，位移超过系统 `touchSlop` 后开始拖拽；`ACTION_MOVE` 把「按下点到当前点的总位移」交给 Controller，按 `dragStart + (dx,dy)` 更新窗口 `LayoutParams.x/y` 并调用 `WindowManager.updateViewLayout`，无额外动画延迟。
- 边界（`P2AControlOverlayGeometry.clamp()`）：水平 `x ∈ [0, screenWidth - bannerWidth]`；垂直 `y ∈ [safeTop, screenHeight - bannerHeight - safeBottom]`，其中 `safeTop/safeBottom` 为状态栏/挖孔与导航栏安全 inset；不允许拖出屏幕或压住系统栏，不回弹、不自动吸边，松手停在用户放置处。
- 拖拽期间若提示框变宽（例如切到终态文案），在保留原位置的基础上重新夹紧，保证不越界。

## 4. 验证与证据

- 渲染截图（Robolectric NATIVE 真实绘制，浅色背景模拟应用画面）：
  - `docs/assets/t09022-p2a-overlay-20261217/t09022-p2a-banner-active-default.png`：默认顶部居中，实测 `404×114px`（约 `154×43dp`），`x=337`、`y=0`（1080px 宽屏）；
  - `docs/assets/t09022-p2a-overlay-20261217/t09022-p2a-banner-active-dragged.png`：拖拽到右下方后的位置，仍在屏幕范围内。
- 单测/控制器测试：`P2AControlOverlayCopyTest`、`P2AControlOverlayUiTest`、`P2AControlOverlayGeometryTest`、`P2AControlOverlayControllerTest`、`P2AControlOverlayPreviewTest`。
  - 覆盖：可见文案精简、无文字停止图标、36dp 触控区/圆角/高度约束、拖拽回调、默认居中与边距、窗口全屏→紧凑/not-focusable 切换、拖拽更新与屏幕边界夹紧、200% 字号。
- 复现命令（JDK 17）：
  ```
  .\gradlew.bat :app:testDebugUnitTest --tests "*P2AControlOverlay*" -x checkDevicePii
  ```

## 5. 验收对照

| 验收项 | 结果 |
| --- | --- |
| 提示框默认位于屏幕正上方，左右留有间距 | 通过（贴状态栏下方居中、左右 ≥10dp，避让系统栏/挖孔） |
| 停止按钮为无名称开源图标 | 通过（`text=""`、`ic_control_stop`、36dp 红圆按钮，tooltip/读屏名保留） |
| 文字内容简短 | 通过（仅显示 `电脑正在控制本机`，设备名/说明移到读屏） |
| 支持自由拖拽且遮挡明显减弱 | 通过（横幅实测约 154×43dp 胶囊 + 窗口不抢焦点、窗外触摸穿透；拖拽避让系统栏且在可用区域内自由移动） |

## 6. 真机验收记录

1. 2026-12-17 Galaxy S21 5G（Android 15，1440×3200，640dpi）真机补验发现：默认 `y=0` 与状态栏同带，向下拖拽被系统通知栏手势抢占；拖到右下角压住三键导航栏。已修复为状态栏/挖孔与导航栏安全 inset 避让，并补充真机复验截图。
2. 历史 Robolectric 渲染证据仍保留：`docs/assets/t09022-p2a-overlay-20261217/`；真机修复前后记录与截图见同目录 `real-device-20261217.md` 及 `real-device-fix-20261217.md`。
3. PC 鼠标 `GestureDescription` 真实拖拽仍未单独执行；T06622 授权迟到激活为独立缺陷，未在本任务中修复。