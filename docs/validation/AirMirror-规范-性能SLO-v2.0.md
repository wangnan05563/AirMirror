# AirMirror 性能 SLO 与验收口径 v2.0（T06116 / REQ-009）

| 项 | 内容 |
| --- | --- |
| 任务 | T06116 [PRD] 定义性能 SLO 指标 |
| 需求 | REQ-009：统一本地埋点；首帧 ≤3s；P95 延迟 ≤200ms（5GHz）；1080p60 丢帧 ≤1%；APK 增量 ≤2MB |
| 验收 | AC-09：A/B/C 级 30 分钟 soak 通过；首帧/延迟/内存指标达标；门禁通过 |
| 基线 | HEAD `1ed55fc`；release APK 5,338,905 B；已有 `体验指标验证方案` 与部分 JVM 门禁 |
| 产物性质 | SLO 口径、测量方法与门禁；不实现埋点代码，供 T06119/T06120/T06121 实施 |

## 01 结论先行

1. SLO 分两档：**5GHz/有线**按 REQ-009 原值；**2.4GHz**单独放宽，避免把物理层限制误判为产品退化。
2. 固定 6 个核心指标：首帧、重连、P95 延迟、1080p60 丢帧、内存、APK 增量；另加 2 个诊断指标：音画差、CPU。
3. 所有指标在**接收端**打点，时间基准用 `SystemClock.elapsedRealtimeNanos()`；发送端只记录请求与首帧到达，禁止跨设备用墙钟直接相减。
4. 每项指标都给出采样窗口、样本量、百分位算法和判定条件；不达标必须能定位到采集点与设备等级。
5. soak 固定 30 分钟，A/B/C 各级至少 1 台；每 5 分钟采一次 PSS/CPU/温度，结束后统计斜率与峰值。
6. APK 增量以 001 debug 包为基线的可比口径；当前 002 release 包 5.34MB，若以 001 6.60MB 比是下降，不能拿不同构建类型直接比较。

## 02 设备分级与网络档

| 档 | 代表设备/网络 | 角色 | 说明 |
| --- | --- | --- | --- |
| A | 旗舰手机 + 5GHz + 中高端电视 | 主验收 | 1080p60、4K30 条件验收 |
| B | 中端手机 + 5GHz + 主流电视 | 主验收 | 1080p30/60 动态档 |
| C | 低端手机/老电视 + 2.4GHz | 兜底验收 | 720p30 或 1080p30 低码率 |
| W | Windows PC 有线/Wi-Fi 5GHz | 扩展验收 | PC 发送端 1080p30 |

网络档判定不只看 SSID：以 `WifiManager` 的 frequency/链接速率 + 实测 RTT 为准；有线 PC 单独标记 `WIRED`。

## 03 指标定义

### 3.1 首帧时间（First Frame）

- **起点**：用户点击“开始投屏”/“连接”的 `ACTION_DOWN` 时刻。
- **终点**：接收端第一帧解码完成并提交到渲染面（`onFrameAvailable` 或首帧上屏回调）。
- **口径**：端到端，包含握手、鉴权、编码器启动、首帧传输、解码。
- **目标**：
  - A/B 5GHz：P50 ≤1.5s，P95 ≤3.0s。
  - C 2.4GHz：P50 ≤2.5s，P95 ≤5.0s（标注为放宽档，不计入 REQ-009 主目标）。
  - W 有线：P95 ≤3.0s。
- **样本**：每设备每网络档 ≥20 次冷启动投屏；去掉首次安装后的 1 次，避免 dex/缓存干扰。

### 3.2 重连时间（Reconnect）

- **起点**：接收端连续 3 个心跳未收到，判定断线。
- **终点**：重连后首帧重新上屏。
- **目标**：A/B ≤3s；C ≤6s；30 秒内未恢复判定失败并结束会话。
- **样本**：每设备 ≥10 次，断网方式包括拔网线/关 Wi-Fi/切换 AP。

### 3.3 P95 延迟（Glass-to-Glass）

