# T08800 A2P UAC/安全桌面与第二控制器真机补测（2026-12-18）

## 环境

- 被控 PC：`DESKTOP-N204S3J`，Windows，`hspcadmin`（内置管理员，UAC 原值 `EnableLUA=1 / ConsentPromptBehaviorAdmin=0 / PromptOnSecureDesktop=0`）。
- 控制端手机：Samsung `A2-sha256-86941738`（序列号 `A1-sha256-395146c8`），Android 15，横屏 3200×1440，AirMirror `io.github.wangnan05563.airmirror`。
- PC 发送端 CLI：`io.github.wangnan05563.airmirror.pc.Main --host 127.0.0.1 --port 41523 --code <投屏码> --allow-control 1 --auto-allow-control 1 --audit-dir D:\am-t08800\audit`，`adb forward tcp:41523 tcp:41523`。
- 目标窗口：`T08800 Target` WinForms 全屏记录窗（记录 `down_Left/up_Left` 及坐标），用于确认是否有真实鼠标注入。

## 1. UAC / 安全桌面拦截（真机通过）

前置修复（见仓库 diff）：`PcDesktopLockWatch` 之前没有接入 CLI 生产链路，`PcInputInjector.desktopAvailable` 也未绑定，UAC/锁屏拦截实际不会触发。本次已把 `desktopLockWatch` 接入 `SenderEngine`，并绑定 `PcInputInjector` 的 `desktopAvailable` 与 `Main` 的状态指示条停止入口。

测试步骤与证据：

1. 临时将本机 UAC 调整为 `ConsentPromptBehaviorAdmin=2 / PromptOnSecureDesktop=1`（原值保存在 `uac-orig` 思路中，已恢复），通过 `trigger-elev.ps1` 触发一次无害提权，产生真实 `consent.exe` 安全桌面。
2. 09:03:38.310 检测到 `consent.exe`（PID 43812，见 `uac-consent-seen.txt`）；此时独立探测 `OpenInputDesktop(0,false,DESKTOP_SWITCHDESKTOP)` 返回 `false`（err=5），确认安全桌面生效。
3. PC 控制审计（`pc-control-audit-uac.tsv`）：
   - `08:59:37.288 477611c7... a2p request`
   - `08:59:37.291 477611c7... a2p grant ok`
   - `09:03:38.452 477611c7... a2p stop lock`
   - **从 consent.exe 检测到 PC 停止授权仅 142 ms（< 1 s）**，停止原因为 `lock`。
4. 安全桌面期间向手机发送 4 次 `adb shell input tap`（中心/右下候选位置）：
   - `target-uac-phase.log` 中目标窗口事件只有启动早期（≤2418 ms）和 604937 ms 之后；在 UAC 发生的约 45–60 s 窗口内 **没有任何 mouse down/up/move 事件**，且 `uac-approved.txt` 不存在，说明注入为 0、没有点中安全桌面 UAC 按钮。
   - `uac-consent-killed.txt`：09:03:50.379 由测试用 SYSTEM 计划任务强杀 consent.exe（避免安全桌面无限阻塞）。
5. 安全桌面结束后：手机端 OP_STOP 自动退出控制，UI dump 仅剩“打开显示设置，当前正在投屏”（`phone-ui-after-uac-stop.xml`）；设置根页显示 `A2P 未连接`（`phone-ui-after-uac-settings-root.xml`），旧授权没有自动恢复。
6. 重新由手机发起 A2P 请求：新 requestId `b2ba83c30c93495e8e9c6c4a` 在 09:11:24.941 request / 09:11:24.943 grant ok；之后手机点击在目标窗口产生新的 `down_Left/up_Left` 记录（`target-uac-phase.log` 中 652221/652346、653485/653621 ms），证明重新授权后可再次注入（请求/授权审计见 `pc-control-audit.tsv`）。
7. 测试结束后通过一次用户授权的 UAC 恢复本机注册表：`EnableLUA=1 / ConsentPromptBehaviorAdmin=0 / PromptOnSecureDesktop=0`（`uac-restore-result.txt`，09:22:24.745 restored），并清理 `AM-T08800-KillConsent` 计划任务。

## 2. 第二控制器 / busy（真机通过）

> 说明：本机当前只有一个 Android 真机可用，采用**同机第二个 `ReceiverActivity` 实例**作为第二控制器会话：它不是新物理设备，但拥有独立的 Activity 生命周期与本地 A2P 会话，通过同一已认证手机连接向同一 PC 发起真实第二个 `OP_REQUEST`（独立 requestId）。

测试步骤与证据：

