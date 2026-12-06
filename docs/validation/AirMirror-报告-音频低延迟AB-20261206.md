# AirMirror 音频低延迟 A/B 真机 10 分钟复测报告（T07246，2026-12-06）

## 结论

- **T07246 的两档各 600 秒、1920x1080@30 连续会话已完成**，同一真机、同一 debug 构建；两腿媒体时间与墙钟偏差均 <1%，`rendered/received` 均 >99.8%，A/B 数据有效。
- 低延迟档达到目标水位：`钟领先发声` p50 **150→22ms**，p90 **158→24ms**，max **161→24ms**；中位数下降 85%。
- **但低延迟档的 `underrunCount` 增量是默认档的 3.3 倍（345 vs 104，34.7 vs 10.4 次/分）**，`decoder busy` 也更多（10 vs 3），并出现 5 次 `HARD_ALIGN`。按 T07194 的边界「若出现欠载，回退并记录设备白名单」，低延迟档不能直接判通过。
- 相关性都偏弱：剔除启动前 5 个采样后，corr(`钟领先发声`, `缓冲`) 默认档 0.408，低延迟档 0.244。`缓冲` 不是 `钟领先发声` 的单一解释变量。
- **主观听感仍是缺口**：本轮没有人耳听测或录音回放，不能声称“无破音/无卡顿”；只能用欠载、队列丢弃和 `对耳` 跳变作代理。低延迟档的音频不连续风险明显更高。
- 建议：生产默认在本设备上回退 `low_latency=false`，或建立低延迟设备白名单；T07194 保持待办，不标 verified。

## 测试方法

### 设备与构建

- 真机：Android 15，原生 1080x2400，USB/ADB；按 SLO §04 脱敏，不记录机型、序列号、局域网地址。
- 接收端：同签名 debug 包，`quality_lock=FHD60` 的无 BOM prefs。
- 发送端：PC `i7-1165G7 / Iris Xe`，DDAGRAB + QSV 测试构建；`--capture auto --audio true --width 1920 --height 1080 --fps 30 --bitrate 12000`。
- 音频源：10 秒 48kHz 双声道 1kHz 正弦循环播放，保证发送端持续有系统声音；没有声音时 `AudioSilenceWatch` 会停发音频，欠载数据无效。

### 档位控制

`AudioOut.lowLatencyDefault` 生产默认 `true`，所以默认档必须显式广播 `false`，不能靠“不广播”当默认档：

```powershell
adb shell am broadcast -p io.github.wangnan05563.airmirror.clockprobe `
  -a io.github.wangnan05563.airmirror.DEBUG_AUDIO_MODE --ez low_latency false   # 默认档
adb shell am broadcast -p io.github.wangnan05563.airmirror.clockprobe `
  -a io.github.wangnan05563.airmirror.DEBUG_AUDIO_MODE --ez low_latency true    # 低延迟档
```

两条腿都在启动后从接收端日志确认字段真的变了：

```text
I/AirMirrorDebugAudio: lowLatencyDefault=false   # 默认档
I/AirMirrorDebugAudio: lowLatencyDefault=true    # 低延迟档
I/AirMirrorReceiver: ceiling 1080p60 ... lock=1080p60
I/AirMirrorReceiver: audio pipeline up: 48000Hz/2ch aac-lc
```

### 采集

- 接收端 `am force-stop` 后冷启动，确认 `lock=1080p60` 和 `audio pipeline up`，再广播档位；
- 发送端启动 600 秒，接收端 `adb logcat -v time` 连续落盘，结束后 `peer closed`；
- 解析 `AirMirrorReceiver` 的 `av-drift` 行，取 `钟领先发声`、`缓冲`、`欠载`、`对耳`、`画面PTS`、`音频时钟`；
- p50/p90 按最近秩取；相关性用 Pearson，剔除启动前 5 个采样，避免 0/启动值污染。

## 结果

| 指标 | 默认档 | 低延迟档 |
| --- | --- | --- |
| 档位确认 | `lowLatencyDefault=false` | `lowLatencyDefault=true` |
| 墙钟 / 媒体 PTS | 600s / 597.9s | 600s / 596.7s |
| 接收 / 解码 / 渲染 | 18030 / 18017 / 18011 | 17940 / 17937 / 17917 |
| `rendered/received` | 99.89% | 99.87% |
| 发送端出帧 | 18032 帧 ≈30.0fps | 17927 帧 ≈29.9fps |
| `钟领先发声` p50 / p90 / max | **150 / 158 / 161ms** | **22 / 24 / 24ms** |
| `缓冲` p50 / p90 / max | 268 / 339 / 533ms | 209 / 326 / 513ms |
| corr(lead, buffer) | 0.408 | 0.244 |
| `欠载` 增量 / 速率 | 104 / **10.4 次/分** | 345 / **34.7 次/分** |
| `音帧 / 已播` | 28183 / 27665（差 518） | 28043 / 27450（差 593） |
| `audio queue full` / `decoder busy` | 1 / 3 | 1 / 10 |
| `对耳` 绝对值 p50 / p90 / max | 153 / 235 / 677ms | 56 / 159 / 461ms |
| `HARD_ALIGN` / `MICRO_ADJUST` / `NONE/SYNCED` | 5 / 103 / 229 | 5 / 171 / 195 |

### 媒体时间与实时性