- **定义**：发送端画面变化 → 接收端上屏的端到端延迟；用画面内时间码/闪烁标记法测，不用系统时钟差。
- **目标**：5GHz/有线 P95 ≤200ms；2.4GHz P95 ≤350ms（放宽档）。
- **采样**：1080p60 连续 5 分钟，每秒 ≥1 个标记，共 ≥300 个样本；P95 用最近秩法。
- **附加**：音画差 ≤80ms 为优，80–150ms 为可接受，>150ms 触发“正在重新对齐”；连续 3 次仍超 150ms 提示兼容模式。

#### 3.3.1 缓冲水位口径（T06826）

- **总缓冲不是目标水位**：`AudioOut.levelMs()` = 解码队列 + 已写进 AudioTrack 但未播出的样本。后者是 sink 固定缓冲，三轮实测总缓冲 p50 107 / 158 / 166ms，不可能落进 40–80ms；40ms/80ms 只是两条刹车线（低于 40 不再追帧、高于 80 不再垫静音），不得再表述为“目标区间”。
- **视频侧按帧口径**：`VideoHold` 的 p50 6 帧 / p90 8 帧。30fps 每帧 33.3ms → 200/267ms；60fps 每帧 16.7ms → 100/133ms。同一帧深在 30/60fps 相差约 100ms，这是 107ms（60fps）与 158/166ms（30fps）差异的主因，剩余差异来自 sink 缓冲与采样时刻。
- **门禁用法**：不再把“把水位压到 40–80ms”当作降延迟抓手；门禁只看音画差 ≤80ms（附加项）与总缓冲不得无界增长。缓冲水位只用于诊断欠载/加延迟风险。

#### 3.3.2 发声时钟可用性（T06915，2026-12-05）

- A 档真机实测：应用内真实 `AudioOut` 的 `AudioTrack.getTimestamp` **161/161 成功**，`钟领先发声` p50 45ms / p90 78ms / max 159ms；媒体音量置 0 时仍 60/60 成功，可排除静音假设。
- 此前「438/438 UNKNOWN = 设备取不到发声时间戳」来自不含 `clockLeadMs` 的 `811fa02` 构建代次（对耳口径提交 `91fc418` 未合入），属构建代次错配，**不是设备缺口**。AC-03 的「对耳」口径可继续使用。
- 默认 AudioTrack 的输出管线里有约 45ms（p50）尚未播出的样本；`PERFORMANCE_MODE_LOW_LATENCY` 可压到约 21ms。改档前需按 AC-03 在同一构建上复测，不能直接用旧代次数据下结论。

### 3.4 丢帧率（Dropped Frame）

- **定义**：接收端渲染丢帧数 / 发送端有效视频帧数；不含主动降档丢弃的帧。
- **目标**：A/B 1080p60 ≤1%；1080p30 ≤0.5%；C 720p30 ≤3%。
- **采样**：连续 10 分钟，每 10 秒窗口统计一次；整段加权平均。
- **判定**：同时看整段和 P95 窗口，避免平均达标但周期性卡顿。

### 3.5 内存（PSS）

- **定义**：接收端进程 PSS；Android `dumpsys meminfo`，PC 用 Working Set。
- **目标**：投屏 30 分钟后 PSS ≤投屏前 +80MB；无单调增长（最后 10 分钟斜率 ≤2MB/min）。
- **采样**：每 5 分钟一次，记录 Java heap/native/graphics。
- **告警**：单次增长 >40MB 或 OOM 前 5 分钟增长 >10MB/min 即失败。

### 3.6 APK 增量

- **定义**：同渠道、同签名、同构建类型的相邻版本 APK 体积差；首次以基线包为参照。
- **目标**：单版本增量 ≤2MB；release 包不得因新增资源突破 8MB 硬顶（当前 5.34MB）。
- **采集**：`Get-FileHash`、`aapt dump badging`、`apksigner verify`；记录未压缩/压缩后大小。
- **注意**：debug 与 release 不可直接比较；001 debug 6.60MB 与 002 release 5.34MB 的差值不是“优化 1.26MB”的发布结论。

### 3.7 CPU 与温度（诊断项，不阻断）

- 接收端 CPU 占用量：1080p60 ≤35%（A/B），≤50%（C）。
- 电池温度/机身温度：30 分钟 soak 后 ≤45°C；超过记录不作为单独失败项，但需在报告中说明降档。

## 04 埋点事件

统一本地 JSONL，不上传；字段：

