# T06908 档位来源可见信号证据（2026-12-02）

## 环境

- 接收端：AVD `am_soak_b24`（API 24，720x1280），debug APK `AirMirror-0.1.0-m0-universal-debug.apk`
- 发送端：PC client `release/build/pc-client/install/pc-client`，JDK 17
- 链路：`adb forward tcp:41523 tcp:41523`（USB/本机 loopback），请求档 `1920x1080@60 12000kbps`
- 发送端显式指定 FFmpeg：`-Dairmirror.ffmpeg=D:\code\Data_ffmpeg\bin\ffmpeg.exe`

## 判据

1. 请求档≠生效档时，状态层必须出现可辨识的降档说明，并写明压制方；
2. `[stats]` 每行必须带机器可读的 `gear=req=... eff=... by=...`；
3. 无压制时不得出现「被接收端上限压住」的说明（负对照见单测 `gearSignal ... by=none`）。

## 现场输出（`sender-gear.log`）

```
[status] 接收端画质上限 1280x720@30 5000kbps（降档来源=接收端上限），重建编码器
[status] FFmpeg 采集 1280x720@30 5000kbps（上限代次 1）
[status] 档位对照 请求 1920x1080@60 12000kbps → 生效 1280x720@30 5000kbps（已夹住，压制方=接收端上限，上限代次 1）
[stats] frames=1 fps=0.3 req=60 backend=ffmpeg gen=1 encode=n/a gear=req=1920x1080@60 eff=1280x720@30 by=receiver
[stats] frames=58 fps=52.6 req=60 backend=ffmpeg gen=1 encode=n/a gear=req=1920x1080@60 eff=1280x720@30 by=receiver
...
[status] 接收端画质上限 854x480@15 2000kbps（降档来源=接收端上限），重建编码器
[status] 档位对照 请求 1920x1080@60 12000kbps → 生效 854x480@15 2000kbps（已夹住，压制方=接收端上限，上限代次 2）
[stats] frames=184 fps=15.4 req=60 backend=ffmpeg gen=2 encode=n/a gear=req=1920x1080@60 eff=854x480@15 by=receiver
```

## 判读

- 状态层两次降档都带「降档来源=接收端上限」「压制方=接收端上限」，满足「说清被谁压下来」。
- `[stats]` 的 `gear=` 与状态层同源（均由 `SenderFallback.gearSignal/gearText` 产出），请求档、生效档、压制方三要素齐全。
- 负对照由 `SenderFallbackTest` 锁定：无压制时 `by=none`，码率被抬高时 `by=raised`，不得写成「已夹住」。

## 已知边界（本单未改）

- JCodec 回退路径没有按接收端上限重建编码器：同一现场 JCodec 仍按请求档出帧，`gear` 显示 `by=none` 而状态层已收到上限。该问题不属于「界面无说明」，本单未扩大改动；已在任务结果中记录为后续观察项。
- 本次 UI 证据取自 CLI `[status]` 流；GUI `statusLabel` 与 CLI 共用同一 `onStatus` 回调，`statsLabel` 共用 `Stats.label()`，未另开窗口截图。