- 默认档：发送端 18032 帧 ÷ 600s ≈30.05fps；接收端 18030 帧，PTS 从 1924ms 到 599836ms，推进 597.9s，墙钟 600s，偏差 -0.35%。
- 低延迟档：发送端 17927 帧 ÷ 600s ≈29.88fps；接收端 17940 帧，PTS 从 3370ms 到 600116ms，推进 596.7s，墙钟 600s，偏差 -0.55%。
- 两腿 `rendered/received` 均 >99.8%，没有出现 T07194 模拟器上的 `rendered=0` 或媒体时间停滞。

### `钟领先发声` 与 `缓冲`

- 默认档：启动后很快进入约 150ms 平台，p50 150、p90 158、max 161，分布很窄；`缓冲` 在 268ms 中位附近波动，最大 533ms。
- 低延迟档：稳定在 21–24ms，p50 22、p90 24、max 24；`缓冲` 中位 209ms，最大 513ms。
- 相关性：默认 0.408，低延迟 0.244。两者都不是强相关；低延迟档把主时钟与声卡水位解耦得更明显，不能用 `缓冲` 单独预测 `钟领先发声`。

### 欠载与音频连续性

- 默认档 `欠载` 从 1 增到 105，增量 104；按 597.9s 折算 **10.4 次/分**。
- 低延迟档从 7 增到 352，增量 345；按 596.7s 折算 **34.7 次/分**，是默认档的 3.3 倍。
- `decoder busy`：默认 3 次，低延迟 10 次；`audio queue full` 两档各 1 次（日志每 50 次丢弃才打一条，实际丢弃数大于日志条数）。
- `音帧/已播` 差值：默认 518 帧、低延迟 593 帧。该差值是解码写入队列与丢弃的代理，不等同于听众听到的延迟秒数，但方向与欠载一致：低延迟档音频链路更紧。

### `对耳` 与对齐状态

`钟领先发声` 是“主时钟比真实发声超前多少”的水位；`对耳` 才是当前听感偏差的代理。

- 默认档 `对耳` 绝对值 p50 153ms / p90 235ms / max 677ms；低延迟 p50 56ms / p90 159ms / max 461ms。低延迟档典型听感仍更好。
- 低延迟档 5 分钟附近出现 `av-drift 351ms -> HARD_ALIGN`，`对耳=375ms`；之后恢复到 `NONE/SYNCED`，收尾 `对耳=-44ms`。默认档也有 5 次 `HARD_ALIGN`，最大 677ms。
- 低延迟档 `MICRO_ADJUST` 171 次，高于默认 103 次；`NONE/SYNCED` 195 次，低于默认 229 次。说明低延迟档的同步器更频繁介入。

## 判定

1. **性能目标达到**：低延迟档 `钟领先发声` p50 22ms / p90 24ms / max 24ms，符合 T07194 的 ~20ms 目标。
2. **稳定性目标未达到**：低延迟档欠载 34.7 次/分，是默认档 3.3 倍；`decoder busy` 3.3 倍；存在 `对耳` 461ms 瞬时跳变。按 T07194 边界，**不能把低延迟档直接判为通过**。
3. **生产默认需要回退/白名单**：当前 `AudioOut.lowLatencyDefault=true` 对该设备不成立。应在本设备回退 `false`，或按设备型号建立低延迟白名单；白名单外默认走普通 AudioTrack。
4. **主观项未验收**：没有人耳听测/录音，不能写“无破音/无卡顿”。欠载和 `对耳` 跳变只能证明风险，不替代听感。

## 代码与测试改动

本轮为了让真机 1080p30 实时，发送端有两处未提交改动，随本记录一起提交：

- `pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/FfmpegCaptureEncoder.kt`
  - DDAGRAB 模式优先 `h264_qsv`，不可用再回退 `libx264` / `libopenh264`；
  - QSV 时滤镜追加 `format=nv12`：`hwdownload,format=bgra,scale=1920:1080:flags=fast_bilinear,format=nv12`；
  - WGC/GDIGRAB 仍固定软编，避免 `h264_mf` 在管道输入上不出帧/崩溃。
- `pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/SenderEngine.kt`
  - DDAGRAB/AUTO 首帧宽限从 5s 放宽到 30s（DDAGRAB 首帧约 14–15s）；其他采集模式保持 5s。

这两处是**测试构建改动**，不是 T07194 的低延迟音频逻辑；提交信息会单独标注。发送端日志没有打印最终编码器名，QSV 选择来自代码路径和 30fps 实测，不是日志直证；后续建议补 `encoder=` 日志。

## 证据

- `docs/validation/evidence/t07246-realdevice-10min-ab-20261206/README.md`
- `t07246-default-600s.receiver.log` / `.sender.log`
- `t07246-lowlatency-600s.receiver.log` / `.sender.log`
- `t07246-default-600s.samples.csv` / `t07246-lowlatency-600s.samples.csv`
- `analyze_t07246.py`

日志只保留 AirMirror 行并脱敏，不含机型、序列号、局域网地址。

## 下一步

- 低延迟回退/设备白名单：已建派生单 T07247。
- 主观听感：需要现场人耳或扬声器录音复核，尤其是低延迟档 5 分钟附近的 `HARD_ALIGN`。
- 若要继续把低延迟作为生产默认，先解决欠载：优先查 `AudioTrack` 写入节流、AAC 解码突发与 `对耳` 硬对齐的触发条件，再复跑 10 分钟。