```json
{
  "event": "cast_first_frame",
  "session_id": "uuid",
  "device_tier": "A|B|C|W",
  "network": "WIRED|5G|2.4G",
  "resolution": "1920x1080",
  "fps": 60,
  "t_request_ns": 123456789,
  "t_first_frame_ns": 123458589,
  "first_frame_ms": 1800,
  "p95_latency_ms": 182,
  "dropped_frames": 12,
  "total_frames": 18000,
  "pss_kb": 182400,
  "cpu_pct": 28.4,
  "av_diff_ms": 42,
  "cause": null
}
```

约束：

- `session_id` 随机 UUID，不含设备名/IP/投屏码。
- 时间用 `elapsedRealtimeNanos`，跨设备只比较同一会话内相对时间。
- 事件写入失败不影响投屏；本地最多保留 7 天/10MB，滚动删除。
- 诊断页只读展示最近 20 条；导出时脱敏。
- **证据脱敏 sidecar（T06913）**：正文设备标识只用 `<前缀>-sha256-<sha8>` 代号；原值只写入不入库的 `.mapping.json`（默认 `.scratch/pii/`，`*.mapping.json` 已被 gitignore），生成用 `python tools/check-device-pii.py . --emit-mapping <gitignore 内路径>`。操作口径见《证据脱敏 sidecar 规范（T06913）》§2～§4。
- **已推送历史脱敏（T06911，2026-12-05）**：`origin/main` 与 `t06129-tv-focus-fix` 的历史已重写，
  32 个真机标识值（序列号/机型/产品代号/MAC/局域网 IP/账号路径）统一替换为 §04 代号。
  重写后全部分支全量 blob 扫描 0 命中（代号边界判定），守卫自测 22/22、全仓扫描 0 命中。
  残余风险：GitHub 对旧提交按 SHA 的缓存与事件引用不会随 force-push 立即消失，彻底清除需 GitHub Support；
  执行时仓库为 0 star / 0 fork / 0 issue，无外部 Fork/PR 引用。
  重写前历史仅备份在本机 `D:\code\backups\AirMirror-pre-rewrite-20261205.bundle`，不随仓库分发。


## 05 测试矩阵

| 用例 | 档 | 网络 | 时长/样本 | 通过线 |
| --- | --- | --- | --- | --- |
| SLO-01 首帧 | A/B | 5G | 20 次 | P95 ≤3s |
| SLO-02 首帧 | C | 2.4G | 20 次 | P95 ≤5s（放宽） |
| SLO-03 首帧 | W | 有线 | 20 次 | P95 ≤3s |
| SLO-04 重连 | A/B | 5G | 10 次 | ≤3s |
| SLO-05 重连 | C | 2.4G | 10 次 | ≤6s |
| SLO-06 延迟 | A/B | 5G/有线 | 5 分钟 | P95 ≤200ms |
| SLO-07 延迟 | C | 2.4G | 5 分钟 | P95 ≤350ms |
| SLO-08 丢帧 | A/B | 5G | 10 分钟 1080p60 | ≤1% |
| SLO-09 丢帧 | C | 2.4G | 10 分钟 720p30 | ≤3% |
| SLO-10 内存 | A/B/C | 各自 | 30 分钟 | +80MB 内且无单调增长 |
| SLO-11 soak | A/B/C | 各自 | 30 分钟 | 无崩溃/无断流/指标达标 |
| SLO-12 APK | — | — | 每次 release | 增量 ≤2MB，硬顶 8MB |

## 06 门禁与报告

- **G1 合并门禁**：SLO 事件 schema 单测、字段脱敏测试、P95 算法测试、APK 体积守卫、
  **设备标识防回归守卫**（`tools/check-device-pii.py`，T06906）：证据/文档内命中真机序列号样式、机型串、
  `192.168/172.16-31` 局域网地址、网卡 MAC、Windows 账号路径即 rc=1；硬件标识类规则全仓生效。
  `scripts/release.ps1` 的「前置检查」先跑守卫自测（22 条断言）再跑全仓扫描，任一失败即中止发布。
  T06912 起另有两道自动入口：① `gradlew checkDevicePii`（app:preBuild 前置依赖，自测 + 全仓扫描，失败中断构建）；
  ② 仓库内 `.githooks/pre-commit`（只扫 `git diff --cached` 文本文件，命中即拒提交）。启用钩子由仓库维护者执行
  `git config core.hooksPath .githooks`，守卫不静默改用户 git 配置。门禁日志只打印 `file:line [KIND] 掩码`，
  不打印硬件标识真值；`PII-GUARD-FIXTURE` 标记只在 `tools/check-device-pii.py` 自身夹具生效，抄进正文按命中处理。
