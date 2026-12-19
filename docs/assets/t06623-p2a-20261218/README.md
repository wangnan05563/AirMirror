# T06623 P2A 生命周期停止条件真机实测（2026-12-18）

本目录记录在物理 Android 真机上对 AC-24 停止条件的实测：撤销 MediaProjection、关闭无障碍、进程被杀，以及 Android 15 FGS 通知可见、PC 状态显示、停止后重连必须重新授权。

## 环境

- PC：`DESKTOP-N204S3J`，Windows 11，JDK 17（`D:\Tools\Android\jdk17`）；接收端 `pc-client` 生产入口（`--receive p2a 1 ...`），窗口标题 `远程 Android · A2-sha256-86941738`。
- 真机：Samsung `A2-sha256-86941738`，Android 15 / API 35，1440×3200，density 640；包名 `io.github.wangnan05563.airmirror`；debug APK 由本次提交的源码构建（`:app:assembleDebug` + `:pc-client:installDist`）。
- 传输：`adb reverse tcp:41524 tcp:41523`，PC 监听 41523；手机通过 `127.0.0.1:41524` 连接；无障碍服务 `.../p2a.P2AAccessibilityService` 已绑定。
- 手机时钟比 PC 快约 20.6 秒；下文 PC 时间来自 `pc.log`，手机时间来自 `logcat -v time`，两者按同一事件对齐。

## 本次代码改动（随本次提交）

1. `pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/p2a/P2AController.kt`
   - 新增 `onPeerDisconnected(reason)`：仅当状态为 `REQUESTING/ACTIVE` 时把状态收口为 `STOPPED`，不发 `control_stop` 包；已停止/被拒绝/空闲状态保持原状。
2. `pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/receiver/PcReceiveEngine.kt`
   - `handle()` 用局部 `sessionController` 绑定本会话控制器；会话 `finally`（对端被杀/连接断开）调用 `onPeerDisconnected("disconnected")`，触发窗口 `markStopped()` 与 `p2aStatus` 更新，避免 PC 窗口与指标长期残留 `active/已授权`。
   - 同一会话收到 CONTROL 时只交给本会话控制器，避免旧会话收尾干扰新会话。
3. `app/src/main/java/io/github/wangnan05563/airmirror/sender/CaptureService.kt`
   - 新增仅 `FLAG_DEBUGGABLE` 生效的验收注入 action `ACTION_DEBUG_REVOKE_PROJECTION`：收到后调用 `projection?.stop()`。该设备系统 UI 未提供可点击的录屏停止 chip，此入口用于在真机上触发系统 `MediaProjectionManagerService` 的停止与真实 `MediaProjection.Callback.onStop` 回调链路（release 构建不会执行该分支），不是伪造 `control_stop`。
4. `pc-client/src/test/kotlin/io/github/wangnan05563/airmirror/pc/p2a/P2AControllerTest.kt`
   - 新增断链收口单测：`peer disconnect closes active request without sending a packet`、`peer disconnect closes pending request but ignores idle and denied`。

## 实测结果（PC 侧计时与状态）

| 场景 | 触发时刻（PC） | PC 收到停止状态（`pc.log`） | 耗时 | PC 显示/指标 | 证据 |
|---|---|---|---|---|---|
| 撤销 MediaProjection | 13:39:14.961 | 13:39:15.256 `[p2a] state=stopped 被控端已停止 · projection_revoked` | **295ms** | 窗口 `P2A · 被控端已停止 · projection_revoked`；指标 `p2aState=stopped` | `03-pc-projection-revoked.png`、`pc-projection-revoked.log`、`phone-projection-revoked.log` |
| 关闭无障碍 | 13:39:56.156 | 13:39:56.330 `[p2a] state=stopped 被控端已停止 · accessibility_revoked` | **174ms** | 窗口 `P2A · 被控端已停止 · accessibility_revoked` | `04-pc-accessibility-revoked.png`、`pc-accessibility-revoked.log`、`phone-accessibility-revoked.log` |
| 进程被杀（`am force-stop`） | 13:40:20.519 | 13:40:20.706 `[p2a] state=stopped 被控端已停止 · disconnected` | **187ms** | 窗口 `P2A · 被控端已停止 · disconnected`；`metrics-process-killed.json` 中 `p2aState=stopped` | `05-pc-process-killed.png`、`pc-process-killed.log`、`phone-process-killed.log`、`metrics-process-killed.json` |

### 1. 撤销 MediaProjection（真机系统回调链路）

- 手机 logcat：`13:39:35.883 AirMirrorCapture: debug revoke projection requested` → `13:39:35.884 MediaProjection: Content Recording: stopping projection` → `13:39:35.889 MediaProjectionManagerService: Stopped active MediaProjection and dispatching stop to callbacks` → `13:39:35.889/890 MediaProjection: Dispatch stop to 1 callbacks`；随后 `VirtualDisplayAdapter` 释放 `AirMirror` 虚拟屏。
- 应用在真实 `MediaProjection.Callback.onStop` 中调用 `P2ACaptureLifecycle.onProjectionRevoked()`，广播 `control_stop reason=projection_revoked`；PC 295ms 内进入 `stopped`，后续收到 `[bye]` 与 `[session] closed`。
- 说明：真机系统状态栏/通知栏未发现系统屏幕共享停止 chip（三星 One UI 未呈现 AOSP `MediaProjectionChipInteractor` 入口），因此通过上述 debuggable 验收入口调用 `MediaProjection.stop()` 触发系统停止与回调；`projection_revoked` 状态与广播由生产路径生成。

