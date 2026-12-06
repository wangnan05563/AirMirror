# AirMirror 音频低延迟按设备白名单回退与 10 分钟复测（T07247，2026-12-06）

## 结论

- **白名单回退已落地并在真机生效**：新增 `LowLatencyAudioPolicy`，当前 `ALLOWLIST` 为空；`AudioOut.lowLatencyDefault` 不再硬编码 `true`，而是按 `manufacturer|model|device` 的 SHA-256 脱敏键 + API 26+ 计算。白名单外一律 `lowLatencyDefault=false`。
- 真机冷启动直接证据：`I/AirMirrorAudio: audio track lowLatency=false key=61c6b1c7`；低延迟档显式广播后为 `audio track lowLatency=true key=61c6b1c7`。设备完整哈希不入库、不展示。
- **10 分钟双档复测不通过**：低延迟档 `欠载` 增量 673（67.5 次/分），默认档 33（3.3 次/分），是默认档的 **20.4 倍**，远超 T07247 的 1.5 倍门槛。低延迟档没有任何理由重新进入白名单，A 档真机继续回退。
- 稳定性其余两项：两档 `rendered/received` 分别 99.94% / 99.88%，均 >95%；低延迟档 `对耳` 绝对值 p50 52ms、p90 139ms、max 562ms，>300ms 仅 3 个孤立样本、最长连续 1 个，未出现“持续 >300ms”跳变。但欠载一项已足以判失败。
- `钟领先发声` 仍达到目标：默认档 p50 151ms，低延迟档 p50 22ms、p90/max 24ms。
- **主观项未验收**：没有人耳听测或录音回放，不能写“无破音/无卡顿”；欠载、`对耳`、队列计数只是代理指标。

## 策略实现

### `LowLatencyAudioPolicy.kt`

- `ALLOWLIST: Set<String> = emptySet()`：当前没有机型通过 T07247 的 10 分钟门槛，全部先回退。
- `isEnabledForCurrentDevice()`：`sdk >= O && key in ALLOWLIST`。
- `deviceKey(manufacturer, model, device)`：三者小写、去空白后拼 `|`，SHA-256 取前 8 字节，输出 16 位小写十六进制。
- 不使用 `Build.SERIAL`、ANDROID_ID、局域网地址；代码和日志不记录原始机型。
- 注释明确口径：只有完成 10 分钟、1080p30、双档 A/B，且低延迟档欠载不高于默认档 1.5 倍的机型，才允许把键加入白名单。

### `AudioOut.kt`

- 构造参数注释改为“生产默认由白名单决定，debug 可覆盖”。
- `newTrack()` 增加日志：`audio track lowLatency=$lowLatency key=<hash前8位>`。
- 伴生对象：
  ```kotlin
  @Volatile
  var lowLatencyDefault: Boolean = LowLatencyAudioPolicy.isEnabledForCurrentDevice()
  ```
- 生产路径不再无条件请求 `PERFORMANCE_MODE_LOW_LATENCY`；只有白名单命中且 API 26+ 才设置。

### 单测

`LowLatencyAudioPolicyTest` 4 项全部通过（`:app:testDebugUnitTest --tests "...LowLatencyAudioPolicyTest"`，JDK17）：

- 空 allowlist 必回退；
- 只有精确哈希键才启用；
- API 25 永不启用；
- 同一输入稳定、长度 16、十六进制小写，换 model 键不同。

## 真机复测

### 设备与构建

- 真机：Android 15，原生 1080x2400，USB/ADB；按 SLO §04 脱敏，不记录机型、序列号、局域网地址。
- 接收端：同签名 debug 包，`quality_lock=FHD60` 的无 BOM prefs；两腿冷启动均见：
  ```text
  ceiling 1080p60 decode H.264+H.265 gates=1080p60 transport=USB_ADB lock=1080p60
  audio pipeline up: 48000Hz/2ch aac-lc
  ```
- 发送端：PC `i7-1165G7 / Iris Xe`，DDAGRAB + QSV 测试构建；`--capture auto --audio true --width 1920 --height 1080 --fps 30 --bitrate 12000`。
- 音频源：10 秒 48kHz 双声道 1kHz 正弦循环，保证发送端持续有系统声音。

### 档位控制