- **G2 发布门禁**：A/B 各 1 台 + C 1 台完成 SLO-01~11；缺一台则 release 标记“有条件通过”。
- **G3 记录**：每次 release 附 `docs/assets/slo-<version>/report.json` 与 soak 截图/日志，
  且这些文件必须先通过 G1 的设备标识守卫（§04 口径：设备只用档位代号 + SHA256 前缀，IP 迁 `192.0.2.x`）。
- **失败处置**：任一主指标不达标，先定位是网络档、设备档、编码档还是实现退化；不得用“平均达标”掩盖 P95 失败。
- **回滚线**：release 后首帧 P95 回退 >30%、丢帧 >2 倍或崩溃率 >0.5%，触发回滚/热修。

## 07 当前基线（2026-12-01 回写，**仅 A 档**实测）

> 本节数值是在 `ebff2c9`（已打 tag `main-preT06864`）上测得；接收端四项修复（`t06118`/`t06821`/`t06822`/`t06823`）
> 与取证工具链（`t06869`/`t06870`/`t06889`/`t06824`/`t06906`）此前只存活在 `.scratch/` 堆叠分支上，未进任何可发布分支。
> T06864 合并链把这 9 支按依赖顺序并到 main（仅本地，不推送），合并后**本节数值需按新 tip 复跑**才继续作为发布基线。

| 指标 | 当前值 | 状态 |
| --- | --- | --- |
| release APK | **2,353,862 B（2.24MiB）**，分支基线 `ebff2c9`，产物 `AirMirror-0.1.0-m0-universal-release-unsigned.apk`（未签名），SHA256 `0eb78d8b1cbd183e0ca4f8ed72a7061f8d04b530d0d08cb73015e849075f6aa5`，`aapt` 回读 versionCode 261126001 / versionName 0.1.0-m0 / minSdk 22 / targetSdk 35，`apksigner verify` 返回 rc=1（未签名，符合预期） | 硬顶 8MB **PASS**；同配置增量 **+161,916 B（+0.15MiB）≤2MB PASS**，口径见 §07.1 |
| release 单测 | **147 类 / 1050 用例 / 0 失败 / 0 错误 / 0 跳过**（`ebff2c9`，`:app:testReleaseUnitTest`，BUILD SUCCESSFUL 4m1s，JUnit XML 逐类聚合） | **PASS**；同提交 `:app:testDebugUnitTest` = 148 类 / 1053 例 / 0 失败，差异恰为 `io.github.wangnan05563.airmirror.ui.ThemeRenderEvidenceTest`（3 例，仅 debug 变体执行），非用例丢失 |
| 首帧 | A 档 5G 仅 2 个有效样本：`auth起=2175ms`（config+194ms）、`auth起=2279ms`（config+203ms） | **n=2/20**，P95 无统计意义，SLO-01 判「样本不足」（补齐属真机腿） |
| P95 延迟 | 30 分钟轮 p90 读数 min=107 / 中位=193 / max=320ms，>150ms 的行 719/921；15 分钟修复验证轮中位=13ms、max=14ms | **判定挂起**：上报口径自 4f827c0 起剔除主动扣帧等待，两数不可互换（见 T06823） |
| 1080p60 丢帧 | 等关键帧丢 0 / 晚到丢 0；30 分钟轮 Δ=27,600 帧、15 分钟轮 Δ=27,750 帧 → **0.00%** | 丢帧率本身 PASS，**但 SLO-08 的 1080p60 前提未成立**：30 分钟轮进流 15.12 帧/s、15 分钟轮 30.03 帧/s。**归因更正（T06870 六腿真机实测）**：把稳态档压到 720p30 的是接收端能力门限随 Wi-Fi 频段重配（2.4GHz `ceiling 720p30 gates=720p30 lock=auto`，断 Wi-Fi 后同一 APK 变 `ceiling 1080p60 gates=1080p60`），**不是发送端采集能力**——`--capture auto` 在 `1920x1080@60 12000k` 档 600s 全程稳持（`frames=37561 fps=58.0 req=60 backend=ffmpeg gen=<N> encode=n/a`，末段稳值 60.0，零降档行；FFmpeg 子进程不暴露逐帧编码耗时，`encode=n/a` 即「未测」，不再以 `0ms` 冒充）。旧记录「发送端夹到 `1280x720@30→15`、`854x480@15/30`」是只读一行 `[status]`、缺请求档对照造成的误判，缺陷已随 T06870 修复 |
| 30 分钟 soak | `FATAL EXCEPTION` 0、`Fatal signal` 0、`ANR in` 0、`tombstone` 0、`has died` 0、接收端 `Start proc` 0 次（整轮未重启进程）；统计连续 921 行、断点 0 | **PASS（仅 A 档）**；B/C 档无物理设备，G2 不成立 |
| 内存 | PSS 141.3 → 146.4 MiB（末样 149,958 kB，**+5.1MB**）；电池温度 34.3 → 35.0 °C；CPU 见 §03.7 诊断项 | **PASS（仅 A 档）**：≤+80MB 且无单调增长 |

