# T06916 首帧样本 n=20 — Release 签名包真机实测（2026-12-05）

## 目标

补齐 T06916「发布门禁复跑」的第三项：用带签名参数的构建通道产出的包，在真机上取首帧样本 n=20，最近秩 P95 ≤ 3000ms（SLO-01）。

## 现场条件

- 接收端：真机 A 档，Android 15 / API 35（按 SLO §04 脱敏，不记机型/序列号/IP）。
- 接收端 APK：`0.1.0-m0.20261205-001`（GitHub Release 同包，正式密钥证书 `74cf589d…`，versionCode 261205001）。
- 链路：手机连 2.4GHz Wi-Fi（2462MHz，RSSI -59dBm），PC 与手机同网；媒体走 `adb forward tcp:41523 tcp:41523`（无线调试通道）。
  **未使用 5GHz/USB**——本机 USB 口本轮不稳定（设备枚举反复掉线），改用无线调试跑通；2.4GHz 是比 A/B 档 5GHz 更差的链路，结论按保守口径成立。
- 发送端：PC 客户端 `:pc-client:installDist`，FFmpeg `gdigrab --capture desktop`，`--width 1280 --height 720 --fps 30`，实测 30.0fps（`[stats] fps=30.0`），生效档 1280x720@30 12000kbps。
- JDK：`F:\Program Files\Android\jdk17\jdk-17.0.20.1+1`。本机工具目录已在 `f4b4b3b` 迁到 `D:\tools`（JDK 现在 `D:\tools\Java\…`），但进程环境里的 `JAVA_HOME` 仍指着旧路径 `D:\code\Java\jdk-25.0.1`，直接起 `pc-client.bat` 会报「JAVA_HOME invalid」，所以脚本里显式钉了可用的 JDK 17。

## 方法

每轮独立会话，避免跨会话缓存污染：

1. `pm enable` + `pm unsuspend` 应用（本机系统会把后台应用挂起，出现 `SuspendedAppActivity` 时必须先解挂）；
2. `am force-stop` → 启动 `MainActivity` → 点「接收别人投来的画面」；
3. 等 `:41523` 进入 LISTEN，用 `uiautomator` 读 6 位投屏码（读两次确认未轮换）；
4. 起发送端 15s，`taskkill /T` 收尾并清掉残留 java；
5. `logcat` 取 `first frame config+… auth+…` 行，只统计真正到达首帧的会话。

## 结果

- 有效样本 **n=20**，全部为单次真实会话。
- **最近秩 P95 = 2640ms**，阈值 3000ms，**PASS**。
- auth→首帧：min 2113 / p50 2228 / mean 2373.2 / max 4249 ms。
- config→首帧：min 60 / p95 136 / max 177 ms。
- 20 条里 19 条 ≤ 2551ms；唯一的 4249ms 出现在系统挂起后首次解挂的那轮（冷启动），不影响 P95。

逐样本见 `samples.json`，原文 20 行见 `first-frame-lines.txt`。

## 结论

SLO-01 首帧门禁在 **Release 签名包**上以 n=20、P95=2640ms 通过；链路为 2.4GHz Wi-Fi（差于 A/B 档 5GHz），因此对 5GHz 场景按保守结论成立。

## 复现要点（踩过的坑）

- `--capture auto`（ddagrab）冷启动比 `--capture desktop`（gdigrab）多 ~2.3s，会把 auth 口径顶到 4.8~9.5s；对齐 T06824 口径必须用 `desktop`。
- 应用被系统挂起时 `am start` 报 `SuspendedAppActivity`，不是崩溃；`pm unsuspend <pkg>` 即恢复。
- 无线调试的设备序列号是 mDNS 名（`adb-<SN>-<随机>._adb-tls-connect._tcp`），脚本里不能用 USB 序列号。
- 每轮结束要 `taskkill /T` 并清残留 `java.exe`（命令行含 `pc-client`），否则残留进程会重连抢会话。
