# T08601 投屏浮层文字在浅色主题下不可读：复验与修复

## 背景

上一轮（commit `1b67f2e`）把画质角标改成 `StatusColors.overlayText()` + `BAR_LAYER`，但用户复验仍反馈「提示信息背景底色和文字颜色还是很难辨认」。本轮按浅色主题复现后确认：`overlayText()` 当时返回 `Theme.TEXT_PRIMARY`，浅色主题下该值是深蓝黑 `#102033`；浮层背景在浅色主题下是 90% 黑，形成「黑底黑字」。这不是单个角标的问题，所有投屏画面之上的提示都受影响。

## 根因

- `Theme.TEXT_PRIMARY` 是主题语义色：Midnight 下是白，Light 下是 `#102033`。
- 投屏浮层的底色（`Theme.SCRIM` / `Theme.SCRIM_STRONG`）在两种主题下都是深色。
- 因此 `overlayText() = Theme.TEXT_PRIMARY` 在 Light 主题下必然对比度不足；上一轮单测还把「等于 Theme.TEXT_PRIMARY」写成了契约，反而锁死了缺陷。

## 修复（绝对路径 + 改动点）

- `D:\code\otherProjects\AirMirror\app\src\main\java\io\github\wangnan05563\airmirror\ui\StatusColors.kt`
  - 新增固定常量 `OVERLAY_TEXT = 0xFFFFFFFF`；`overlayText()` 不再跟随主题，始终返回纯白。
  - 保留 `BAR_LAYER` 作为浮层深底；浅色主题下为 90% 黑，深色主题下为 90% 深蓝，均与白字形成高对比。
- `...\ui\ReceiverActivity.kt`
  - `buildNameOverlay()`、`buildCornerHint()`：文字改 `StatusColors.overlayText()`，底色统一 `StatusColors.BAR_LAYER`（90% 深底）。
  - `buildRecoveryBar()`：文字改 `StatusColors.overlayText()`，不再用会随主题变深的 `textOf(RECOVERING)`。
  - `buildQualityBadge()` 已使用同一对令牌，本轮随 `overlayText()` 修正自动恢复正确。
- `...\ui\ControlOverlayView.kt`
  - A2P 控制条的状态文字、方向文字、停止按钮文字改 `StatusColors.overlayText()`；它们同样压在深色浮层上。
- 测试
  - `...\test\...\ui\OverlayHintContrastTest.kt`：改为断言浮层文字为纯白，并新增 `overlayTextIsThemeIndependent` 覆盖 Light/Midnight 两套主题。
  - `...\test\...\ui\StatusColorsTest.kt`：恢复条对比度断言改用 `overlayText()`。

## 验证（实测证据）

1. 单元测试：
   `.\\gradlew.bat --no-daemon "-Porg.gradle.java.installations.paths=..." :app:testDebugUnitTest --tests '*OverlayHintContrastTest' --tests '*StatusColorsTest'`
   结果：`BUILD SUCCESSFUL`，两组测试全部通过。
2. AVD 实测（`am_t07194`，Android 15，Light 主题 `cmd uimode night = no`）：
   - PC 发送端捕获纯黑窗口，以 720×1280 竖屏内容投到横屏接收端，触发「竖屏」角落提示。
   - 截图：`after-corner-hint-light-theme.png`（裁取提示框区域，避免带出 PC 桌面内容）。
   - 画面取样：文字最亮像素 `#FFFFFF`，提示底色 `#181819`，对比度约 18:1；提示清晰可读。
3. 取证说明：App 默认 `FLAG_SECURE`，截图期间临时用 `settings put global airmirror_debug_insecure 1` 放行，取证后已还原 `SecureWindow.kt`，该调试开关未进入提交。

## 验证缺口

- 未在物理真机复验（本轮无可用无线调试真机）；AVD 已复现 Light 主题根因并验证修复。
- 提示自动隐藏时长仍是 3 秒，未改为可配置；与本任务无关，未扩大改动。

## 本次回写

- 代码：`StatusColors.kt`、`ReceiverActivity.kt`、`ControlOverlayView.kt`、两个单测。
- 证据：本目录 README + 1 张截图。
- 任务状态：done + verified=false（等待真机/用户复验）。
