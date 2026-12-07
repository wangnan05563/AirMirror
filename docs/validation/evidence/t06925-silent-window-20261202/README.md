# T06925 静默窗跨码有效期自愈：AVD 现场取证（2026-12-02）

## 结论

在 API24 AVD `emulator-5554`（`E:\Android\avd\am_soak_b24.avd`）上完成三项现场判据：

| 判据 | 实测 |
| --- | --- |
| 接收端静默窗真实触发 | `abuse guard on: peer=60s device=60s silent`，随后 6 条 `connection shed: peer in silent window …` |
| 同一发送端进程恢复 | PID `462` 全程未重启；退避序列 `[3, 6, 12, 15, 15]`；`pid-alive=1`；最终 `握手成功` / `已授权` |
| 邻居不误伤 | 不同源地址 `127.0.0.2` + 不同设备标识的错码发送端得到 5 次 `CODE_DENIED`，`connection shed=0` |

本次按 Owner 2026-12-02 裁决执行：**允许发送端在同一进程里换码**。原判据中的“未被人工干预就恢复”已调整为“同一发送端进程不重启、跨过投屏码有效期后换新码再授权”；接收端静默窗、递增退避、邻居分键三条仍保留。

## 现场过程

1. `D0` 只启动一次 `ReceiverActivity`，读取当前 6 位投屏码；之后阶段中途不 `force-stop` 接收端。
2. `D1` 错码发送端连续打错码，接收端在 `14:47:02.143` 打 `abuse guard on`，静默窗 60 秒；随后出现 `57s/54s/48s/38s/36s/34s left` 的 `connection shed`。
3. `D2` 同一发送端进程 `462` 从 `t=43s` 起带旧码重连：

   - `3 秒后重连`
   - `connection closed during handshake；6 秒后重连`
   - `…；12 秒后重连；疑似被接收端限流，已退避到 12s`
   - `…；15 秒后重连；疑似被接收端限流，已退避到 15s`
   - `…；15 秒后重连；疑似被接收端限流，已退避到 15s`
   - `等待新的投屏码…`
   - `握手成功 v1，对方=Android SDK built for x86_64，已加密`
   - `已授权，开始采集 1280x720@15`

   `t=86s` 清空码文件让同一进程暂停重连；`t=100s` 写入新码；`t=109s` 同一 PID 授权，脚本断言 `pid-alive=1 换码=1`。投屏码值不落日志、不落本文件。
4. `D3` 邻居发送端使用 `--bind-address 127.0.0.2` 与 `--device-id t06925-neighbor`，从不同 peer 打错码：

   - 4 次 `投屏码被拒：投屏码不正确`
   - 第 5 次起 `投屏码被拒：投屏码错误次数过多`（这是**码维度**的连续错码锁，不是 `connection shed` 静默窗）
   - `receiver-neighbor.txt` 中 `connection shed=0`

## 代码改动

- `pc-client/.../SenderEngine.kt`
  - `Config.codeProvider`：每次重连重新取码；空串表示暂停重连等待新码，不空码撞击。
  - `Config.deviceId`：测试/多实例隔离身份。
  - `Config.bindAddress`：仅测试用源地址绑定，构造不同 peer 验证 `ConnectThrottle` 分键。
  - `updateCode()`：运行中换码，不重启进程、不重建采集。
  - `runSender()`：码源为空时等待，授权使用 `config.deviceId ?: PcIdentity.deviceId()`。
- `pc-client/.../Main.kt`
  - CLI：`--code-file`、`--device-id`、`--bind-address`。
  - GUI：投屏码输入框回车调用 `engine.updateCode()`，不重启进程。
- `pc-client/src/test/.../SenderEngineReconnectTest.kt`
  - 新增 `reconnectUsesCodeFromProviderAfterChange`：假接收端第一轮收 `111111`，第二轮收 `222222`，验证同一 `SenderEngine` 换码。

构建与测试：

> 缓存路径说明（2026-12-07）：以下为 2026-12-02 的现场命令；其中 `E:\Android\gradle_cache` 已废弃，当前统一使用 `D:\UserData\Data_Gradle`。

```powershell
$env:JAVA_HOME='E:\Android\jdk17\jdk-17.0.20.1+1'
$env:GRADLE_USER_HOME='E:\Android\gradle_cache'
.\gradlew.bat :pc-client:test --tests 'io.github.wangnan05563.airmirror.pc.SenderEngineReconnectTest' :pc-client:installDist --offline
```

结果 `BUILD SUCCESSFUL`；使用 `release/build/pc-client/install/pc-client` 的 `installDist` 产物运行。

## 复现命令

```powershell
& 'F:\Program Files\Git\bin\bash.exe' 'D:\code\otherProjects\AirMirror\.scratch\t06925-recovery4.sh'
```

脚本已随证据归档为 `run-t06925.sh`。运行前确保 `emulator-5554` 在线、接收端为可显示投屏码的初始态；脚本只做 `adb forward tcp:41533 tcp:41523`，阶段中途不重启接收端。

## 证据文件

- `run-output.txt`：最终一轮控制台判定，含 `breach=1 same=1 rotated=1 neighbor_denied=5`。
- `receiver-main.txt`：静默窗与 `connection shed` 原始 logcat。
- `recovery-sender.txt`：同一进程退避、等待新码、最终授权。
- `neighbor-sender.txt`：邻居错码被拒、无静默窗。
- `receiver-after-recovery.txt`、`receiver-neighbor.txt`：恢复后与邻居阶段的接收端日志。
- `wrong-sender.txt`：错码腿原始日志。
- `run-t06925.sh`：本轮脚本。

## 边界

- 本轮为 AVD（API24 x86_64）现场，不是物理手机；物理手机当前处于“仅信任设备”态，无法显示投屏码，故按 T06925 允许的 AVD 方案执行。
- 邻居腿通过发送端 `--bind-address 127.0.0.2` 构造不同源地址；API24 的 `adb emu redir` 在应用层被 `connection closed before HELLO` 截断，未作为证据。该参数仅测试用，不改变生产默认路径。
- 投屏码、设备序列号、机型名未写入日志或本文件。
