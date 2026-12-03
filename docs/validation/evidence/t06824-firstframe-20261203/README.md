# T06824 首帧样本 n=20 补齐 — 真机 5GHz USB 实测（2026-12-03）

## 目标

补 SLO-01 要求的首帧样本：A/B 档 5GHz 下 20 次，最近秩 P95 ≤ 3s。

## 现场条件

- 接收端：真机 Android 15 / API35（设备标识按 SLO §04 脱敏，不在证据中记录机型/序列号/IP）。
- 链路：USB `adb forward tcp:41523 tcp:41523`，发送端连 `127.0.0.1:41523`，媒体走 USB。
- Wi-Fi：接收端连 5GHz 热点，`Frequency: 5805MHz`（复跑前后一致）。
- 发送端：PC 客户端 `installDist`，FFmpeg 编码后端，`--capture desktop --width 1280 --height 720 --fps 30 --seconds 10`。
- 接收端 APK：复用真机已装的同签包（未卸载、未重装），保留既有信任库，符合「已信任设备首帧」口径；
  包早于 T06823 双口径打点，但 `first frame config+… auth+…` 打点本身不受影响。
- 每次连接前 `am force-stop` 接收端以清静默窗；启动后等待 8s 再取码，取到「投屏码XXXXXX，60 秒后更换」才使用。

## 结果

- 有效样本 **n=22**（超过门禁要求的 20）。
- 最近秩 P95 = **2223ms**，阈值 3000ms，**PASS**。
- min 2009ms / mean 2088.5ms / max 2233ms；22 条全部 ≤2233ms，无超过 3s 的样本。
- 逐样本清单：`samples.json`；原始 `first frame config+… auth+…` 行：`first-frame-lines.txt`（22 条）。

说明：过程中有若干次因投屏码 60s 轮换或连续错码触发「临时锁定」未建立会话，这些尝试**不计入首帧样本**；锁定解除后重新取码连接，只统计真实到达首帧的会话。

## 结论

SLO-01 首帧门禁在 A 档真机、5GHz、USB 链路下以 n=22、P95=2223ms 通过。T06824 的三项中，项 1（release 体积）与项 3（SLO §07/G3）此前已由 `381856f` 闭环，本证据补齐项 2，三项全部达成。

## 附件

- `samples.json`：22 条 `{n, auth, src}`。
- `first-frame-lines.txt`：22 条接收端首帧原文。
- `logcat-raw.txt`：两阶段采集追加的原始日志（含 SurfaceFlinger 首帧噪声行）。
