# AirMirror 自动发现 + 首次授权永久信任 + A2P 实测取证（2026-12-23）

## 范围与结论

- 目标：①PC 端自动发现手机（局域网 mDNS + Tailscale 跨网）；②手机首次投屏码/扫码授权后写入可信列表，PC 后续空凭据 + 公钥验签免码直连；③验证 A2P（手机控制电脑）。
- 代码基线：`D:\Code\AirMirror`，branch `main`，基线提交 `edbc229`。
- 结论：
  - PC 全量单测 `:pc-client:test` 通过：**82 个测试类 / 433 项，failures=0 errors=0 skipped=0**；新增/修改的 `PairingQrTest`、`TailscaleDiscoveryTest`、`SenderEngineTrustedTest` 全部通过。
  - Android `AuthGateTest`（18 项）与 `AuthGateAccessModeTest`（10 项）通过，根任务 `checkDevicePii` 通过。
  - Android 模拟器端到端通过：首次投屏码授权写入 `trusted_v2` → `--trusted 1` 空凭据免码直连成功；隔离 `APPDATA` 下 GUI 启动自动选中已配对设备、投屏码为空，点击「开始投屏」直接出帧，手机端显示 PC 桌面画面。
  - A2P 模拟器验证通过：手机端请求控制电脑，PC 审计写入 `a2p request 1` / `a2p grant 1 ok`；手机滑动/点击后 PC 光标从 `(640,360)` 移到 `(854,371)`、再点击移到 `(640,343)`。
  - 已构建 release 成品 `release/build/app/outputs/apk/release/AirMirror-0.1.0-m0-universal-release.apk`（3.26MB，`apksigner verify` 通过，签名证书 `CN=AirMirror` SHA-256 `74cf589db41c9f3fabd788cda2caa3e6ecf401bdc42e72c4a230ac502d8dd230`，可直接覆盖安装到手机）。
  - 真实手机（`samsung-galaxy` / `100.110.216.110`，型号已脱敏）当前只完成 Tailscale 发现与连通性复核（CLI `--discover` 实测发现 `source=tailscale`，`tailscale ping` 62ms）；其 41523 端口后续间歇关闭，且手机仍为旧 APK（无永久信任改动、无 ADB），真机免码直连需先手动安装新 APK 并保持接收端运行后复测。

## 实现要点

| 文件 | 变更 |
| --- | --- |
| `pc-client/.../pc/TailscaleDiscovery.kt`（新） | 运行 `tailscale status` 解析在线 Android peer（`100.x` IPv4，排除 offline 与其它系统），探测 TCP 41523；`status` 超时 3000ms、单次探测超时 1200ms；查找 PATH 与 Windows 默认安装路径的 `tailscale.exe` |
| `pc-client/.../pc/Main.kt` | GUI `scanTailscale()` 后台扫描并合并进 `foundDevices`（fingerprint `tailscale:<hostname>`）；15 秒 `javax.swing.Timer` 周期扫描（最小化托盘仍运行）；`maybeAutoSelectDiscovered()` 按 deviceId / host+port / 归一化型号名匹配（如 `galaxy-x9` 匹配 `Galaxy X9`），命中已配对设备时更新地址并自动选中，空码直连；未配对时自动选中并提示输入投屏码。CLI `--discover` 合并 mDNS/Tailscale 输出 `source=tailscale`；新增 `--trusted 1/true`；`onStopped` 回调将 Auth 被拒设备降级为 `trusted=false` |
| `pc-client/.../pc/PairingQr.kt` | `PairedDeviceStore.Device` 增加 `trusted: Boolean = true`；落盘升级 v2 六列，兼容 v1 五列旧数据（升级后默认 `trusted=true`） |
| `pc-client/.../pc/SenderEngine.kt` | `Config.allowEmptyCredential`：可信设备允许空凭据发起 AUTH；收到拒绝抛 `AuthRejectedException` 并停止重试；新增构造参数 `onStopped` |
| `app/.../pairing/AuthGate.kt` | `authorizeByCode()` 对投屏码/扫码令牌改为 `permanent=true` 并写入本次握手验签通过的 `deviceKey`；PIN 路径保持一次性 |
| `app/.../pairing/TrustRegistry.kt` | 仅同步头注释为当前永久信任策略（代码行为未变） |
| 测试 | `PairingQrTest`（trusted 往返与 v1 兼容）、`TailscaleDiscoveryTest`（解析/探测/型号匹配 5 项）、`SenderEngineTrustedTest`（空凭据等待与拒绝停止 2 项）；`AuthGateTest` 重写永久信任断言（示例 key `"c3".repeat(33)`） |

