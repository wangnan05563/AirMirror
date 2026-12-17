# T09022 端到端控制提示风格统一证据（2026-12-17）

本目录保存按 T09022 风格统一改造后的取证图：

- `t09022-e2e-a2p-controller-default.png`：A2P 控制端（Android）默认顶部居中胶囊。
- `t09022-e2e-a2p-controller-dragged.png`：A2P 控制端顶部胶囊拖到右下后的夹紧效果，避让底部工具条。
- `t09022-e2e-pc-indicator.png`：A2P 被控端（PC）紧凑胶囊，仅一句「手机正在控制本机」+ 无文字红色停止图标。

## 自动化验证

- Android：`.\gradlew.bat --no-daemon :app:testDebugUnitTest --tests "*ControlOverlay*" -x checkDevicePii`
  - `ControlOverlayUiTest`：13 项通过；新增顶部胶囊四向拖拽夹紧、底部工具条避让、新会话复位用例。
  - `ControlOverlayPreviewTest`：输出默认/拖拽态 1080×1920 截图（本目录前两张）。
- PC：`.\gradlew.bat --no-daemon :pc-client:test --tests "*PcControlIndicatorControllerTest*" --tests "*PcUiUpgradePreviewTest*" -x checkDevicePii`
  - `PcControlIndicatorControllerTest`：7 项通过；覆盖顶部居中默认位置、工作区夹紧、单行简化文案、无文字停止按钮无障碍名称。
  - `PcUiUpgradePreviewTest`：输出 `t09022-e2e-pc-indicator.png`。

## 关联证据

- P2A（电脑控制手机）被控端真机截图与记录：`docs/assets/t09022-p2a-overlay-20261217/real-device-fix-20261217.md` 及同目录 6 张截图。
- 统一规范：`docs/design/AirMirror-规范-端到端控制提示风格-20261217.md`。