- 默认档：**不广播**，让生产默认值生效；启动后确认 `audio track lowLatency=false`。
- 低延迟档：冷启动后广播
  ```powershell
  adb shell am broadcast -p io.github.wangnan05563.airmirror.clockprobe `
    -a io.github.wangnan05563.airmirror.DEBUG_AUDIO_MODE --ez low_latency true
  ```
  确认 `AirMirrorDebugAudio: lowLatencyDefault=true` 后才启动发送端。

### 采集与统计

- 每条腿：`am force-stop` 冷启动接收端，`adb logcat -c` 后连续抓 `adb logcat -v time`，发送端跑 600 秒，结束 kill 发送端。
- 解析 `AirMirrorReceiver` 的 `av-drift` 行；`欠载` 取首末差值，按媒体 PTS 时长折算每分钟；p50/p90 最近秩；相关性为 Pearson，剔除前 5 个采样。
- `对耳` 取绝对值；`持续 >300ms` 定义为相邻采样连续超阈值，本轮采样间隔约 2.1 秒。

## 结果

| 指标 | 默认档 | 低延迟档 |
| --- | --- | --- |
| 档位证据 | `audio track lowLatency=false key=61c6b1c7` | `lowLatencyDefault=true`；`audio track lowLatency=true key=61c6b1c7` |
| 发送端时长 / 媒体 PTS | 600s / 597.2s | 600s / 597.9s |
| 接收 / 解码 / 渲染 | 18000 / 17994 / 17989 | 18060 / 18050 / 18038 |
| `rendered/received` | **99.94%** | **99.88%** |
| 发送端出帧 | 17962 帧 ≈29.9fps | 18061 帧 ≈30.1fps |
| `钟领先发声` p50 / p90 / max | 151 / 158 / 161ms | **22 / 24 / 24ms** |
| `缓冲` p50 / p90 / max | 180 / 253 / 330ms | 106 / 198 / 293ms |
| corr(lead, buffer)，剔除前 5 样本 | 0.113 | 0.111 |
| `欠载` 增量 / 速率 | 33 / **3.3 次/分** | 673 / **67.5 次/分** |
| `音帧 / 已播` | 28135 / 28129 | 27639 / 27669 |
| `audio queue full` / `decoder busy` | 0 / 0 | 0 / 0 |
| `对耳` 绝对值 p50 / p90 / max | 171 / 264 / **960ms** | 52 / 139 / 562ms |
| `对耳` >300ms 样本数 / 最长连续 | 15 / **8** | 3 / **1** |
| `HARD_ALIGN` / `MICRO_ADJUST` / `NONE-SYNCED` | 1 / 44 / 240 | 2 / 58 / 229 |

### 媒体时间与实时性

- 默认档：接收 18000 帧，PTS 2181→599383ms，推进 597.2s；发送端 17962 帧 ÷ 600s ≈29.9fps。
- 低延迟档：接收 18060 帧，PTS 8955→606878ms，推进 597.9s；发送端 18061 帧 ÷ 600s ≈30.1fps。
- 两档 `rendered/received` 均 >99.8%，没有媒体时间停滞或 `rendered=0`。

### 欠载是决定性差异

- 默认档 `欠载` 0→33，增量 33；按 597.2s 折算 3.3 次/分。
- 低延迟档 1→674，增量 673；按 597.9s 折算 67.5 次/分，是默认档的 **20.4 倍**。
- 低延迟档采样中段（约 309 次、599 次）欠载持续上升，不是启动/收尾的单次跳变；`音帧/已播` 出现已播比音帧多 30 的计数不闭合，方向与队列饥饿一致。
- 两档均未出现 `audio queue full` / `audio decoder busy` 日志，说明本轮低延迟欠载主要不是显式队列满/解码忙丢弃，而是 `AudioTrack` 水位过低导致的持续补数/欠载；该推断只用于定位，不作为验收替代。

### `对耳` 与同步状态

- 低延迟档 `对耳` 典型值明显更好：p50 52ms、p90 139ms；但 316s 出现单样本 562ms 的 `HARD_ALIGN`，随后恢复，未形成持续偏移；最长连续 >300ms 仅 1 个采样。
- 默认档反而出现 69–84s 连续 8 个采样 `对耳` 390–426ms（约 17 秒），以及 460.5s 单样本 -960ms 的 `HARD_ALIGN`。因此**不能声称默认档本轮完全干净**；它的欠载仍显著低于低延迟档，但 `对耳` 口径下默认档也有一次持续偏移。
- 该差异不影响 T07247 的核心判定：低延迟档欠载 20.4 倍，已经超过 1.5 倍门槛。

### 收尾边界

- 低延迟档发送端最后一行 `[status] 音频：AAC：AAC 编码器退出：exit=1` 出现在 600 秒结束、脚本 kill 发送端之后；接收端音频时钟继续推进到 606.9s，未在会话中段停音。该行是收尾 artifact，不计为会话内音频中断。
- `stderr` 有 FFmpeg `More than 1000 frames duplicated` 警告，属于 30fps 输出转换的重复帧提示；发送端实际出帧 30.1fps，接收端媒体 PTS 连续，未作为失败项。

## 判定

1. **回退策略通过**：生产默认在本机为 `lowLatency=false`，日志键为脱敏哈希前缀；API 26+ 与白名单条件均有单测覆盖。
2. **性能复测不通过**：低延迟档欠载 67.5 次/分，是默认档 3.3 次/分的 20.4 倍，远超 1.5 倍门槛；不能把本机加入白名单。
3. **其余门槛**：`rendered/received` 99.88% >95%；`对耳` 无持续 >300ms（最长连续 1 个采样）；`钟领先发声` p50 22ms 达目标。仅欠载一项即否决。
4. **白名单维持为空**：当前没有机型完成“低延迟欠载 ≤ 默认档 1.5 倍”的 10 分钟证据；后续新增条目必须附同口径 A/B。
5. **主观项未验收**：无人耳/录音，不能写“无破音/无卡顿”。

## 代码与证据

- 代码：`app/src/main/java/io/github/wangnan05563/airmirror/media/LowLatencyAudioPolicy.kt`、`AudioOut.kt`、`app/src/test/java/.../LowLatencyAudioPolicyTest.kt`。
- 证据：`docs/validation/evidence/t07247-realdevice-10min-ab-20261206/`（README、两腿 receiver/sender 日志、CSV、`analyze_t07247.py`）。
- 日志只保留 AirMirror 行；投屏码已删除，握手对端已脱敏；不含机型、序列号、局域网地址、MAC。

## 下一步

- T07194 继续保持待办；本机不启用低延迟。
- 若要把低延迟重新作为候选，需要先解释本轮欠载从 T07246 的 34.7 次/分升到 67.5 次/分的原因（设备热状态、`AudioTrack` 缓冲、AAC 解码突发、测试音电平），再按同口径复跑。
- 主观听感仍需现场人耳或扬声器录音复核。
