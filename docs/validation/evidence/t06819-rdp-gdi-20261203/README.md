# T06819 GDI 回退采集档帧率上限：真实 RDP 会话取证（2026-12-03）

## 结论

在备用 PC `IP-sha256-987f31ec` 的真实远程桌面会话里完成两条实链取证：

1. `--capture auto` 启动发送端，日志出现 `ddagrab 不可用（exit=-1），回退 gdigrab`，证明无 DXGI 的 RDP 会话会走到 GDI 回退链；该轮桌面源低于 1920x1080，GDI 实测 30fps，按代码判据不夹（低于全 HD 没有 15fps 实测依据）。
2. `--capture gdi` 在同一 RDP 主机、1920x1080 采集源上运行 60 秒，日志出现
   `采集档 WINDOW_GDIGRAB 抓取 1920x1080，实测上限约 15fps，已按 15fps 出帧`；
   `[stats]` 51 条，其中 46 条 `fps=14.5~15.5`，尾帧 `frames=785 fps=15.1`；stderr 无 `More than 1000 frames duplicated`。

`:pc-client:test` 在 JDK 17 下 `BUILD SUCCESSFUL`，全绿。

## 环境

- 远端 PC：`IP-sha256-987f31ec`，Windows，Administrator / RDP 会话（`mstsc` 1920x1080，Microsoft Remote Display Adapter 1920x1080）。
- 远端显示：物理 1920x1080；Windows 缩放 150%，PowerShell（DPI-unaware）读回 `1280x720`，Java 发送端显式 `-Dsun.java2d.dpiaware=false` 后按物理 `1920x1080` 采集。
- 发送端：当前 `main` 的 `pc-client` dist（`C:\AirMirror\t06819\pc-client`），JRE `ACCT-sha256-73d43c3e\AppData\Local\Programs\AirMirror-PC\app\runtime\bin\java.exe`，FFmpeg `C:\AirMirror\t07004\ffmpeg.exe`。
- 接收端：本机旧 `t06834` 构建 `--receive port 41524`（与当前发送端 AUTH 兼容，已授权），Tailscale `100.89.158.109:41524`。
- 调度通道：SMB 写脚本 + `schtasks /run /it`（远端会话 1 交互桌面）。

## 证据文件

| 文件 | 说明 |
| --- | --- |
| `auto-fallback-transcript.txt` | 第一轮 `--capture auto` 远端 `sender.log` 原样输出：`ddagrab 不可用（exit=-1），回退 gdigrab`，随后 `[stats]` 约 30fps（源低于全 HD，不触发 15fps 夹取） |
| `sender-gdi.log` | 第二轮 `--capture gdi` 完整 stdout：含 15fps 夹取提示，51 条 `[stats]`，46 条 14.5~15.5fps |
| `sender-gdi.err` | FFmpeg stderr：仅 `not enough frames to estimate rate`，无 `More than 1000 frames duplicated` |
| `remote-screen.txt` | 远端 `Screen.Bounds` / 显示适配器：`Microsoft Remote Display Adapter 1920x1080` |
| `receiver.log` / `receiver.err` | 本机接收端日志：授权、`[stats]` 收帧 |
| `pc-client-test.log` | `.\gradlew.bat :pc-client:test --offline`（`JAVA_HOME` 指向 JDK 17）成功输出 |

## 复现命令

远端脚本（SMB 写入）：

```powershell
java -Dfile.encoding=UTF-8 -Dsun.java2d.dpiaware=false `
  -Dairmirror.ffmpeg=C:\AirMirror\t07004\ffmpeg.exe `
  -cp 'C:\AirMirror\t06819\pc-client\lib\*' `
  io.github.wangnan05563.airmirror.pc.Main `
  --host 100.89.158.109 --port 41524 --code <6位码> `
  --device-id t06819-rdp --capture gdi --audio false `
  --width 1920 --height 1080 --fps 60
```

- `--capture auto` 用于取证 ddagrab→gdigrab 回退；`--capture gdi` 用于在真实 RDP 会话里固化 GDI 采集档、验证 15fps 上限。
- 接收端 6 位码每 60s 轮换，发送端必须在取码后立即启动；本轮接收端日志见 `receiver.log`。

## 边界

- 第一轮 auto 回退的采集源低于 1920x1080（PowerShell 读回 1280x720），所以 GDI 跑到 30fps 且不夹，这是代码既定判据，不是漏夹。
- 第二轮 15fps 夹取用 `--capture gdi` 显式选 GDI，在同一 RDP 主机、同一 FFmpeg、同一接收端下完成；`采集档 ... 抓取 1920x1080` 证明判据按采集源尺寸生效。
- `[stats]` 的 `gear.eff=1920x1080@30` 是接收端画质上限代次，不等于采集档实际帧率；实际 `fps=15` 与 `[status] 已按 15fps 出帧` 一致。
