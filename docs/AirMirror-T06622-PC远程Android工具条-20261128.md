# T06622 PC 远程 Android 工具条 — 代码与渲染验证（2026-11-28）

## 实现

- `P2AControlDock.kt`：
  - `P2AControlAction`：返回 / Home / 最近任务 / 停止 / 退出控制，共 5 个主操作。
  - `P2AControlToolbar`：64px 高、Light surface；3 秒无操作自动隐藏；鼠标移动或点击按钮重新计时；按钮点击上报动作。
  - `P2AAutoHide`：纯时间状态（3000ms），不依赖 Swing Timer，可单测。
  - `P2AControlCommands`：导航动作编码为 `CONTROL input` 的 P2A global 帧（BACK/HOME/RECENTS），停止编码为 `CONTROL stop`（reason=user），复用 `ControlPacketCodec`。
- `P2AVideoView.kt` / `P2AVideoWindow`：
  - 顶部状态：设备名、`已连接/正在停止/已停止`、延迟 ms。
  - 中部 `P2AVideoView` 为唯一触控面；单击画面恢复工具条。
  - 底部工具条独立于视频区，不覆盖内容矩形；隐藏时连同 64px host 一起收起，视频区域随之扩展，不留空白条。
  - `bindSession(requestId, sender)` 绑定 P2A 请求后，导航/停止按协议编码发帧；`markStopped()` 记录从停止点击到传输层确认的耗时，>1000ms 在状态栏显式标记。
  - 初始窗口尺寸固定 1024×720，最小尺寸同值，缩放不挤压工具条。
- PC 默认 Light 主题：`#F4F6F8` 状态区/工具条底、`#E2E8F0` 导航按钮、红色 `#D93B3B` 停止按钮。

## 验证

```
:pc-client:compileKotlin                BUILD SUCCESSFUL
P2AControlDockTest                      tests=6 failures=0 errors=0
P2AControlWindowPreviewTest             tests=1 failures=0 errors=0
```

`P2AControlDockTest` 覆盖：5 个按钮与 64px 高度；点击回调与停止红色强调；3 秒自动隐藏及活动重置；global BACK 编解码；stop 帧；STOP 不能编成 global input。

`P2AControlWindowPreviewTest` 在非 headless 环境真实创建 1024×720 `P2AVideoWindow`：初始渲染 → 静置 3.2 秒断言工具条隐藏并截图 → 点击视频区断言工具条恢复并截图。三张图：

- `docs/assets/t06622-p2a-20261128/t06622-p2a-window.png`：初始会话页（设备、已授权、42ms、5 按钮）。
- `docs/assets/t06622-p2a-20261128/t06622-p2a-toolbar-autohide.png`：3 秒后工具条隐藏，视频区扩展。
- `docs/assets/t06622-p2a-20261128/t06622-p2a-toolbar-restored.png`：点击视频画面后工具条恢复。

## 验收映射（FR-15 / AC-15）

| 要求 | 落点 |
| --- | --- |
| 工具条 56–64dp、半透明 surface、3 秒自动淡出 | `P2AControlToolbar.HEIGHT_DP=64`、`P2AAutoHide(3000)` |
| 点击画面恢复工具条 | `P2AVideoWindow.videoView` MouseListener → `toolbar.reveal()` |
| 工具条独立于视频、不遮内容矩形 | `BorderLayout.SOUTH` + 隐藏时同步收起 host |
| 不超过 5 个主操作 | 返回 / Home / 最近任务 / 停止 / 退出控制 |
| PC Light、1024×720 起、缩放不挤压 | Light palette；`size/minimumSize=1024×720`；底部固定 64px |
| 顶部设备/方向/延迟状态 | `deviceLabel` + `statusLabel` + `latencyLabel` |
| 停止 1 秒内 | `markStopped()` 实测耗时；超 1 秒显式标记（传输层回执由联调保证） |

## 验证缺口

- `P2AVideoWindow` 仍未接入 `PcSenderFrame` 的生产入口；PC 侧尚无真实 P2A 传输会话，本轮只完成窗口/工具条/协议帧构造与渲染验证。
- 未与真实 Android 被控端联调，未验证真实 `control_result/control_stop` 网络回包与 1 秒停止端到端时延。
- 未在物理 TV / 10 英尺场景复测 24sp 文字与焦点环；本轮按 PC 桌面 AC-15 验收。
- `verified=false`，待 T06625 端到端验收复验。
