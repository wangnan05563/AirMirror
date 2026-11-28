# T06663 独占 AVD 30 分钟 P2A Soak 与 PC 指标缺口

日期：2026-11-28（运行跨至 2026-11-29 02:34）
关联：T06624 / FR-11 / FR-13、AC-13 / AC-24
结论：**Android 端 30 分钟连续控制会话完成；PC 端指标未闭环，任务保持 `【缺环境】`。**

## 1. 执行环境

- AVD：`emulator-5560`，API 31，`F:\Android\avd\t06666_api31`
- 包：`io.github.wangnan05563.airmirror`（debug，PID 2364）
- 无障碍：`io.github.wangnan05563.airmirror/io.github.wangnan05563.airmirror.p2a.P2AAccessibilityService` 已启用
- 被控开关：`control_enabled=true`
- 夹具：`scripts/soak/t06624_p2a_soak.ps1 -Minutes 30 -Serial emulator-5560 -RequestId req06663soak0003`
- 授权：`control_request`（`requestId=req06663soak0003`、`nonce=t06663nonce00003`、`controllerType=desktop`）经 `P2ADebugReceiver` 注入，人工点“允许”；授权卡见 `t06663-auth.png`，控制中 banner 见 `t06663-active.png`。

## 2. Android 端结果（通过）

- 连续运行 **43.64 分钟**（脚本按 30 个一分钟相位采样，每个相位因 adb 读取耗时略大于 60 秒；实际连续时长大于 30 分钟）。
- 采样 **32 行**（baseline + minute-1…minute-30 + stopped）。
- PSS：baseline **65,628KB** → minute-30 **68,980KB**，增量 **+3,352KB（+3.27MB）**；全程 min **65,367KB**、max **69,486KB**、avg **67,309KB**。
- PID 全程 **2364** 不变，无进程重启/无 force-stop。
- 注入事件：**360 条**（180 次 down/up，每分钟 6 次），最后一条 `control_stop reason=user`；`t06663-p2a-soak-logcat.txt` 中可见 `routed error=none`。
- 控制中 banner 每 5 分钟截图均在（`t06663-soak-05/10/15/20/25/30.png`）；停止后 banner 消失（`t06663-soak-stopped.png`）。
- 未发现 FATAL/AndroidRuntime 崩溃记录；本次 `-b crash` 无落盘内容，普通 logcat 过滤仅保留 P2A 与崩溃关键字。

## 3. PC 端指标（未测，阻塞）

任务要求的 **PC CPU 增量 ≤3%**、**输入 P95 ≤100ms**、**P2A 视频 30 分钟无花屏**，本轮均未取得数据，原因是生产链路未接通：

- `pc-client/src/main/kotlin/.../p2a/P2AVideoView.kt` 中的 `P2AVideoWindow` 仅被 `P2AControlWindowPreviewTest.kt` 引用，`PcSenderFrame` / `SenderEngine` 没有把它接入生产会话；T06622 已验证的“PC 远程 Android 工具条”仍是组件级。
- `pc-client` 只能启动 A2P 发送（`--host/--port/--code`），没有 P2A 反向视频/输入的 PC 入口；PC CPU 与输入 P95 没有可采样的真实进程/会话。
- Android 侧 `P2AMediaProjectionCapture` 的视频回传依赖 PC 端会话驱动，本轮只验证了控制授权与无障碍注入，不存在 P2A 视频流。

因此不能把本轮标记为 T06663 全部通过；`verified=false`，任务维持 `todo` 并加 `【缺环境】`。

## 4. 证据清单

目录：`D:\code\otherProjects\AirMirror\docs\assets\t06663-p2a-soak-20261128\`

- `t06663-p2a-soak.csv` / `.log`：32 行 PSS/PID/焦点采样与起止时间
- `t06663-p2a-soak-logcat.txt`：末尾 12 条 P2A 路由日志
- `t06663-auth.png`：控制授权卡（28 秒倒计时）
- `t06663-active.png`：控制中 banner（banner 与首页标题/二维码叠印，见“已知 UI 问题”）
- `t06663-soak-00/05/10/15/20/25/30/final.png`：每 5 分钟与结束时首页/控制态
- `t06663-soak-stopped.png`：`control_stop` 后 banner 消失

## 5. 已知 UI 问题（仅记录，不在本单修）

控制中 banner 文案与首页二维码/设备名发生大面积重叠：banner 文本行“电脑正在控制本机 · 控制设备：AndroidSDKbu-90…”与标题、二维码叠印。该问题属于 T06621/T06622 的 UI 布局范畴，本单只做 soak，不修改代码；若后续要修，应另立 UI 缺陷单，避免把稳定性测试单扩成实现单。

## 6. 复跑命令

```powershell
pwsh -NoProfile -File scripts/soak/t06624_p2a_soak.ps1 `
  -Minutes 30 -Serial emulator-5560 `
  -RequestId req06663soak0003 `
  -OutDir docs/assets/t06663-p2a-soak-20261128
```

前置：API31 接收端已安装 debug APK、无障碍服务已绑定、`control_enabled=true`，并先用同一 `requestId` 发 `control_request` 并在授权卡点“允许”。