## 模拟器端到端实测

环境：AVD `am_t07194`（Android 34，1080×2400），`adb forward tcp:41523 tcp:41523`；测试 APK 为 `release/build/app/outputs/apk/debug/AirMirror-0.1.0-m0-universal-debug.apk`（按 `app/build.gradle.kts`，本机 `.env` 配置 release 签名时 debug 变体同样使用发布证书，便于覆盖安装）；PC 产物为 `release/build/pc-client/install/pc-client`。

1. **首次投屏码授权并写入信任**：PC CLI 以 `--host 127.0.0.1 --port 41523 --code <投屏码>` 连接，日志显示「握手成功 v1，对方=sdk_gphone64_x86_64，已加密」「已授权，开始采集 640x360@5」；模拟器 `shared_prefs/airmirror-pairing.xml` 出现 `trusted_v2` 字段并包含 PC 设备公钥（`cli-first-auth-excerpt.txt`）。
2. **空凭据免码重连**：同一设备再次运行 CLI，加 `--trusted 1` 且不传 `--code`，日志同样显示握手成功并「已授权，开始采集 640x360@5」（`cli-trusted-reconnect.txt`），确认免码直连。
3. **GUI 启动自动选中 + 点击直连**：隔离 `APPDATA` 下预置 `paired-devices.tsv`（v2：`SDKPhone|127.0.0.1|41523|<ts>|1`）与身份密钥；启动 `io.github.wangnan05563.airmirror.pc.Main` 后 GUI 自动选中「SDKPhone 127.0.0.1:41523」，投屏码为空，底栏显示「已选择最近设备 SDKPhone，可直接点击开始投屏（免码直连）」（`01-gui-autoselected-paired.png`）。DPI 感知下用真实鼠标消息点击蓝色「开始投屏」按钮，GUI 日志出现「FFmpeg 采集 DDAGRAB，编码器=h264_qsv」「帧=1…」，按钮变为停止态，状态栏显示采集档（`02-gui-click-connected.png`）；模拟器收到投屏画面并显示 PC 桌面（`03-phone-casting-pc-desktop.png`）。
4. **A2P（手机控制电脑）**：模拟器接收界面长按画面 →「远程控制」→「请求控制电脑」；PC 审计文件 `%USERPROFILE%\.airmirror\control-audit.tsv` 新增 `a2p request 1` 与 `a2p grant 1 ok`（`a2p-control-audit-excerpt.tsv`），手机界面显示「A2P 控制中 / 正在控制电脑」（`04-phone-a2p-controlling-pc.png`）。关闭设置后视频区域 bounds 为 `[0,960][1080,1568]`；在手机执行 `input swipe 200 1100 800 1300 600` 后 PC 光标由 `(640,360)` 移至 `(854,371)`，随后 `input tap 540 1250` 后 PC 光标到 `(640,343)`，确认真实光标注入生效。

## Tailscale 真实手机发现记录

- 手机 Tailscale：hostname `samsung-galaxy`（型号已脱敏），IP `100.110.216.110`；PC `100.89.158.109` / `desktop-g10o4nl`；`tailscale ping` 直连约 62ms。
- 手机接收页运行期间，CLI `pc-client.bat --discover seconds 6` 实测输出：
  `[found] samsung-galaxy 100.110.216.110:41523 fp=tailscale:samsung-galaxy source=tailscale`（首台约 4545ms）。