1. 干净会话：重启 App 后投屏码 `084170`，第一控制器在设置→远程控制中请求控制电脑，PC 审计 `8a0452e2291444629eab311e a2p request/grant ok`（09:28:02.634/636）。基线点击手机 `(1600,720)` 命中目标窗口 `down_Left/up_Left (615,400)`（`target-second-controller.log` 109632/109638 ms）。
2. 通过 `am start -f 0x18000000` 打开第二个 AirMirror 任务，再进入第二个 `ReceiverActivity`（该实例设置根页显示 `A2P 未连接`，见 `phone-ui-second-instance-settings-root.xml`，而 PC 端第一会话仍为 ACTIVE）。
3. 第二实例进入远程控制面板点击“请求控制电脑”（`phone-ui-second-instance-request-panel.xml`），产生第二个 requestId `9643c3e3872145238c7b4938`：
   - PC 审计：`09:29:51.187 9643c3e3872145238c7b4938 a2p deny control_busy control_busy`（`pc-control-audit.tsv`）。
   - 手机审计：`1797557411881 request` / `1797557411903 deny control_busy`（`phone-control-audit.tsv`）。
   - 手机 UI 仍为未控制状态（`phone-ui-second-controller-after-busy.xml`）。
4. 立即执行 `am stack remove <第二任务>` 返回第一控制器任务（< 1 s）：第一控制器 UI 仍显示“正在控制电脑”（`phone-ui-second-controller-back-first.xml`），PC 审计没有新增 stop，原 requestId `8a0452e2291444629eab311e` 保持 ACTIVE。
5. 再次点击手机 `(1600,720)`，目标窗口记录新的 `down_Left/up_Left (615,400)`（`target-second-controller.log` 186761/186763 ms），证明第二个 busy 请求没有覆盖或串扰现有控制器。

## 3. 方向 / 会话冲突（代码核查 + 单测 + 真机 busy 不串扰）

- 真机本链路为 PC 发送端（仅声明 `CONTROL_A2P`），手机 UI 不会发起 P2A 请求，故 P2A→A2P 反向请求无法通过生产 UI 在真机产生；本次对生产路由做了代码核查并修复实际缺陷：
  - 修复前 `PcControlRouter.acceptInput` 只判断 `OP_INPUT` 和 `session.canInject(A2P, requestId)`，**没有校验包方向**：若收到 `direction=P2A` 且 requestId 恰好等于当前 A2P 会话 ID 的输入，会被误放行。
  - 修复前已有 A2P 会话时收到 P2A `OP_REQUEST` 一律返回 `bad_payload`，与 PRD 方向冲突矩阵要求的 `control_direction_conflict` 不一致。
- 修复：`pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/PcControlRouter.kt`：
  - `acceptInput` 增加 `packet.direction == Direction.A2P` 校验。
  - 已有 A2P 会话占用时收到反向 P2A 请求返回 `control_direction_conflict`（方向 P2A），空闲时仍按 `bad_payload` 拒绝。
- 单测：`PcControlRouterTest` 新增 `p2a request during active a2p reports direction conflict without disturbing first` 与 `p2a request when idle stays unsupported bad payload`，并运行 `gradlew :pc-client:test --tests "*PcControlRouter*" --tests "*PcDesktop*" --tests "*PcControl*" --tests "*PcInputInjector*" --offline`：**51 tests passed**。
- 真机层面：第二个 A2P 请求被 `control_busy` 拒绝后，原控制器仍能继续注入（见上节目标窗口日志），会话冲突不串扰已在真机验证。

## 4. 关键文件

- PC 审计：`pc-control-audit.tsv`、`pc-control-audit-uac.tsv`
- 手机审计：`phone-control-audit.tsv`
- UAC：`uac-consent-seen.txt`、`uac-consent-killed.txt`、`uac-restore-result.txt`、`target-uac-phase.log`、`target-uac-window-excerpt.txt`
- 第二控制器：`phone-ui-second-instance-settings-root.xml`、`phone-ui-second-instance-request-panel.xml`、`phone-ui-second-controller-after-busy.xml`、`phone-ui-second-controller-back-first.xml`、`target-second-controller.log`
- 其他：`phone-ui-after-uac-*.xml`、`phone-ui-final-active.xml`、`target-baseline-input.log`

## 注意事项

- 2026-12-18 首次第二控制器尝试用了系统 Recents 切换，手机在后台切换超过 `ControlLinkWatchdog` 1 秒心跳窗口，PC 主动以 `stop error` 断开旧会话（审计中 `09:17:24.061 b2ba... stop error` 即该次安全释放行为）。随后用 `am stack remove` 快速切回并重测，才有上述通过的 `8a0452...` 会话结果。
- UAC 测试期间修改的注册表与计划任务均已恢复/清理；详见 `uac-restore-result.txt`。