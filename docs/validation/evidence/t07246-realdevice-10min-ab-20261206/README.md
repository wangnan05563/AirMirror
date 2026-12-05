# T07246 真机 10 分钟双档 A/B（2026-12-06）

## 结论

两档各 600 秒、1920x1080@30 的连续会话已在同一台真机、同一构建上跑完，媒体时间与墙钟偏差均 <1%，`rendered/received` 均 >99.8%。A/B 有效。

| 口径 | 默认档（`low_latency=false`） | 低延迟档（`low_latency=true`） |
| --- | --- | --- |
| 墙钟 / 媒体 PTS | 600s / 597.9s | 600s / 596.7s |
| 接收 / 解码 / 渲染 | 18030 / 18017 / 18011 | 17940 / 17937 / 17917 |
| `rendered/received` | 99.89% | 99.87% |
| 发送端出帧 | 18032 帧 ≈30.0fps | 17927 帧 ≈29.9fps |
| `钟领先发声` p50 / p90 / max | **150 / 158 / 161ms** | **22 / 24 / 24ms** |
| `缓冲` p50 / p90 / max | 268 / 339 / 533ms | 209 / 326 / 513ms |
| corr(lead, buffer)，剔除前 5 个采样 | 0.408 | 0.244 |
| `欠载` 增量 / 速率 | 104 / **10.4 次/分** | 345 / **34.7 次/分** |
| `音帧 / 已播` | 28183 / 27665（差 518） | 28043 / 27450（差 593） |
| `audio queue full` / `decoder busy` | 1 / 3 | 1 / 10 |
| `对耳` 绝对值 p50 / p90 / max | 153 / 235 / 677ms | 56 / 159 / 461ms |
| `HARD_ALIGN` / `MICRO_ADJUST` / `NONE/SYNCED` | 5 / 103 / 229 | 5 / 171 / 195 |

**判定：低延迟档把 `钟领先发声` 中位数从 150ms 压到 22ms（-85%），但 `underrunCount` 是默认档的 3.3 倍，且 `对耳` 有 461ms 瞬时跳变。按 T07194 边界「若出现欠载，回退并记录设备白名单」，低延迟档不能直接判通过；生产默认应在本设备上回退为 `false`，或建立设备白名单后再启用。**

## 档位控制（A/B 有效性的关键）

`AudioOut.lowLatencyDefault` 生产默认为 `true`，因此默认档不能靠“不广播”得到。两条腿都在接收端启动后显式广播，并从接收端日志确认字段真的变了：

```powershell
# 默认档
adb shell am broadcast -p io.github.wangnan05563.airmirror.clockprobe `
  -a io.github.wangnan05563.airmirror.DEBUG_AUDIO_MODE --ez low_latency false

# 低延迟档
adb shell am broadcast -p io.github.wangnan05563.airmirror.clockprobe `
  -a io.github.wangnan05563.airmirror.DEBUG_AUDIO_MODE --ez low_latency true
```

日志证据：

```text
I/AirMirrorDebugAudio: lowLatencyDefault=false
I/AirMirrorReceiver: ceiling 1080p60 decode H.264+H.265 gates=1080p60 transport=USB_ADB lock=1080p60
I/AirMirrorReceiver: audio pipeline up: 48000Hz/2ch aac-lc
```

低延迟档对应 `lowLatencyDefault=true`。两次启动都出现 `lock=1080p60`，发送端均为 1920x1080@30；接收端实际渲染约 30fps。

## 曲线与相关性

`钟领先发声` 在两档都是稳态平台，不是偶发尖峰：默认档从启动后很快进入约 150ms，低延迟档稳定在 21–24ms。`缓冲` 的波动比 `钟领先发声` 大，两档相关性都只有弱到中等（0.408 / 0.244），说明 `缓冲` 不能单独解释 `钟领先发声`；低延迟档把主时钟与声卡水位解耦得更明显。

低延迟档的 `对耳` 中位数 56ms、p90 159ms，仍优于默认档的 153/235ms，但 5 分钟附近出现 `av-drift 351ms -> HARD_ALIGN`，最大值 461ms，属于可听风险；`钟领先发声` 的 22ms 不能直接当作“听众听到的偏差”。

## 主观听感（诚实缺口）

本轮**没有做人工听耳或录音回放**，因此不能声称“无破音/无卡顿”。可用的客观代理是：

- `underrunCount`：默认 +104，低延迟 +345；
- `audio queue full` 与 `decoder busy`：低延迟档 decoder busy 10 次，高于默认档 3 次；
- `对耳` 瞬时跳变与 `HARD_ALIGN`。

这些指标说明低延迟档存在更高的音频不连续风险，但不能替代人耳验收。AC-03 的主观项仍需现场听音或扬声器录音复核。

## 环境与复现

- 真机：Android 15，原生 1080x2400，USB/ADB 连接；已按 SLO §04 脱敏，不记录机型/序列号/局域网地址。
- 接收端：同签名 debug 包，`quality_lock=FHD60` 的无 BOM prefs；启动日志 `lock=1080p60`。
- 发送端：PC `i7-1165G7 / Iris Xe`，DDAGRAB + QSV 测试构建；`--capture auto --audio true --width 1920 --height 1080 --fps 30 --bitrate 12000`。
- 音频源：10 秒 48kHz 双声道 1kHz 正弦循环播放（`tone.wav`，未入库），保证发送端持续有系统声音。
- 每腿前 `adb forward tcp:41533 tcp:41523`；接收端 `am force-stop` 后冷启动，广播档位并确认日志，再启动发送端；`adb logcat -v time` 连续落盘 600 秒。

## 文件

- `t07246-default-600s.receiver.log` / `.sender.log`：默认档原始日志（仅保留 AirMirror 行，已脱敏）
- `t07246-lowlatency-600s.receiver.log` / `.sender.log`：低延迟档原始日志（同上）
- `t07246-default-600s.samples.csv` / `t07246-lowlatency-600s.samples.csv`：逐条 `av-drift` 采样（285/284 行）
- `analyze_t07246.py`：从 receiver 日志复算 p50/p90/max、相关性、欠载速率

复算：

```powershell
python analyze_t07246.py t07246-default-600s.receiver.log t07246-lowlatency-600s.receiver.log
```

## 备注

- 两条腿的发送端日志都出现 `接收端画质上限 1920x1080@30 12000kbps`，与质量锁 `lock=1080p60` 不矛盾：锁给的是解码上限，本次请求就是 30fps。
- 发送端日志没有打印最终编码器名；QSV 选择来自代码路径与 30fps 实测，不是日志直证。若要作为发布证据，建议后续在发送端补一行 `encoder=...`。
- `音帧/已播` 的差值是解码写入队列与丢弃的代理，不等同于“听众听到的延迟秒数”；主结论以 `钟领先发声`、`对耳`、`underrunCount` 为准。