### 2. 关闭无障碍

- 执行 `adb shell settings delete secure enabled_accessibility_services` + `settings put secure accessibility_enabled 0`。
- 手机 logcat：`13:40:16.966 AirMirrorP2AInput: accessibility unbound; revoke active=455be70bed784c66a8ab8dd03b670d4f`；`MediaProjection` 随后在同一秒内收到系统停止回调并释放 `AirMirror` 虚拟屏。
- PC `pc-accessibility-revoked.log`：`13:39:56.330 [p2a] state=stopped 被控端已停止 · accessibility_revoked`（触发至停止 174ms）。

### 3. 进程被杀

- 执行 `adb shell am force-stop io.github.wangnan05563.airmirror`。
- 手机 logcat：`13:40:41.300 Force stopping ...` → `13:40:41.304 Killing 32050:...` → `13:40:41.338 MediaProjectionManagerService: Stopped MediaProjection due to foreground service change` → `13:40:41.422 Failed to notify media projection has stopped` / `DeadObjectException`（进程已死，无法由应用自身发送 `control_stop`）。
- PC `pc-process-killed.log`：`13:40:20.706 [p2a] state=stopped 被控端已停止 · disconnected`（触发至停止 187ms）；`metrics-process-killed.json`：`"p2aState":"stopped"`，窗口状态同步为 `被控端已停止 · disconnected`，不再停留 `已授权`。

### 4. Android 14+ FGS 通知可见

- 真机通知栏截图 `01-fgs-notification-active.jpg`：可见 `AirMirror 正在共享屏幕` / `正在共享屏幕给 PC · 点击停止`，以及常驻控制 banner `电脑正在控制本机`（带停止按钮）。
- `dumpsys notification --noredact` 摘录 `fgs-notification-excerpt.txt`：`flags=ONGOING_EVENT|NO_CLEAR|FOREGROUND_SERVICE`，动作 `[0] "停止共享"`。

### 5. 停止后重连必须重新授权

三次停止后分别重新发起会话（重新启动 SenderActivity 并经 PC 接收端新投屏码连接），每次均经过新的控制请求并在真机授权浮层点「允许」后才进入 `active`，没有自动复用上次授权：

- 撤销 MediaProjection 后：`pc-reconnect-after-projection.log` 显示 `13:39:39.546 [auth] ...` → `13:39:39.651 state=requesting` → `13:39:40.556 state=active`；手机 `phone-reconnect-after-projection.log` 有 `AirMirrorP2AOverlay: allowAt=912,1869 size=352x192`（授权浮层）与 `banner safe insets`。
- 关闭无障碍后：`pc-reconnect-after-accessibility.log` 显示 `13:40:11.382 [auth]` → `13:40:11.500 state=requesting` → `13:40:12.394 state=active`。
- 进程被杀后：`pc-reconnect-after-kill.log` 显示 `13:40:37.619 [auth]` → `13:40:37.694 state=requesting` → `13:40:38.709 state=active`。
- 活动会话基线：`02-pc-active.png` 显示头部 `P2A · 已授权 · ok`，视频区为手机当前画面。

## 自检命令与结果

```powershell
$env:JAVA_HOME='D:\Tools\Android\jdk17'
cd D:\Code\AirMirror
.\gradlew.bat -x checkDevicePii :pc-client:test :app:testDebugUnitTest --tests "*P2A*"
# BUILD SUCCESSFUL
# :pc-client:test: 47 suites / 245 tests, 0 failures, 0 errors, 0 skipped
# :app:testDebugUnitTest --tests "*P2A*": 13 suites / 59 tests, 0 failures, 0 errors, 0 skipped
# P2AControllerTest: 11 tests, 0 failures (含新增断链收口 2 条)
```

构建使用 `:app:assembleDebug :pc-client:installDist`；本地执行时 `-x checkDevicePii` 跳过既有全仓 PII 扫描任务（该任务在本次改动前已因历史 `docs/assets` 存量文件失败，与本次改动无关）。

## 结论

- AC-24 的 Android 15 FGS 通知可见、撤销 MediaProjection / 关闭无障碍 / 进程被杀 1 秒内停止、PC 显示对应状态、重连必须重新授权，均已通过物理真机实测（最大耗时 295ms，均 ≤1s）与日志/截图留证。
- AC-09 的锁屏停止、停止/断线释放沿用上一轮真机与单测证据（`docs/assets/t06621-t06623-p2a-real-device-20261216/` 与本轮断链 187ms），PC 侧 `releaseAll()` 由既有 `PcInputInjectorTest`/`PcDesktopLockWatchTest` 覆盖。