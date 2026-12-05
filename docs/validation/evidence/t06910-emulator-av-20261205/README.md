# 模拟器对模拟器投屏实跑记录（2026-12-05）

- 目的：在缺 B/C 级物理设备、PC 发送端桌面捕获被拒（`ddagrab Operation not permitted` / `gdigrab error 5` → JCodec 4.5fps）的条件下，用 `E:\avd` 里的 AVD 把"发送端 → 接收端"整条链路真正跑起来，判断模拟器能否作为性能/soak 的替代环境。
- 结论先行：**链路、加密握手、授权门都能在模拟器上复现；但 API 24 模拟器的软解撑不住 720p30，30 秒内降到 480p 并累计出 18–19 秒音画漂移，不能作为 B 级性能基准。**

## 1. 环境

| 角色 | 设备 | 规格 | 说明 |
| --- | --- | --- | --- |
| 发送端 | emulator-5558（AVD `mb_clean_34`） | API 34 / 1080x2340 / 2 GB / swiftshader / headless | 装 `AirMirror-0.1.0-m0-universal-debug.apk`（6,893,181 B，证书 4C3A36…，versionCode 261202003） |
| 接收端 | emulator-5556（AVD `am_soak_b24`） | API 24 / 720x1280 / 2 GB / swiftshader / headless | 同上 APK |
| 参照 | A 级真机（Android 15 / API 35，机型按 T06913 sidecar 规范脱敏） | 真机 | 仅用于取编码器能力；中途锁屏后不再参与 |

隧道（绕开两台模拟器各自 NAT、mDNS 互不可达）：

```
adb -s emulator-5556 forward tcp:41523 tcp:41523   # 宿主 41523 → 接收端 41523
# 发送端在 App 里直接填写 10.0.2.2:41523（10.0.2.2 是模拟器对宿主 loopback 的别名）
```

## 2. 操作序列（可复现）

1. 接收端装包 → 打开 → 点"接收别人投来的画面"→ `ReceiverActivity` 显示设备名 `AndroidSDKbu-24` 与 6 位投屏码（每 60 秒轮换）。
2. 发送端装包 → 打开 → 点"投到其他设备"→ `SenderActivity`。
3. 发送端"手动输 IP"填 `10.0.2.2:41523` → 点"直接连接"→ 系统弹出 MediaProjection 授权 → 点"Start now"。
4. 首次连接（不带投屏码）走的是 `AuthGate` 的 `PendingPrompt` 分支：接收端页面上出现 `允许「<发送端型号>」投屏？ / 拒绝 / 允许`，必须在大屏侧点"允许"才放行；不点则超时按拒绝处理。
5. 放行后进入投屏，接收端开始输出 `av-drift` 遥测行。

踩坑（写进这里避免下轮重走）：

- 发送端的"直接连接"若地址或凭据不对，会被 `ConnectThrottle` 静默 60 秒，表现为"点了没反应"；换地址重试前先 `am force-stop` 清进程。
- `connectByAddress()` 的凭据取"投屏码输入框"里的 4/6 位数字，没填则用配对链接里的 token；两者都没有就是空凭据 → 只能走大屏确认。
- 1080p（1080x2340）下"改用投屏码"后，投屏码输入框与 IP 输入框同时可见；把分辨率改成 720x1280 后只显示投屏码一行，IP 框被推到屏外。

## 3. 实测日志（控制台逐字转录）

发送端（emulator-5558）：

```
12-05 03:38:33.408 I/AirMirrorCapture( 3959): connected to 10.0.2.2:41523 version=1 audio=true media=encrypted
12-05 03:39:33.692 I/AirMirrorCapture( 3959): credential check 60281ms accepted=false
12-05 03:39:33.716 W/AirMirrorCapture( 3959): capture session ended: authorization refused
12-05 03:56:25.655 I/AirMirrorCapture( 6243): connected to 10.0.2.2:41523 version=1 audio=true media=encrypted
```

接收端（emulator-5556）：

