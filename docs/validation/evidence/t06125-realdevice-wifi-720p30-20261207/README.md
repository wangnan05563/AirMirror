# T06125 / T06825 真机无线 720p30 30 分钟 soak（2026-12-07）

## 结论

- **A 档真机、无线 ADB、2.4GHz Wi-Fi 的 30 分 37 秒连续投屏已完成**：接收端 `received=60930 / decoded=60923 / rendered=60922`，等关键帧丢 0、晚到丢 0，无崩溃、无解码器重置、无内存单调增长。
- **AC-03 未通过**：30 分钟 `av-drift` 共 902 个采样，`|drift|≤80ms` 仅 691 个（**76.61%**），均值 **+25.41ms**，p50 +31ms、p90 +116ms、p99 +200ms，最小 −680ms、最大 +735ms；`欠载` 从 22 增至 258（+236，约 7.7 次/分），`HARD_ALIGN` 12 次、`MICRO_ADJUST` 199 次。**不能把本轮计为 AC-03 通过。**
- **用户可见延迟同样未达标**：管线口径 p90 仅 9ms，但含扣帧口径 p50 158ms、p90 231ms、max 2292ms；按仓库 `latency-windows.js` 的 150ms 目标，**72.4% 的窗口超 150ms**，被扣帧占渲染帧中位 100%。
- **1080p60 无法在本链路取证**：手机实际连在 **2462MHz（2.4GHz）**，RSSI −64dBm、Link speed 137Mbps；接收端网络门把上限压到 `720p30/5000kbps`，发送端请求的 `1920x1080@30/12000kbps` 被夹住。B/C 级物理设备仍缺，AC-09 三级口径不完整。
- **固定 −22ms 偏置未复现为常量**：本轮 30 分钟均值为 **+25.4ms**、p50 +31ms，分布跨正负两侧；把 45ms 或 262ms 任一单点写成全局补偿常量仍不安全。当前主要矛盾是 `MICRO_ADJUST/HARD_ALIGN` 尾部和音频欠载，不是单一恒定滞后。

## 测试条件

| 项 | 值 |
| --- | --- |
| 时间 | 2026-12-07 22:40:59 — 23:11:36（Asia/Shanghai），30m37s |
| 接收端 | A 档物理 Android 真机，Android 15，原生 1080x2400；无线 ADB |
| 网络 | Wi-Fi 2.4GHz，2462MHz，RSSI −64dBm，Link speed 137Mbps |
| 发送端 | Windows PC，JDK 17，FFmpeg `ddagrab` + `h264_qsv` |
| 请求档 / 生效档 | 1920x1080@30 / 12000kbps → **1280x720@30 / 5000kbps**（接收端上限，上限代次 1） |
| 音频源 | 48kHz 双声道 1kHz 正弦，低音量，35 分钟单文件连续播放（非循环拼接） |
| 证据采集 | 接收端 `adb logcat -v time` 连续落盘；每 30s 采 `dumpsys meminfo` 与 `/proc/<pid>/status` |

## 稳定性

| 指标 | 结果 |
| --- | --- |
| 接收帧 / 解码 / 渲染 | 60930 / 60923 / 60922 |
| 渲染/接收 | 99.99% |
| 等关键帧丢 / 晚到丢 | 0 / 0 |
| 崩溃 / ANR | 0 / 0 |
| 音频帧 / 已播 | 95015 / 94949 |
| `audio stream silent` / `decoder busy` / `audio queue full` | 0 / 0 / 0 |
| PSS | 84.7–104.6MB；首采 104.6MB，末采 84.7MB；无单调增长 |
| VmRSS | 151–175MB；末采 152MB；`dumpsys meminfo` 的 TOTAL RSS 汇总为 182MB（口径不同） |
| 热状态 / 电量 / 温度 | Thermal Status 0；43%；34.6°C（充电中） |

接收端媒体时钟：首行 `画面PTS=194251ms`，末行 `画面PTS=2032217ms`，推进 1837.966s；墙钟 30m37s，偏差约 −0.05%，媒体时间连续。

## AC-03（30 分钟）