> **`[stats]` 编码口径（T06909）**：`backend=ffmpeg` 时 `encode=n/a`，表示 FFmpeg 子进程未暴露逐帧编码耗时，不能判「编码慢」；`backend=jcodec` 时 `encode=<ms>` 是 JCodec 实测均值。`gen=` 是接收端下发的画质上限代次，回退/降档现场必须连同 `backend=`、`gen=` 一起复算，单看 `encode=` 会把两条路径混为一谈。

### 07.1 体积口径（SLO-12 增量为何暂不判）

11-22 记录的 5,338,905 B 出自 `1ed55fc`，该提交 `app/build.gradle.kts:124` 为 `isMinifyEnabled = false`；
T06123 起 release 打开 R8（`app/build.gradle.kts:125` `isMinifyEnabled = true`）。两者按本规范 §3.6「不同构建类型不可直接比较」即不可比。实测：

- `1ed55fc` 原样重建 → **5,254,787 B**，与记录值差 −84,118 B（−1.58%），证明旧基线可信、构建可复现；
- `1ed55fc` 仅叠加 minify（同 §3.6 的 R8 配置，未提交、测量专用工作树）→ **2,191,946 B（2.09MiB）**；
- 当前 `ebff2c9` + R8 → **2,353,862 B**，同配置代码增量 **+161,916 B（+0.15MiB）** → SLO-12 增量项判 **PASS**（≤2MB）。

首个「相邻版本」体积基准要等正式签名包发布后才建立（签名密钥归属属 T04593，需用户授权）。

叠加测量口径（可复现）：测量专用工作树 `.scratch/t06824-min`（detached `1ed55fc`，**改动不提交**），
把 release 块改成与 main 同形的 `isMinifyEnabled = true` + `isShrinkResources = false` +
`proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))` → 2,191,946 B（SHA256 `806e8b60a43992f3da6a8eae34018eaa64eec0395871f8fdad64c8bc945c993a`）。
该处**未**带 `app/proguard-rules.pro`——此文件在 `1ed55fc` 尚不存在，由 T06123 随 R8 一起引入，内容只有
`-keepattributes SourceFile,LineNumberTable` 与 `-renamesourcefileattribute SourceFile`（保崩溃栈可读性，不额外 keep 整包）。
因此这两条 keep 会让当前包略增，**+161,916 B 是同配置增量的上界**，判 PASS 不受影响。


## 08 评审记录

| 角色 | 结论 | 日期 |
| --- | --- | --- |
| 产品 | 5GHz 沿用 REQ-009；2.4GHz 单列放宽档，通过 | 2026-11-22 |
| Android | 接收端打点、相对时钟、脱敏字段可实施，通过 | 2026-11-22 |
| QA | 12 条用例、30 分钟 soak、P95 最近秩法可执行，通过 | 2026-11-22 |
| 发布 | APK 8MB 硬顶与 2MB 增量口径写入 release checklist | 2026-11-22 |
