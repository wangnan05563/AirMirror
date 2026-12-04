# T05761 Windows PC 发送端同网 mDNS 与真机 1080p30 复测（2026-12-04）

## 环境

- Windows 10 本地 PC（`DESKTOP-V6HM8L7`），WLAN `IP-sha256-5ea29022/24`，连接手机热点 `Galaxy S21 Ultra 5`。
- Android 真机 A2-sha256-86941738 / Android 15 / API 35，接收端 `IP-sha256-84d00a98:41523`。
- PC 发送端构建：`D:\code\otherProjects\AirMirror\release\build\pc-client\libs\pc-client.jar`，FFmpeg `D:\code\Data_ffmpeg\bin\ffmpeg.exe`。

## 修复

文件：`pc-client/src/main/kotlin/io/github/wangnan05563/airmirror/pc/MdnsDiscovery.kt`

1. `sendQuery()` 原先把同一查询依次发到所有 multicast 网卡；Windows 上 30+ 个虚拟/VPN 网卡会把首包拖到 8–14s。改为只选一个真实 IPv4 口，优先 WLAN/以太网，排除 virtual/vbox/vmware/hyper/tailscale/docker/bluetooth，找不到才回退默认路由。
2. `MdnsDevices.from()` 原先取第一条 A/AAAA 记录；真机同时发 IPv6 link-local 时会把 `fe80::…` 当主机地址，PC 实际连不上。改为优先非冒号 IPv4 A 记录。

提交：`670807e78f0d41511b110c5927be80ee7c755992`

## 验证

### mDNS 发现（`--discover --seconds 5`，连续 5 轮）

| 轮次 | 发现耗时 | 主机地址 |
| --- | --- | --- |
| 1（冷启动首轮） | 4018ms | `IP-sha256-84d00a98:41523` |
| 2 | 2016ms | 同上 |
| 3 | 2372ms | 同上 |
| 4 | 2512ms | 同上 |
| 5 | 2350ms | 同上 |

- 5/5 发现同一真机，指纹 `am-6cdfeb93eb484679`。
- 预热后 4/5 轮 ≤3s；冷启动首轮 4.0s，AC-04「≤3s」仍有冷启动边角未达标。
- 原始日志：`t05761-mdns-5runs.txt`。

### 真机 1080p30 直连

- 发送端日志：`req=1920x1080@30`，FFmpeg 路径，`eff=1920x1080@30`，`fps=26.1–35.2`，15s 共 435 帧。
- 接收端日志（真机，同一会话）：
  `received=420 decoded=420 rendered=419 等关键帧丢 0 晚到丢 0 n=419 p50=2ms p90=5ms p99=13ms avg=2ms max=15ms`。
- 原始日志：`t05761-phone-1080p30-sender.out`、`t05761-phone-1080p30-logcat.txt`。
- 该腿为短时直连验证，不是 30 分钟长稳；后续追加 1080p 发送时因本地同时跑 C22 4h soak 与 Gradle 构建，发送端降档到 854x480@15 并回退 JCodec，未用于验收。

## 未闭环

- glass-to-glass 120–200ms 未用高速相机测量；当前 p99 11ms 是接收端管线口径，不能替代 glass-to-glass。
- 物理 Android TV/盒子未接入；本轮接收端为真机。