| 指标 | 值 |
| --- | --- |
| 采样数 n | 902 |
| `|drift|≤80ms` | 691（**76.61%**） |
| 均值 | **+25.41ms** |
| p50 / p90 / p99 | +31 / +116 / +200ms |
| 最小 / 最大 | −680 / +735ms |
| `NONE/SYNCED` | 691 |
| `MICRO_ADJUST` | 199 |
| `HARD_ALIGN` | 12 |
| `欠载` 增量 | +236（22 → 258，约 7.7 次/分） |

两个 60 秒短窗分别为 94.12%（n=34，mean +9.59ms）和 90.91%（n=33，mean +40.0ms）；但 30 分钟聚合降到 76.61%，说明短窗不能代表长稳。T06825 的 60 秒验收不能只看单窗最好值。

## 延迟双口径

`node scripts/latency-windows.js <logcat> 150`：

- 管线口径（阶梯判决）：窗口 1840，p50 4ms、p90 9ms、max 31ms；超 150ms **0 窗**。
- 含扣帧口径（用户可见）：窗口 1840，p50 196ms、p90 258ms、max 2202ms；超 150ms **1333 窗（72.4%）**。
- 扣帧等待本身：p50 192ms、p90 256ms、max 2171ms；被扣帧占渲染帧中位 **100%**。

结论：管线本身很快，用户可见延迟被 `VideoHold` 的扣帧等待主导；AC-02/AC-09 对外引用必须用含扣帧口径，不能用管线 p90 代替。

## 对任务的直接影响

- **T06125**：完成了 A 档真机 720p30 的 30 分钟稳定性取证，但 AC-03 与用户可见延迟均未达标；B/C 级设备与 1080p60 仍缺，保持 `todo`，不能标 `verified`。
- **T06825**：30fps/720p30 链路已证明固定 −22ms 偏置不再是稳定常量；但 60fps 层无法在本 2.4GHz 链路复测，且 30 分钟尾部仍不达标，保持 `todo`。
- **T06910**：1080p60 复跑被 2.4GHz 网络门阻断，保持 `todo`；需 5GHz 或 USB 链路 + 真 TV/高能力接收端。
- **T06914**：本轮 720p30 的 30 分钟连续会话可作为 `fixed` 腿的补充观察，但码率为 5000kbps（非 8000kbps），且 base 腿与 T06869 `bound/check` 解析入口仍缺，不能据此关闭。

## 证据文件

| 文件 | 说明 |
| --- | --- |
| `receiver-logcat.txt` | 仅保留 `AirMirrorReceiver/AirMirrorAudio/AirMirrorDebug*` 与崩溃关键字的脱敏日志（1.47MB） |
| `sender-log.txt` | PC 发送端完整日志，已把手机 IP 替换为 `<phone-ip>`、机型替换为 `<device>` |
| `memory.csv` | 每 30s 的 PSS/RSS 采样 |
| `ac03-30min.csv` | 逐条 `av-drift`、`钟领先发声`、`对耳`、`欠载`、状态 |
| `latency-windows.txt` | `scripts/latency-windows.js` 原始输出 |

> 发送端日志落盘名曾为 `sender.log`；因仓库 `.gitignore` 忽略 `*.log`，提交版改名为 `sender-log.txt`，内容一致。

## 复核命令

```powershell
node scripts/latency-windows.js docs/validation/evidence/t06125-realdevice-wifi-720p30-20261207/receiver-logcat.txt 150
```

```powershell
# AC-03 汇总（PowerShell）
$v = Import-Csv docs/validation/evidence/t06125-realdevice-wifi-720p30-20261207/ac03-30min.csv
$d = $v | ForEach-Object { [int]$_.av_drift_ms }
"n=$($d.Count) hit=$(($d | Where-Object { [Math]::Abs($_) -le 80 }).Count) mean=$([Math]::Round(($d | Measure-Object -Average).Average,2))"
```

> 脱敏说明：证据与本文不写设备序列号、机型、IP、MAC、SSID；仅保留测试所需的 Android 版本、分辨率、频段与链路指标。