- 后续多次探测手机 41523 端口关闭/超时（`tailscale ping` 仍正常），推测接收端进程被系统休眠或界面退出；GUI 周期扫描在测试时日志显示「Tailscale: 未发现在线手机（需手机端开启 Tailscale 且 AirMirror 接收服务运行）」。因此真实手机免码直连尚未完成，需安装新 APK 并保持接收端存活后复测。

## 证据文件

| 文件 | 说明 |
| --- | --- |
| `01-gui-autoselected-paired.png` | GUI 启动自动选中最近已配对设备 `SDKPhone 127.0.0.1:41523`，投屏码空，底栏提示免码直连 |
| `02-gui-click-connected.png` | 点击「开始投屏」后 GUI 进入采集态，日志显示 FFmpeg capture DDAGRAB/h264_qsv |
| `03-phone-casting-pc-desktop.png` | 模拟器手机端收到的 PC 投屏画面（PC 桌面与 GUI 窗口可见） |
| `04-phone-a2p-controlling-pc.png` | 模拟器手机端「A2P 控制中 / 正在控制电脑」状态 |
| `cli-first-auth-excerpt.txt` | 首次投屏码授权成功日志摘录（握手成功 + 已授权开始采集） |
| `cli-trusted-reconnect.txt` | `--trusted 1` 空凭据免码重连完整日志 |
| `a2p-control-audit-excerpt.tsv` | PC 审计中 A2P `request` / `grant ok` 两条记录 |
| `TEST-...PairingQrTest.xml` / `TailscaleDiscoveryTest.xml` / `SenderEngineTrustedTest.xml` | PC 端相关单测 JUnit 报告 |
| `TEST-...AuthGateTest.xml` / `AuthGateAccessModeTest.xml` | Android 授权门禁单测 JUnit 报告 |

截图与日志均来自模拟器/隔离 `APPDATA` 实测，不含真实投屏码、真实内网地址或设备序列号。

## 复现命令

```powershell
$env:JAVA_HOME='D:\Tools\Java\zulu17.52.17-ca-jdk17.0.12-win_x64'
$env:ANDROID_HOME='F:\Program Files\Android\sdk'
cd D:\Code\AirMirror
.\gradlew.bat :pc-client:test --console=plain
.\gradlew.bat :app:testDebugUnitTest --tests "io.github.wangnan05563.airmirror.pairing.AuthGateTest" --tests "io.github.wangnan05563.airmirror.pairing.AuthGateAccessModeTest" checkDevicePii --console=plain
.\gradlew.bat :pc-client:installDist :app:assembleDebug --console=plain
```

## 说明与边界

- 真实手机当前没有 USB/无线 ADB；需手动安装新 APK（推荐 `release/build/app/outputs/apk/release/AirMirror-0.1.0-m0-universal-release.apk`，模拟器实测使用 `release/build/app/outputs/apk/debug/AirMirror-0.1.0-m0-universal-debug.apk`）并让 AirMirror 接收服务保持运行，才能真机验证「首次投屏码授权后免码直连」与 GUI Tailscale 自动发现自动选中。
- Android 端可信记录沿用 `TrustRegistry` 现有 30 天未使用过期策略；PIN 授权仍为一次性，不写入可信列表。
- PC 端 v1 旧配对记录升级 v2 时默认 `trusted=true`；若手机端还没有该机公钥（如手机仍装旧 APK 或信任已清空），首次空凭据连接会被拒绝/等待确认，GUI 将设备降级为 `trusted=false` 并提示重新输入投屏码，不会无限重试。
- GUI 点击实测需要桌面会话处于 Active（本次先将 RDP 会话切到 console），且 `SetCursorPos`/`mouse_event` 调用进程需先 `SetProcessDPIAware()`，否则 150% 缩放下坐标命中偏移。