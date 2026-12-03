# T06907 网络门按传输介质判定 — 真机 USB 现场取证（2026-12-03）

## 任务

`T06907`（三期，派生自 T06121）：网络门只看 Wi-Fi 频段、不看传输介质，导致 USB（adb forward）链路在手机连 2.4GHz 时被结构性封顶到 720p30。

修复提交：

- `60bb6f7` — 引入 `TransportMedium`；`FourGates.networkCeiling` 对 USB/以太网不按 Wi-Fi 频段封顶；`ReceiverSession.handle` 检测 loopback 覆盖为 `USB_ADB`。
- `1be191c` — PRD 8.7 按传输介质重述。

## 现场拓扑

- 接收端：真机 A2-sha256-86941738 / Android 15 / API35，USB 序列 `R5CR716VVEM`，端口 41523。
- 链路：`adb forward tcp:41523 tcp:41523`，媒体全部走 USB，发送端连 `127.0.0.1:41523`。
- 发送端：PC 客户端 dist，`--capture desktop --width 1920 --height 1080 --fps 60`，编码后端 FFmpeg（`AIRMIRROR_FFMPEG`）。
  首轮用 JCodec 软编只有 1–2fps，链路带宽不足会触发接收端主动降档，不能用于判门；改用 FFmpeg 后稳定 56–63fps。
- APK：手机上已装包与 `.scratch/t04497-build/.../AirMirror-0.1.0-m0-universal-debug.apk` 同为 6,886,302 B，
  证书 SHA-256 `4c3a36f8787872b5244ab42ef166840a81555891c14a261de115205a151ba1bd`，含本次修复。

## 三条腿结果

| 腿 | 手机 Wi-Fi 状态 | 接收端上限日志 | 发送端 | 接收端解码 |
| --- | --- | --- | --- | --- |
| p3 2.4GHz | 已连热点，`Frequency: 2462MHz`，IP `IP-sha256-62765a29` | `ceiling 1080p60 ... gates=1080p60 transport=USB_ADB`（23:31:19.726） | `backend=ffmpeg`，fps 56.5–63.0，`eff=1920x1080@60` | `received=2490 decoded=2490`，关键帧丢 0、晚到丢 0，p99 9ms |
| p4 Wi-Fi 关闭 | `Wifi is disabled` | `ceiling 1080p60 ... gates=1080p60 transport=USB_ADB`（23:32:42.445） | fps 60.4，`eff=1920x1080@60` | `received=1440 decoded=1440`，关键帧丢 0，p99 8ms |
| p3b 5GHz | 已连热点 5GHz，`Frequency: 5805MHz`，同一 SSID | `ceiling 1080p60 ... gates=1080p60 transport=USB_ADB`（23:35:59.821） | fps 58.6–61.2，`eff=1920x1080@60` | `received=4500 decoded=4500`，关键帧丢 0、晚到丢 0，p99 8ms |

结论：同一 USB 链路下，2.4GHz、Wi-Fi 关闭、5GHz 三种状态的上限均为 `1080p60`、`transport=USB_ADB`，档位不再随 `svc wifi` 开关或频段翻转，符合验证判据；5GHz 腿也已补齐（5805MHz）。

## 复现命令

```powershell
adb -s <serial> forward tcp:41523 tcp:41523
$env:AIRMIRROR_FFMPEG='<ffmpeg.exe>'
java -cp "<pc-client>\lib\*" io.github.wangnan05563.airmirror.pc.Main `
  --host 127.0.0.1 --port 41523 --code <PIN> --device-id t06907 `
  --capture desktop --audio false --width 1920 --height 1080 --fps 60 --seconds 60
adb -s <serial> shell "logcat -d -v time | grep -E 'ceiling |received='"
```

## 附件

- `p3-24g-sender.log` / `p4-wifioff-sender.log` / `p3b-5g-sender.log`：发送端逐秒 `[stats]`。
- `p3-24g-receiver.png` / `p4-wifioff-receiver.png` / `p3b-5g-receiver.png`：手机 `screencap`。
  接收端窗口带 `FLAG_SECURE`，截图为黑屏（系统保护），画面内容以解码帧计数与时延为准。
