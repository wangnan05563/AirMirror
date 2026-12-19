# T06622 PC 远程 Android 工具条 — 真机复验记录（2026-12-18）

## 本轮修复

- `P2AController`：仅 `REQUESTING` 接受 `OP_RESULT`，迟到 allow 不再把 `TIMEOUT/STOPPED` 拉回 `ACTIVE`；`OP_STOP` 仅在 `REQUESTING/ACTIVE` 状态收敛。
- `PcReceiveEngine`：视频解码移到独立 `videoPump` 线程与有界 `VideoFrameQueue`，FFmpeg 预热阻塞不再卡住同一条 socket 上的 CONTROL 回包；新增 `onStop` / `onExit` 会话收尾与 `activeConn` 记录；P2A 控制状态文案（等待授权/已授权/被拒绝/超时）不再被持续到达的视频帧覆盖成“已连接”。
- `FfmpegStreamDecoder`：单帧输出等待从 1000ms 降为 120ms，缩短预热启动耗时。
- `P2AVideoWindow`：默认窗口按可用屏幕收敛并居中（1280×800@150% 不越界）；停止后状态文案不被后续视频帧覆盖；`showFrame()` 不再调用 `toolbar.reveal()`，流式视频持续到达时工具条仍按 3 秒无操作自动隐藏、STOP 后不反弹；新增停止耗时文案 `已停止 · Nms`（超过 1 秒显式标记）。
- 回归测试：`P2AControllerTest`、`P2AControlWindowPreviewTest`、`VideoFrameQueueTest`、`P2AWindowStatusTest` 等；`P2AVideoWindow` 预览窗测试移出真实桌面避免共享鼠标干扰。

## 真机验证（Samsung A2-sha256-86941738 / Android 15，真实 P2A 会话）

| 场景 | 结果 | 证据 |
| --- | --- | --- |
| P2A 授权与会话建立 | 通过：`requesting → active` | `auth-phone.jpg`、`pc4-runtime.txt` |
| 工具条 Home | 通过：手机回到 Launcher，`inputCount+1` | `home-phone.jpg`、`home-pc.png`、`pc3-runtime.txt`（前一会话） |
| 工具条 最近任务 / 返回 | 通过：RecentsActivity；返回从子页回 Settings 首页 | `recents-phone.jpg`、`recents-pc.png`、`back-settings-home-phone.jpg` |
| 视频 tap | 通过：点击 MorningBrief 图标打开 `com.morningbrief.app.MainActivity` | `pc3-runtime.txt` / logcat 记录，`inputCount 3→5` |
| 视频 drag | 通过：设置列表从底部拖回中段（像素差 9.99） | `drag-before-settings-bottom.jpg`、`drag-after-settings-middle.jpg` |
| 视频 wheel scroll | 通过：列表下滚，`inputCount+1` | `wheel-after-settings.jpg` |
| 视频 long press | 通过：桌面 MorningBrief 图标弹出菜单（选择/卸载） | `longpress-launcher-phone.jpg` |
| 流式 auto-hide | 通过：4.2s 内视频帧 `recv 145→179` 持续到达，工具条自动隐藏 | `autohide-streaming-pc.png` |
| 唤出与再次隐藏 | 通过：右键视频唤出工具条（不产生 tap），4.2s 后再次隐藏（`recv 320→346`） | `toolbar-reveal-pc.png`、`toolbar-rehide-pc.png` |
| 停止 | 通过：`P2A · 已停止 · 2ms`；后续帧 `recv 450→532` 持续到达，文案保持、工具条保持隐藏；手机 overlay 显示「远程控制已停止：用户已停止」 | `stop-400ms-pc.png`、`stop-4600ms-pc.png`、`stop-phone-overlay.jpg` |
| 退出控制 | 通过：`[p2a] exit control` → `[session] closed`；P2A 窗口销毁、接收端二维码窗口恢复且进程存活；手机 CaptureService 停止、overlay 消失 | `receiver-after-exit.png`、`pc4-runtime.txt` |
| 30 秒授权超时 | 通过：不点手机授权，约 30 秒后收到 Android 自动拒绝回包，PC `requesting → denied（被拒绝 · timeout）`，未触发 PC 35 秒兜底 | `pc5-runtime.txt`、`timeout-denied-metrics.json` |
| 拒绝后状态文案保持 | 通过：拒绝后视频帧仍持续到达（`videoReceived=269`），窗口标题保持 `P2A · 被拒绝 · timeout`（修复前被帧刷回“已连接”） | `timeout-denied-pc.png`、`timeout-denied-metrics.json` |
| 拒绝后退出控制 | 通过：`[p2a] exit control` → `[session] closed`，窗口销毁、接收端进程存活，手机回干净 Launcher | `pc5-runtime.txt` |

## 自动化测试

```powershell
$env:JAVA_HOME='D:\Tools\Android\jdk17'
.\gradlew.bat :pc-client:test :pc-client:installDist --offline --console=plain -x checkDevicePii
```

结果：`BUILD SUCCESSFUL`，`pc-client` 243 项测试全部通过（0 failures / 0 errors）。