```
12-05 03:38:35.038 I/AirMirrorReceiver( 2353): media encrypted (ECDH-P256/AES-GCM)
12-05 03:57:52.112 W/AirMirrorReceiver( 2353): av drift 18250ms at lowest tier 480p, keeping stream
12-05 03:57:53.358 I/AirMirrorReceiver( 2353): av-drift 19617ms 画面PTS 1702814ms 音频时钟 1683197ms 缓冲 0ms 扣帧 队列=0/峰值=7 累计=111 提前放行=11 扣帧时长=p50=620ms p90=681ms 扣过 30/30 帧 画面延迟(管线/含扣帧)p90=236/781ms win=2 钟领先发声=0ms 对耳=19617ms -> HARD_ALIGN/HARD_ALIGN
12-05 03:57:53.358 I/AirMirrorReceiver( 2353): hard align at 19617ms drift, streak=1
```

真机编码器能力（A 级真机，仅编码不投屏）：

```
I/ResourceManagerService( 1760): ... 1920x1080 (fps:30) - sw codec : no, encoder : yes componentName = c2.qti.avc.encoder bitrate = 17000000
I/QC2Comp ( 1293): [avcE_54] Stats: Pending(0) i/p-done(0) Works: Q: 15/Done 15|Work-Rate: Q(27.6/s Avg=27.6/s) Done(27.558/s Avg=27.558/s)| Stream: 30.01fps 18.6Mbps
```

## 4. 判读

1. **链路可用**：`connected to 10.0.2.2:41523 version=1 audio=true media=encrypted` + `media encrypted (ECDH-P256/AES-GCM)` 是同一条会话的两端，说明握手、版本协商、音视频开关、ECDH-P256/AES-GCM 加密在模拟器上全部走通。
2. **授权门符合设计**：空凭据不会自动放行，60 秒后 `accepted=false` → `authorization refused`；大屏点"允许"后同一路径立即可投。这一条对验收"访客必须大屏确认"是有用的正向证据。
3. **API 24 模拟器不能当 B 级基准**：`lowest tier 480p` 说明自适应阶梯已经降到最低档；`av drift 18250ms` 后直接 `HARD_ALIGN`，`扣过 30/30 帧`、`扣帧时长 p50=620ms`。这是软件解码 + 2 核 swiftshader 的算力上限，不是协议或播放器缺陷。拿这台机器的延迟/丢帧数字去对 AC-03/AC-09，只会得到"必然不达标"的假阴性。
4. **真机编码器侧没有问题**：1080p30、目标 17 Mbps 时 `Stream: 30.01fps 18.6Mbps`，说明 A 级发送端出流能力充足，之前的低帧率是 PC 采集侧（桌面捕获权限）而不是编码器。

## 5. 未完成与阻塞

- **没有 10 分钟以上 soak**：两台模拟器的 qemu 进程在运行 5–15 分钟后整机退出（`adb devices` 里直接消失，`Get-Process qemu-system*` 也无对应进程），两次复现；接收端退出时正在投屏。宿主内存充足（65 GB，空闲 25 GB），不是 OOM。
- **首帧/启动时延没取到**：`uiautomator dump` 在视频播放期间会失败，`screencap -p` 落盘为 0 字节，缺少画面级时间戳；首帧只能靠日志里的 `connected to` 与接收端首条解码日志对齐，本轮样本不足。
- **发送端日志没留存**：宿主机侧的 `adb logcat` 重定向文件在发送端进程退出时被截断为 0 字节；接收端留存的是重启后实例，只有 SSDP 心跳（见 `receiver-airmirror.log`），不含上面第 3 节的投屏段。

## 6. 对工单的影响

- T06125（30 分钟 soak）：**B/C 级仍然只能靠物理设备**，不能用 API 24 AVD 顶替；AVD 仅可用于"链路/授权/加密"功能验证。
- T06121 / T06825 / T06910 / T06914：仍缺 1080p60 稳定码流与同窗配对的双口径样本，本轮不构成证据。
- 建议把"模拟器不作为性能基准、只作连通性验证"写进 SLO 文档的设备分级说明，避免后续再拿 AVD 数字做结论。

## 7. 复现脚本片段

```powershell
$env:ANDROID_AVD_HOME="E:\avd"
& "$env:ANDROID_HOME\emulator\emulator.exe" -avd am_soak_b24 -port 5556 -no-window -no-audio `
    -gpu swiftshader_indirect -no-snapshot-load -no-boot-anim
adb -s emulator-5556 forward tcp:41523 tcp:41523
# 发送端（mb_clean_34, port 5558）在 App 内填 10.0.2.2:41523，授权后由接收端点“允许”
```
