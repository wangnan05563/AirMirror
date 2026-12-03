# T04497 设备维度连接限流 · 真机现场取证（2026-12-03）

## 结论

**判据① 设备维度静默：通过。** 同一 `deviceId` 在两条来源间交替被拒 6 次后，接收端在手机 logcat 打出：

```
I/AirMirrorReceiver: abuse guard on: peer=0s device=60s silent
```

此时两个来源各自只记了 3 次（均未到 6 次阈值），静默完全由 **device 维度**触发。随后第 7 笔仍用同一 `deviceId`、只走 LAN：

```
I/AirMirrorReceiver: device throttled: 58 left
```

PC 发送端收到 `连接过于频繁，请 58 秒后再试`。

**判据② 换 deviceId 不被设备维度误伤：通过。** 第 8 笔换成 `t04497-neighbor` 后没有出现 `device throttled`，也没有新的 `abuse guard`（`device=60s` 只属于原 deviceId）；它被拦是因为**全局投屏码错误锁**（前 6 笔错码已触发 `TOO_MANY_ATTEMPTS`），与设备维度无关。两个限流器职责独立，证据见下。

## 环境

| 项 | 值 |
|---|---|
| 手机 | A2-sha256-86941738 / Android 15 / API35，无线调试 `IP-sha256-44de453b:5555` |
| PC | Windows，WLAN `IP-sha256-1849a759` |
| 安装包 | 当前 `main` HEAD `1be191cb42372e4f6953a1012183b0ade384e968` 的 debug APK（SHA-256 `A68D72261579E514083D6001547337F671243A13F8941D8A89E81F59AC4F6D80`） |
| 来源 A | LAN 直连 `IP-sha256-44de453b:41523`，接收端看到的 peer 为 PC 的 WLAN 地址 |
| 来源 B | `adb forward tcp:41533 tcp:41523` 后连 `127.0.0.1:41533`，接收端看到的 peer 为 `127.0.0.1` |
| 发送端 | 同一 worktree 构建的 `pc-client installDist`，命令行 `--device-id` 显式指定身份 |
| 错码 | 每次读取接收端当前 6 位码后，首位 +1；码值不落盘、不写证据 |

## 为什么必须先换到当前 main 构建

早前手机装的是 `.scratch/t06834` 工作树（`t05762` 分支）的 APK。该构建仍把投屏码校验放在 **HELLO 握手**里（`CodeAnchor.REFUSED`），错码在 AUTH 之前就被拒，接收端只按 peer 记账，**deviceId 根本没进入节流账本**。同一脚本在该构建上跑 8 笔只得到 8 条 `connection failed: 投屏码不正确`，第 7 笔起只有 `peer in silent window`，不可能出现 `device=…`。

当前 main 已按 T06828 把码的持有证明移到 **加密通道内的 AUTH**；AUTH 被拒时 `ReceiverSession.blockedOut()` 才能同时记 `peer` 与 `request.deviceId`。因此本任务的有效验收必须以当前 main 构建为准，不能用 t06834 旧包的结果下结论。

## 步骤

1. 从 `main` HEAD 建干净 worktree `.scratch/t04497-build`，`gradlew :app:assembleDebug` 与 `:pc-client:installDist`；`adb -s IP-sha256-44de453b:5555 install -r -d` 覆盖安装。
2. `am force-stop` 后 `am start --user 0 -n io.github.wangnan05563.airmirror/.ui.ReceiverActivity`，重启接收端清空上一轮节流内存；`uiautomator dump` 读取当前 6 位码（断言 `package` 为 AirMirror，取完删除 `/sdcard/ui.xml`）。
3. `adb forward tcp:41533 tcp:41523` 建立第二条来源。
4. 依次执行 8 笔，每笔 sender 只跑约 2.4s 后强杀，避免进程 3s 自动重连把账多记：
   `LAN → loop → LAN → loop → LAN → loop`（同一 `deviceId=t04497-wireless`）→ `LAN`（同 deviceId）→ `LAN`（`deviceId=t04497-neighbor`）。
5. 全程只认手机侧 logcat，不把 PC 发送端自报当判据。

## 证据

- `receiver-throttle.log`：手机 `AirMirrorReceiver` 原始 logcat，含 `abuse guard on: peer=0s device=60s silent` 与 `device throttled: 58 left`。
- `n1-lan1.out` … `n8-neighbor-lan.out`：8 笔发送端原始输出。前 4 笔 `投屏码不正确`；第 5、6 笔 `投屏码错误次数过多`（全局码锁）；第 7 笔 `连接过于频繁，请 58 秒后再试`（设备维度）；第 8 笔 `投屏码错误次数过多`（换 deviceId 后无设备维度拦截）。

## 边界

- 第 8 笔无法拿到 `投屏码不正确`，因为同一轮前 6 笔错码已把全局投屏码锁住（`TOO_MANY_ATTEMPTS` 先于码比对）。判据②只主张“未被 device 维度误伤”，不主张“新 deviceId 一定能正常授权”。
- 本轮 6 笔全部走 TCP 无线调试链路；USB adb 条目仍同时在线，未做物理拔线，故不宣称“USB 已移除”。手机命令均显式 `-s IP-sha256-44de453b:5555`。
