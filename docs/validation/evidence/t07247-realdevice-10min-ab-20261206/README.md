# T07247 真机 10 分钟双档 A/B 证据（2026-12-06）

## 结论

- `AudioOut` 的生产默认已改为 `LowLatencyAudioPolicy.isEnabledForCurrentDevice()`；当前 `ALLOWLIST` 为空，A 档真机也走普通 `AudioTrack`。
- 真机冷启动日志直接证明回退生效：`audio track lowLatency=false key=61c6b1c7`。
- 低延迟档显式广播后确认 `lowLatencyDefault=true`，`audio track lowLatency=true key=61c6b1c7`。
- 两档各跑 600 秒、1920x1080@30：低延迟档 `欠载` 增量 673（67.5 次/分），默认档 33（3.3 次/分），**20.4 倍**，远超 T07247 的 1.5 倍门槛；低延迟继续回退。
- `rendered/received` 默认 99.94%、低延迟 99.88%，均 >95%；`钟领先发声` p50 151→22ms。
- 主观破音/卡顿仍无人耳/录音复核，本证据不能声称“无破音”。

## 文件

- `t07247-default-600s.receiver.log` / `.sender.log`：默认档（不广播，生产策略 false）。
- `t07247-lowlatency-600s.receiver.log` / `.sender.log`：低延迟档（广播 `low_latency=true`）。
- `t07247-*.samples.csv`：逐样本 `钟领先发声`、`缓冲`、`对耳`、`欠载`、状态。
- `analyze_t07247.py`：生成 CSV 与汇总指标；用法 `python analyze_t07247.py <receiver.log> [...]`。

## 脱敏

- 接收端日志只保留含 `AirMirror` 的行；删除 `AirMirrorDebugCode` 的一次性投屏码。
- 发送端握手对端改为 `对方=<已脱敏>`。
- 证据内不含机型、序列号、局域网地址、MAC；`key=` 仅保留 8 位设备哈希前缀。
