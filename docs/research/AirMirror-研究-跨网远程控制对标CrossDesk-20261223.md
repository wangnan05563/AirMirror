# AirMirror 研究：跨网远程控制对标 CrossDesk（T09232）

| 项 | 内容 |
| --- | --- |
| 文档编号 | T09232 |
| 日期 | 2026-12-23 |
| 项目 | AirMirror 三期（`afe29f1b-d4a9-4eb5-9b4e-e1d3136df58a`） |
| 分析对象 | CrossDesk（桌面端 + MiniRTC + CrossDesk Server） |
| 对标对象 | AirMirror 三期（Android 端 + `pc-client` + `protocol-core`） |
| 证据基线 | CrossDesk `dev@ee44f3f`；MiniRTC `dev@4cf8799`；CrossDesk Server `HEAD@eb23af9`；CrossDesk Web Client `HEAD@8774458`；AirMirror `main@a4ac04e` |
| 证据口径 | 仅采用 CrossDesk / MiniRTC 官方仓库文档与 AirMirror 仓库代码、PRD、安全规范、本地压测报告；未做真机跨网实测，凡属工程推断均单独标注 |
| 文档性质 | 技术调研与差距分析，不修改生产代码 |

---

## 0. 核心结论

1. **CrossDesk 的跨网远程控制是「混合模式」：P2P 优先 + TURN 中继回退**，既不是纯 P2P，也不是纯中继。ID 连接以 WSS 信令交换 SDP/ICE，media/data 走 ICE 选择的 UDP 直连（DTLS/SRTP）或 TURN 中继（UDP/TCP/TLS）；其 IP 直连模式是 HostOnly 直连，不含公网 NAT 穿透和中继，不属于跨网方案。
2. **CrossDesk 的跨网能力核心不在单一 NAT 穿透算法，而在完整的传输与运营闭环**：设备 ID/在线状态 + Ed25519 登录挑战 + 临时密码/可信设备 + 服务端按连接下发带有效期的 ICE 配置与临时 TURN 凭据 + ICE/STUN/Trickle ICE/UPnP/双栈/多候选连通性检查 + 自动中继回退/强制中继 + 中继转直连升级与路径缓存 + DTLS/SRTP + FEC/NACK/带宽估计/拥塞控制。
3. **AirMirror 并非完全没有跨网代码，但能力与范围明显更窄**：Android 端已有 10 个 `crossnet` 源文件（13 个单测），实现「HTTP 短轮询信令 + STUN 获取单条 SRFLX + 本机 HOST/SRFLX 候选 + 自研 UDP 打洞 + 自研可靠 UDP 隧道 + 复用 AMRC 私有协议端到端加密」。但该能力**默认关闭**（必须手工填写跨网信令服务 URL），**仅支持 IPv4/UDP**，按 Q-4 裁定**刻意不做中继**，且**只接入 Android 发送端与 Android 接收端**。
4. **AirMirror 三期远程控制 PRD 明确把「远程控制」限定在同一局域网内**（§1.3），A2P/P2A 仍复用 AMRC TCP（§4.2），`pc-client` 与 `protocol-core` 没有任何 `crossnet` 引用（`git grep -i crossnet -- pc-client protocol-core` 为 0 命中）。因此：**Android→Android 投屏存在跨网兜底实现；但涉及 PC 的三期远程控制（A2P/P2A）不存在跨网端到端路径**。
5. **相对 CrossDesk 的关键缺口集中在三条主线**：① 无中继（TURN）与 UDP 受限网络回退；② 无 ICE 级多候选/双栈/升级/缓存与 PC 端传输接入；③ 弱网 QoS 与信令生产化不足。要真正对标 CrossDesk 跨网能力，必须反转 Q-4「不自建中继」裁定并投入中继基础设施与带宽成本，这不是纯代码优化可替代。
6. **安全方面 AirMirror 有相对优势，也有部署短板**：AMRC 链路默认端到端加密（ECDH P-256 → HKDF-SHA256 → AES-256-GCM），中继不存在时也没有中继运营方可见风险；但信令 URL 接受 `http://`、参考信令服务默认 `STRICT_TOKEN=False` 兼容旧端、无设备级身份目录，生产化前需补齐。
7. **数据缺口**：AirMirror 仓库中没有可核验的真机跨网连接成功率/端到端时延数据；现有验证只有 13 个单测、参考信令服务集成测试和本机回环信令压测（32 并发 2499 req/s、P99 30.6 ms、0 错误，不能代表跨网链路）。报告中的成功率/时延判断均基于代码常量与架构推断，需补真实 NAT 矩阵实测。

---

## 1. CrossDesk 跨网远程控制技术解析

### 1.1 两种连接模式：跨网能力只属于 ID 连接

| 维度 | ID 连接（跨网主路径） | IP 直连（局域/可达网络） |
| --- | --- | --- |
| 适用网络 | 双方均能访问信令服务，经 NAT 的跨网场景 | 双方 IPv4/IPv6 地址相互可达（同 LAN、VPN、端口映射、公网 IPv6 等）；**不自动穿透公网路由器** |
| 信令通道 | 被控端常驻 Peer 与控制端会话 Peer 均以 WSS 登录信令服务；信令维护设备在线状态并转发 Join、SDP、ICE 候选 | 控制端直接连被控端 WSS（默认端口 52888，`/crossdesk/lan/v2` 子协议），无需信令服务器 |
| 寻址方式 | 9 位设备 ID + 密码（`目标ID@密码`）；由信令服务维护在线状态 | 手动输入 IP/域名 + 端口（默认 52888） |
| 候选与中继 | ICE：host / STUN 反射 / TURN 中继；**P2P 优先，失败自动回退 TURN** | HostOnly ICE：仅双方 IPv4/IPv6 host 候选，UDP/DTLS/SRTP；**无 TURN 回退、不依赖外网** |
| 媒体/数据路径 | 直连 UDP（DTLS/SRTP）或 TURN（UDP/TCP/TLS） | 直连 UDP（DTLS/SRTP），要求双方 TCP 协商端口与 UDP 路径可达 |
| 加密 | WSS 系统 TLS；原生会话由 MiniRTC 做 DTLS + SRTP（存在旧端兼容分支，见 §1.4） | TLS 内提交密码本地校验；视频/音频/数据强制 SRTP，并核对 SDP 证书指纹 |
| 跨网适用性 | **是** | **否**（官方明确「回环远控和公网 NAT 穿透不在直连模式能力范围内」） |

来源：[CrossDesk 连接架构](https://github.com/kunkundi/crossdesk/blob/dev/docs/connection-architecture.md)、[CrossDesk 连接说明](https://github.com/kunkundi/crossdesk/blob/dev/docs/CONNECTIONS.md)、[CrossDesk 用户指南](https://github.com/kunkundi/crossdesk/blob/dev/docs/USER_GUIDE.md)。

总体数据流（ID 连接）：

```text
控制端 ──WSS(TLS)──▶ 信令服务 ◀──WSS(TLS)── 被控端
   │                   │（设备在线状态、Join、SDP/ICE 候选转发）
   │                   │（每连接下发带有效期的 ICE 列表 + 临时 TURN 凭据）
   └──── ICE 选路：UDP 直连（DTLS/SRTP）或 TURN UDP/TCP/TLS 中继（DTLS/SRTP）────┘
```

### 1.2 设备发现与身份寻址

- **ID 模式（跨网）**：
  - 设备首次登录且无身份时，由信令服务分配 9 位设备 ID、密码并绑定设备公钥；后续常驻 Peer 以 WSS 保持在线。
  - 登录使用 Ed25519 挑战签名：服务端下发 32 字节随机挑战，有效期 10 秒，签名内容绑定协议域 `crossdesk.device-login.v1`、设备 ID、公钥与挑战；设备私钥保存在 `identity.json`（macOS/Linux 0600，Windows 当前用户 ACL），登录签名与后续可信设备认证复用同一密钥、以不同协议域区分用途。
  - 控制端建立独立会话 Peer，以 `C-<本机ID>` 身份登录；Join 携带 `transmission_id = 目标ID@密码` 与 `request_id`，由服务端校验目标凭据并返回成功/凭据错误/限流/繁忙。
  - 服务端按已验证控制端 B 与「B → A」组合分别累计失败（20 次 / 5 次），冷却窗口 900 秒；未验证的旧客户端、Web/CLI 临时身份按来源 IP 限流，不能通过自称 `C-B` 获得 B 的预算。
  - 支持临时密码/邀请；可选可信设备认证：被控端生成 32 字节随机挑战，控制端用 `crossdesk.device-trust.v1` 签署挑战、公钥、设备 ID 与名称，被控端校验签名且公钥在本地可信名单内才授权。**默认关闭，单向**（控制端加入被控端名单）。
- **IP 模式**：不依赖信令注册，手工输入 IP/域名与端口；官方文档未描述 mDNS/组播自动发现机制。控制端保存域名时绑定目标 TLS 公钥指纹，首次连接需用户核对目标。
- **Web 客户端**：通过独立 WebRTC/`DataChannelConnection` 适配接入，不等同于原生 `MiniRtcConnection` 的协商与加密路径。

来源：[CrossDesk 连接架构 §4](https://github.com/kunkundi/crossdesk/blob/dev/docs/connection-architecture.md)、[CrossDesk 用户指南](https://github.com/kunkundi/crossdesk/blob/dev/docs/USER_GUIDE.md)。

### 1.3 穿透、NAT 映射处理与回退策略

#### 1.3.1 候选与 ICE 能力

MiniRTC 集成 libnice 实现 ICE，官方文档记录的能力包括：

- WSS 信令、ICE/STUN、TURN UDP/TCP/TLS；
- Trickle ICE：发起端把 Offer 交给信令层后即开始收集本地/STUN 候选；处理有效 Answer 后按序发出候选并启动 TURN；`MINIRTC_ICE_EARLY_GATHER=0` 可关闭提前收集；
- 桌面端 libnice 构建启用 UPnP（非强制中继模式尝试网关映射）；iOS/Android/鸿蒙构建禁用 UPnP；
- 双栈环境优先收集一个 IPv4 与一个 IPv6 候选，并可在后续检查中优先覆盖另一地址族；
- 默认忽略虚拟网卡（Docker、TUN/TAP、WireGuard、Tailscale、ZeroTier 及 `198.18.0.0/15`），需要走 VPN/虚拟网卡时须以 `MINIRTC_INCLUDE_VIRTUAL_ICE_INTERFACES=true` 重新编译；
- 支持经系统代理或手动 HTTP/SOCKS5 代理访问信令与中继（启用「远控数据也使用代理」时，中继改走 TURN/TCP 或 TURN/TLS）。

来源：[MiniRTC 集成文档](https://github.com/kunkundi/minirtc/blob/dev/docs/INTEGRATION.md)、[CrossDesk 用户指南](https://github.com/kunkundi/crossdesk/blob/dev/docs/USER_GUIDE.md)。

#### 1.3.2 TURN 模式与动态凭据

| `turn_mode` | 行为 | CrossDesk 客户端表现 |
| --- | --- | --- |
| `MiniRtcTurnDisabled` | 仅直连 / STUN 候选 | 可配置关闭中继 |
| `MiniRtcTurnAutoUdpTcp` | 直连候选 + TURN UDP/TCP 回退 | **默认**：「强制中继连接」关闭 = 自动选路，允许 P2P 与 TURN 回退 |
| `MiniRtcTurnForceUdp` / `ForceTcp` / `ForceUdpTcp` | 仅中继（UDP / TCP / 优先 UDP） | 「强制中继连接」开启 = 仅中继；具体协议仍以服务端下发为准 |

- 当前客户端上报 `ice_config_version: 1`，服务端**为每次连接下发带有效期的完整 ICE 列表**，替代本地静态 STUN/TURN 地址；额外或备用节点配置在服务端的 `CROSSDESK_ICE_SERVERS`。
- 登录与协商消息携带**临时 TURN 凭据**（`host`、`port`、`username`、`password`、`expires_at`），由 MiniRTC 校验并更新后续连接配置；`COTURN_AUTH_SECRET` 只存在服务端，不写入客户端。
- 协商该能力后，MiniRTC 拒绝缺失、格式错误或过期的会话配置；兼容旧服务端时也可接收未过期的旧 `turn` 凭据；两者都没有时连接建立失败。
- 强制中继模式要求服务端 ICE 列表中存在匹配的 TURN 节点；`MiniRtcTurnAutoUdpTcp` 本身不部署中继，服务端必须正确运行 Coturn。

来源：[MiniRTC 集成文档「TURN、UPnP 与虚拟网卡」](https://github.com/kunkundi/minirtc/blob/dev/docs/INTEGRATION.md)、[CrossDesk 自托管指南](https://github.com/kunkundi/crossdesk/blob/dev/docs/SELF_HOSTING.md)。

#### 1.3.3 不同 NAT 类型映射的处理方式

- 官方文档**没有公开宣称一套独立的 NAT 类型分类/探测算法**（如按 Full Cone / Restricted / Port Restricted / Symmetric 分类查表）。其工程处理方式是：
  1. 同时收集 host、STUN 反射、TURN 中继候选，并对候选对执行 ICE 连通性检查；
  2. 用 Trickle ICE 尽早开始检查；桌面端可借 UPnP 申请网关映射；
  3. 通过 IPv4/IPv6 双栈覆盖仅 IPv6 或双栈网络；
  4. 直连候选对无法打通（典型为对称 NAT、UDP 被防火墙阻断等）时，回退到 TURN 中继；强制中继模式可直接跳过直连。
- 对应到 NAT 类型：对 Full Cone / Restricted / Port Restricted 类 NAT，直连候选对是否可用由 ICE 检查结果决定；对 Symmetric NAT 或 UDP 受限网络，常见结果是直连失败并由 TURN UDP/TCP/TLS 兜底。**这一归类属于依据 ICE/TURN 机制作出的工程解释，不是官方按 NAT 类型给出的分类表。**
- 官方同时声明：直连优先不保证一定成功；默认自动模式已允许 TURN 中继回退，排查时可开启「强制中继连接」验证中继链路。

#### 1.3.4 回退顺序、中继转直连与路径缓存

会自动模式下，MiniRTC 的降级与优化策略按官方文档整理如下：

| 阶段/机制 | 行为 |
| --- | --- |
| Trickle ICE | Offer 交给信令后即开始收集本地/STUN 候选；有效 Answer 后发候选并启动 TURN |
| 快速路径延迟 TURN | 同一网络和设备对 5 分钟内有通过 DTLS 验证的内存记录，且上次从收集到直连就绪 ≤1 秒时，备用 TURN/UDP 最多**推迟 150 ms**；各地址族首个 UDP 节点与 TCP/TLS 不推迟；仅当本次 UDP 直连已就绪并通过 DTLS 验证才省去备用分配 |
| 首选中继后尝试直连 | 双方支持时，首次选中中继后 **30 秒内**仍尝试直连；任一通过检查与提名的 UDP 直连候选对可升级；强制中继不执行升级 |
| 延后复查 | 协商 `a=x-minirtc-late-check:1` 并完成 DTLS 验证后，首次选中中继后 **60～65 秒**复查已有直连 UDP 候选对；仅当本端曾收到有效直连响应时，才在 **180～185 秒**再次复查；每端每轮最多 2 对，6 秒内最多 12 次主动检查（含重传/提名），复用原 socket，不额外信令往返 |
| 路径缓存 | 按信令服务、本机与对端 ID 隔离成功路径；仅 DTLS 验证通过且 UDP 直连就绪后记录；进程内最多 128 组，30 秒内优先检查当前候选，5 分钟内优先复用本地端口，30 分钟后或本机地址列表变化失效；正常关闭时写最多 128 条到 `ice-paths-v1`（7 天内尝试绑定原本地端口一次，30 天内可依历史耗时/成功率排序候选），文件不写明文设备 ID、IP、对端端口或凭据；移动端直连稳定 2 秒后异步保存 |
| 起始带宽 | MiniRTC API 的 `direct_start_bitrate_bps` / `relay_start_bitrate_bps` 默认 2,500,000 / 1,500,000 bps（字段为 0 或越界时回退到该默认值），合法范围 300,000–20,000,000 bps；CrossDesk 客户端文档说明其本机 `config.ini` 默认从 300 kbps 起步，具体以客户端配置为准 |

来源：[MiniRTC 集成文档](https://github.com/kunkundi/minirtc/blob/dev/docs/INTEGRATION.md)、[CrossDesk 用户指南「进阶：手动调整连接起始带宽」](https://github.com/kunkundi/crossdesk/blob/dev/docs/USER_GUIDE.md)。

### 1.4 会话密钥交换与流量加密

| 层面 | ID 连接（原生 `MiniRtcConnection`） | IP 直连 |
| --- | --- | --- |
| 信令通道保护 | WSS，系统 TLS 信任链校验；自签服务需客户端信任根证书 | 控制端直连被控端 WSS/TLS；校验证书有效期、自签名、证书用途；保存域名密码时绑定目标 TLS 公钥指纹 |
| 设备身份 | Ed25519 登录挑战签名（32 字节随机挑战、10 秒有效、一次性成功证明） | 被控端 LAN 内部身份证书；控制端保存域名时做公钥指纹校验 |
| 目标授权 | 服务端校验 `目标ID@密码`；可选可信设备 Ed25519 挑战签名（默认关闭、单向，挑战 10 秒） | 6 位 ASCII 字母数字密码在 TLS 内由被控端本地验证；Argon2id 参数 `m=19456 KiB, t=2, p=1`；不使用 SPAKE2+ 或额外密码证明交换；限流按来源 IP 20 次失败、目标 5 次失败、900 秒窗口（内存态，不持久化） |
| 会话密钥交换 | MiniRTC 在 ICE 传输上执行 DTLS 握手；核对 SDP 中协商的 DTLS 证书指纹；DTLS 完成密钥交换后导出 SRTP 密钥 | 同样由 MiniRTC 执行 DTLS + SDP 证书指纹校验；视频、音频及数据 SRTP 能力全部协商成功、密钥导出与加密会话安装后才发送 `secure_ready` |
| 流量加密 | 原生 ID 会话 `NegotiateSrtp()` 保留旧端兼容分支（见下表） | 强制视频/音频/数据全 SRTP；未完成 SRTP 不放行业务回调 |
| 浏览器 Web 客户端 | 走 WebRTC / `DataChannelConnection` 适配路径，**不能按原生表的加密结论推断** | 同左 |

原生 ID 会话的加密兼容边界（官方原文表格归纳）：

| 对端 SDP 能力 | 原生 ID 会话处理 |
| --- | --- |
| 有 DTLS 指纹，且声明音频/数据 SRTP 能力 | 协商视频、音频及数据 SRTP，DTLS 密钥交换后加密传输 |
| 有 DTLS 指纹，但未声明音频/数据 SRTP 能力 | 旧端兼容：视频使用 SRTP，**音频和数据为明文** |
| 没有 DTLS 指纹 | **关闭该传输的 SRTP**，允许进入兼容路径，不拒绝连接 |

官方明确提示：**不能把「已连接服务器」等同于「已加密」；ID 连接可能存在未加密或仅部分加密的兼容会话**。IP 直连则强制全部 SRTP。

补充边界：
- 可信设备挑战「不包含 DTLS 连接绑定」，随机挑战可防历史证明重放，但官方说明其不防护攻击者在两条连接之间实时转发挑战和签名的情形。
- MiniRTC 支持 SRTP、RTP/RTCP、NACK/RETX、前向纠错 FEC、带宽估计与拥塞控制；视频/音频与数据通道分离，可靠/非可靠数据流由 MiniRTC 提供，键鼠、剪贴板、文件任务等应用层语义由 CrossDesk 应用实现。

来源：[CrossDesk 连接架构 §4](https://github.com/kunkundi/crossdesk/blob/dev/docs/connection-architecture.md)、[MiniRTC 集成文档](https://github.com/kunkundi/minirtc/blob/dev/docs/INTEGRATION.md)、[MiniRTC README](https://github.com/kunkundi/minirtc/blob/dev/README_ZH.md)。

### 1.5 弱网与传输 QoS

- **媒体传输**：RTP/RTCP over SRTP；MiniRTC 集成 NACK/RETX 重传、前向纠错 FEC（`rs-v1`，PT 122，配合 RTX）、带宽估计、拥塞控制、帧率/分辨率降级策略。
- **FEC 细节（官方文档）**：完整关键帧可放进单个纠错块（最多 16 包）时，即使按冗余比例不足一包也会尝试生成一个校验包；支持 `x-minirtc-fec-span:1`（RTT > 75 ms 时合并保护少于 8 包的连续预测帧，最长收集 50 ms）、`x-minirtc-fec-interleave:1`（大帧拆分交织，分散连续丢包）、`x-minirtc-fec-feedback:1`（接收端通过 RTCP 报告反馈恢复记录，发送端自适应冗余比例最多 ±5 个百分点）；接收端无 RTT 样本时恢复硬期限 600 ms，取得样本后 350–1000 ms；每路视频最多缓存 512 个源包与 64 个纠错块。
- **连接状态/路径可观测**：CrossDesk 工具栏显示直连/中继与加密状态；桌面悬停可看本端/对端 IP:端口；移动端点「P2P 直连」展开地址；网络统计通过 `stats.relay_protocol` 报告本机到 TURN 实际使用的协议（UDP/TCP/TLS）。
- **协议自适应**：`disable_receiver_padding_probing` 等参数控制接收端填充探测；CrossDesk 客户端与 MiniRTC 默认值说明见文档（客户端桌面端默认 true，MiniRTC API 默认 false，具体以配置为准）。

来源：[MiniRTC 集成文档](https://github.com/kunkundi/minirtc/blob/dev/docs/INTEGRATION.md)、[CrossDesk 用户指南](https://github.com/kunkundi/crossdesk/blob/dev/docs/USER_GUIDE.md)、[CrossDesk 连接说明](https://github.com/kunkundi/crossdesk/blob/dev/docs/CONNECTIONS.md)。

### 1.6 服务端与部署形态

- 官方提供信令服务 + Coturn 中继的一体化服务端项目（`crossdesk-server`，当前 `HEAD@eb23af9`），支持官方公共服务与自建；自托管通过 Docker Compose 部署，信令服务与 Coturn 使用主机网络。
- 部署配置包含：`EXTERNAL_IP` / `INTERNAL_IP`、`CROSSDESK_SERVER_PORT`（示例 9099）、`COTURN_PORT`（示例 3478）、TURN 媒体端口范围 `MIN_PORT` / `MAX_PORT`、`COTURN_AUTH_SECRET`、`COTURN_STATELESS_NONCE_SECRET`、证书与数据目录等；防火墙需放行信令 TCP、中继端口 TCP/UDP 与媒体端口 UDP。
- 客户端「信令服务器」支持添加多个服务器并切换；控制端与被控端必须选择同一服务器；自签证书需在两端导入信任根证书。
- 客户端支持系统/手动 HTTP/SOCKS5 代理；选择代理后信令与远控中继都经代理（中继使用 TURN/TCP 或 TURN/TLS）。
- 官方还提供 Web 客户端（`crossdesk-web-client`）与 CLI/MCP 控制端；桌面端（Windows/macOS/Linux/鸿蒙 PC）可控可被控，Android/iOS/鸿蒙移动端仅控制。

来源：[CrossDesk 自托管指南](https://github.com/kunkundi/crossdesk/blob/dev/docs/SELF_HOSTING.md)、[CrossDesk 用户指南](https://github.com/kunkundi/crossdesk/blob/dev/docs/USER_GUIDE.md)、[CrossDesk README](https://github.com/kunkundi/crossdesk/blob/dev/README_ZH.md)、[CrossDesk Server](https://github.com/kunkundi/crossdesk-server)。

---

## 2. AirMirror 三期现状盘点

### 2.1 PRD 口径与范围

- **PRD v1.3 明确产品边界**：三期「远程控制」是「同一局域网内、已建立安全投屏会话后的增强能力」，不包含公网远控、无人值守、账号体系；`v2.1-beta`/`v2.2-beta` 的「明确不做」均列为「公网」；「后续预研」列有「WebRTC/ICE/SRTP、拥塞控制、跨网与中继安全模型」。
- **技术路线**：AMRC 首发、WebRTC 演进；近期复用现有 TCP 全双工连接、加密握手、`VIDEO/AUDIO/CONTROL` 帧与重连机制，不并行维护 AMRC/WebRTC 两套生产会话；A2P 数据流明确「复用同一 AMRC TCP」。
- **PRD v1.1 FS-04「跨网投屏」**（Android 投屏跨网能力）：要求信令匹配 15 秒、候选交换与打洞 15 秒、通道失败回第 3 步重试一次、可选「允许中继」并在大屏标注直连/中继、媒体端到端加密。
- **Q-4 用户裁定（2026-11-05）**：「不自建中继，只做信令 + 打洞直连；打洞失败时提示改用扫码/同网，不提供中继兜底，因此无带宽成本」。
- **文档与代码的口径差**：PRD FS-04 仍保留 `RELAY` 状态与「中继开关」描述，但代码已按 Q-4 移除 RELAY（见 §2.5）；本报告以代码实际实现为现状，同时把该差异列为需要产品同步的项。

来源：`docs/product/AirMirror-PRD-跨终端远程控制-v1.3-20261206.md` §0/§1.3/§3.2/§4.1/§4.2、`docs/AirMirror-PRD-v1.1.md` FS-04 与 Q-4。

### 2.2 现有代码实现（Android 端 `crossnet`）

仓库中 `app/src/main/java/io/github/wangnan05563/airmirror/crossnet/` 共 10 个源文件、`app/src/test/java/.../crossnet/` 共 13 个单测文件：

| 模块 | 关键实现事实 |
| --- | --- |
| `CrossNetProtocol.kt` | 独立线格式 `AMCX`（VERSION 1），消息类型 `MATCH / MATCHED / CANDIDATES / READY / ABORT`；候选类型仅 `HOST(0)`、`SRFLX(1)`，IPv4 字符串 + 端口 + 优先级，单消息最多 8 个候选；sessionId 16 字节；投屏码哈希为 `CodeAnchor.slowAnchor(credential, "AMCX-CODE-KDF/v2")` 前 8 字节（PBKDF2 慢派生，服务端拿不到投屏码原文）；打洞探针 `AMP1`（16 字节 HMAC-SHA256 令牌，密钥 = `CodeAnchor.punchKey(码, sessionId)`，按 30 秒时效档位发令牌，收发容忍 ±2 档） |
| `Signaling.kt` | HTTP/HTTPS 短轮询传输（`HttpURLConnection`），轮询间隔 400 ms、连续失败上限 3；请求体为不透明二进制 `AMCX` 消息；配对回执下发 `X-AirMirror-Session-Token`（128 位一次性会话 token），候选上报必须带本角色 token，查询/放弃带任一角色 token；`HttpSignalingTransport.isValidBaseUrl` 同时接受 `http://` 与 `https://`；URL 为空表示未配置、跨网整体关闭 |
| `CandidateCollector.kt` | 必须在「将要用于打洞的同一个 UDP socket」上查 STUN（避免两次 NAT 映射）；HOST 取启用、非回环、非虚拟网卡的 IPv4；SRFLX 使用单组 STUN 配置（Android 默认 `stun.qq.com:3478`，超时 2 秒）；STUN 失败只返回 HOST；**刻意不采集 RELAY 候选**（注释：Q-4 已裁不自建中继） |
| `UdpPuncher.kt` | 每 500 ms 向对端全部候选发 `AMP1` 探针，默认总超时 15 秒；收到合法探针回 ACK；以「收到探针的源地址」作为对端地址（收到即认定通道可用）；无 ICE 候选对优先级/提名，无中继 |
| `UdpTunnel.kt` | 在打洞成功的 UDP 路径上自研「有序、可靠、可当流用」的隧道：分片、序号、累积 ACK、超时重传、按序交付、FIN、背压；注释明确「**不做拥塞控制**」；通过 `StreamConnection.overTunnel(tunnel)` 包装为既有 AMRC 私有通道的 `InputStream/OutputStream`，复用既有握手、鉴权与媒体加密 |
| `CrossNetConnector.kt` | 编排「信令匹配 → 候选交换 → UDP 打洞 → 直连隧道」；超时：match 15 s、candidates 15 s、punch 15 s（间隔 500 ms）；第一次失败由状态机回到 MATCHING 重试一次；失败不出现中继开关 |
| `CrossNetSession.kt` | 状态机：`ENTERING → MATCHING → PUNCHING → DIRECT → STREAMING`，失败 `FAILED` / 关闭 `CLOSED`；**刻意没有 RELAY 状态**；同网段（`sameSubnet=true`）直接 DIRECT、不触信令；`onNetworkLost()` 直接 FAILED；失败文案只给「同一网络 / 手机热点」两类替代路径 |
| `CrossNetInbound.kt` / `CrossNetLinkRegistry.kt` | Android 接收端跨网待命与前台采集服务交接：`UdpTunnel` 持有线程与 socket，通过 registry 以 token 转交 |
| 接线入口 | 发送端 `ui/SenderActivity.kt` 的 `connectCrossNet(code)`（本地搜索无可用设备且已配置信令 URL 时触发）；接收端 `receiver/ReceiverHost.kt` 的 `startCrossNet()`（`SignalingSettings.enabled(url)` 为真时启动）；设置项标题「跨网信令服务」，默认 URL 为空（`DeviceStore.signalingUrl()` 返回 `""`）；STUN 默认 `stun.qq.com`（`DEFAULT_STUN_HOST`） |

### 2.3 支持的网络环境与跨网范围

| 场景 | AirMirror 现状 | 依据 |
| --- | --- | --- |
| 同一局域网投屏 | mDNS `_airmirror._tcp.`、UDP 探测 41524 / 通知 41525、6 位投屏码、二维码、AMRC TCP 直连（ECDH P-256 → HKDF-SHA256 → AES-256-GCM） | 架构文档、PRD、代码 |
| 同网段判定 | `CrossNetPlanner` 按 IPv4 前缀（默认 /24）判定同网段，同网段直接走局域网、不触信令 | `CrossNetProtocol.kt` |
| Android→Android 跨网投屏 | 支持基础路径：两端都填同一「跨网信令服务」后，HTTP 轮询信令匹配 + STUN 获取 SRFLX + HOST/SRFLX 打洞 + 自研 UDP 隧道；要求可访问信令服务、IPv4 UDP 可达 | `SenderActivity.kt`、`ReceiverHost.kt`、`crossnet/*` |
| 对称 NAT / UDP 被阻断网络 | **无法连接**：无 TURN/RELAY 候选与状态；失败提示改用同网或热点 | `CandidateCollector.kt`、`CrossNetSession.kt` |
| IPv6-only / 双栈优先 IPv6 | **不支持**：候选校验仅接受 IPv4，代码无 IPv6 分支 | `CrossNetProtocol.kt`、`CandidateCollector.kt` |
| 仅允许 HTTP 代理/仅 TCP 出站的企业网 | **无代理与 TCP 中继回退**；Android 侧 UDP 打洞无法借 HTTP 代理，通常失败 | `HttpSignalingTransport` 仅用于 HTTP 信令；无 TURN |
| 公网/手机热点（非对称 NAT） | 可能打通（取决于 NAT 行为与 STUN 结果）；无真机实测数据 | 代码逻辑推断 |
| A2P（Android 控制 PC） | **无跨网路径**：PC 被控端与 `pc-client` / `protocol-core` 无 `crossnet`；PRD §4.2 仍为同一 AMRC TCP | `git grep -i crossnet -- pc-client protocol-core` = 0；PRD §4.2 |
| P2A（PC 控制 Android） | **无跨网路径**：PC 控制端无 `crossnet`，Android 接收端虽有跨网实现但 PC 侧不发起信令/打洞 | 同上 |
| 三期远程控制整体 | PRD §1.3 明确仅同一局域网；跨网/中继仅在「后续预研」 | PRD v1.3 §1.3、§3.2 |

### 2.4 连接成功率与延迟表现

- **真机端到端数据：无**。仓库没有跨网真机连接成功率、打洞成功率、首帧、RTT、控制指令时延的实测报告或证据桶；13 个单测与 `ReferenceServerIntegrationTest` 验证的是状态机、编解码、信令交互与隧道语义，不覆盖真实 NAT 环境。
- **信令服务本地压测（非端到端）**：`docs/validation/AirMirror-报告-性能测试-20261130.md` 对 `scripts/signal-server.py` 的本机回环压测记录——优化后 32 并发吞吐 2499 req/s、P99 30.6 ms、0 错误；4 并发 996 req/s、P95 6.8 ms。报告同时注明压测与宿主机背景负载同机、信令绝对吞吐只能作为下界参考；该数据不代表跨网建连成功率或媒体时延。
- **代码常量给出的建连时间预算（最坏情况）**：
  - 信令轮询间隔 400 ms；匹配超时 15 秒、候选交换 15 秒、打洞 15 秒、打洞探测间隔 500 ms；
  - `CrossNetSession` 在匹配超时或打洞失败时重试一次，因此单次尝试理论上限约 45 秒，含重试最坏约 90 秒（未计退避与用户操作时间）；
  - 实际成功率/耗时分布未知，必须通过真机 NAT 矩阵补齐基线。
- **相对指标（PRD 目标，非跨网实测）**：PRD v1.3 NFR-01/NFR-02 仅给出 LAN 下 A2P/P2A 控制指令 P95 ≤100 ms，不包含跨网时延目标。
- **现有信令参考服务的安全/容量注意**：脚本注释与代码显示 `STRICT_TOKEN = False` 默认兼容旧客户端（未带 token 仍按会话存在放行），生产严格模式需 `--require-token`；单实例进程内存储，无共享存储，无法直接水平扩容。

### 2.5 安全模型与已知局限

**已有安全能力（相对优势）**：
- 媒体/控制走 AMRC 私有通道端到端加密（ECDH P-256 → HKDF-SHA256 → AES-256-GCM）；`UdpTunnel` 只提供字节流，不另造加密层，隧道被中间人篡改/重放由 AMRC 握手与加密帧防护；默认拒绝明文，用户显式开启明文兼容才放行并留告警。
- 信令仅见 8 字节投屏码慢派生哈希与候选地址，不见投屏码原文与媒体内容；T06919 后会话 token 鉴权（缺失/不匹配 403）；打洞探针用会话密钥 + 时效档位（30 秒/档，±2 档）限制重放；投屏码派生的打洞密钥按 sessionId 独立，不可跨会话预计算。
- 跨网功能默认关闭：`signalingUrl()` 默认为空，不预置公网信令地址，不主动联系外部服务；同网段不发信令（PRD「同网不触云」）。

**局限与风险**：
1. **无中继**：无 RELAY 候选、状态机无 RELAY 状态、无 TURN 部署与凭据签发；Q-4 裁定与 PRD FS-04 仍描述的「允许中继/RELAY 状态」不一致。
2. **IPv4/UDP 单一栈**：候选仅 IPv4；仅 UDP 打洞；无 TCP/TLS 中继、无 HTTP/SOCKS5 代理远控路径、无 UPnP、无 IPv6。
3. **无 ICE 级传输控制**：无多候选对连通性检查/提名优先级、无 NAT 行为探测、无 Trickle、无路径缓存、无中继转直连升级、无 ICE restart；网络切换/断线直接 `FAILED`。
4. **PC 端缺失**：`pc-client`/`protocol-core` 零 `crossnet` 引用；三期的 A2P/P2A 均依赖 PC 端参与，跨网远程控制不可交付。
5. **弱网 QoS 缺失**：`UdpTunnel` 自述不做拥塞控制；所有 AMRC 帧（视频/音频/控制）复用同一条可靠有序流，丢包时存在队头阻塞；无 FEC/NACK、无基于 UDP 链路的码率自适应（既有画质协商未针对隧道特性重标定）。
6. **信令生产化不足**：参考脚本单实例、进程内状态、HTTP/1.1 工作线程模型、`STRICT_TOKEN=False` 默认兼容；客户端允许 `http://` 信令 URL（文档要求生产部署 TLS 反代）；候选地址在 HTTP 信令下明文暴露内网/公网 IP:端口。
7. **无跨网设备目录/身份体系**：仅以 6 位投屏码哈希做一次性会话匹配；无 CrossDesk 式设备 ID 在线状态、Ed25519 设备登录、跨网可信设备免密模型。
8. **可观测性不足**：`CrossNetState` 仅内部状态，UI 只有「正在跨网连接…」等提示；无直连/中继类型、加密状态、RTT、对端地址诊断面板或日志导出。

---

## 3. AirMirror 相对 CrossDesk 的功能缺口清单

> 状态口径：**已具备** = 代码/PRD 已实现且能力对齐；**缺失** = 目标能力不存在；**体验短板** = 有基础实现但成熟度/体验不足。影响列取值为 高/中/低/正（正 = 相对优势），未实测处均基于架构事实推断。

### 3.1 架构层

| 编号 | 能力项 | CrossDesk 现状（官方文档事实） | AirMirror 现状（代码/PRD 事实） | 状态 | 稳定性影响 | 响应速度影响 | 安全性影响 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| A-01 | 连接拓扑 | 混合：P2P 优先 + TURN 中继回退；默认自动选路，支持强制中继 | 纯 P2P 打洞（Q-4 裁不自建中继），失败即终止 | 缺失 | 高 | 中 | 中性（无中继解密面） |
| A-02 | 中继基础设施与凭据 | Coturn + 信令服务一体；服务端按连接下发带有效期的临时 TURN 凭据；`COTURN_AUTH_SECRET` 不下发客户端；UDP/TCP/TLS 中继 | 无 TURN、无 RELAY 候选/状态、无凭据签发；参考信令服务仅转发候选 | 缺失 | 高 | 中 | 中性 |
| A-03 | PC/`protocol-core` 跨网传输接入 | 桌面端可控可被控；移动端/Web/CLI/MCP 可控制；同一套传输栈 | 仅 Android 端 `crossnet`（发送端/接收端）；`pc-client`、`protocol-core` 0 命中；A2P/P2A 复用 AMRC TCP | 缺失 | 高（对三期远程控制为阻断） | 高 | 中 |
| A-04 | 基础 UDP 打洞 | ICE 候选对检查 + 提名 | 已实现 HOST/SRFLX 采集 + HMAC 探针打洞 + 自研可靠 UDP 隧道（仅 Android、默认关闭） | 已具备 | 中 | 中 | 正 |
| A-05 | ICE 级多候选/双栈/升级/缓存 | 多候选（host/SRFLX/relay）、Trickle ICE、IPv4/IPv6 双栈、UPnP、虚拟网卡过滤、中继转直连（30s/60–65s/180–185s）、路径缓存 | 单 STUN SRFLX + HOST（IPv4）、单轮探测 + 一次重试、无 UPnP/双栈/路径缓存/升级/ICE restart | 缺失 | 高 | 中 | 低 |
| A-06 | 弱网媒体传输 QoS | RTP/RTCP、SRTP、NACK/RETX、FEC（rs-v1）、带宽估计、拥塞控制、帧率/分辨率降级、可靠/非可靠数据流分离 | 自研可靠 UDP 隧道：分片/序号/累积 ACK/超时重传/按序交付；**不做拥塞控制**；无 FEC/NACK；所有帧同一可靠流 | 缺失 | 高 | 高 | 低 |
| A-07 | 端到端加密 | IP 直连强制 SRTP；ID 模式原生 DTLS+SRTP，但旧端兼容存在音频/数据明文、无指纹关闭 SRTP 的分支，官方提示不能仅凭「已连接」判断加密 | AMRC 私有通道默认 E2E：ECDH P-256 → HKDF-SHA256 → AES-256-GCM；打洞探针 HMAC + 时效档位；明文兼容需用户显式开启并留告警 | 已具备 | 中 | 中 | 正 |
| A-08 | 设备身份与信任体系 | 9 位设备 ID + Ed25519 登录挑战（10s）+ 可选可信设备 Ed25519 挑战（默认关闭、单向）+ 服务端 20/5 次 900s 失败限流 | 无跨网设备 ID/在线目录/Ed25519 登录；6 位投屏码哈希 + 一次性会话 token + 打洞令牌；无跨网可信设备流程 | 缺失 | 中 | 低 | 中 |
| A-09 | 信令生产化与可扩展性 | WSS 常驻、系统 TLS、多信令服务器管理、代理、请求限流、服务端按连接下发 ICE 配置 | HTTP 短轮询（400ms）、参考脚本纯内存单实例、`STRICT_TOKEN=False` 默认兼容、客户端允许 `http://`；无生产级多实例/共享存储 | 体验短板 | 中 | 中 | 中 |
| A-10 | 传输层抽象与端点解耦 | 采集/渲染/业务与 MiniRTC 传输分层；桌面与移动共用传输能力 | `UdpTunnel` 已可包装为 `StreamConnection` 复用 AMRC，但抽象仅落在 Android 模块，未沉淀到 `protocol-core` 共享给 PC | 缺失 | 高 | 中 | 低 |

### 3.2 功能层

| 编号 | 能力项 | CrossDesk 现状 | AirMirror 现状 | 状态 | 稳定性影响 | 响应速度影响 | 安全性影响 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| F-01 | 自动中继回退 / 强制中继 | 默认自动允许 P2P+TURN 回退；设置「强制中继连接」可仅中继 | 无中继回退，无中继开关；打洞失败提示同网/热点 | 缺失 | 高 | 中 | 中性 |
| F-02 | UDP 受限网络穿透（TURN TCP/TLS + 代理） | 支持 TURN UDP/TCP/TLS、系统/手动 HTTP/SOCKS5 代理（远控数据可走代理） | 仅 UDP 打洞；无代理远控路径；仅允许 UDP 出站的网络失败 | 缺失 | 高 | 中 | 中 |
| F-03 | IPv6 与双栈 | 支持 IPv4/IPv6 双栈候选，优先收集并检查 | 候选校验仅 IPv4，无 IPv6 分支 | 缺失 | 中 | 低 | 低 |
| F-04 | UPnP 网关映射 | 桌面端 libnice 启用 UPnP（移动端禁用） | 未实现 | 缺失 | 中 | 低 | 低 |
| F-05 | 连接/加密状态可见与诊断 | 工具栏显示直连/中继、加密状态，桌面悬停可看本端/对端 IP:端口，支持日志/诊断导出 | UI 仅「跨网信令服务」设置与失败提示；无直连/中继/加密/RTT 指示，无诊断面板 | 体验短板 | 中 | 低 | 中 |
| F-06 | 跨网设备发现与在线状态 | 设备 ID 注册、在线状态、`Join` 目标 ID+密码 | 仅 6 位投屏码哈希匹配；无设备目录/在线状态 | 缺失 | 中 | 低 | 中 |
| F-07 | 局域网自动发现 | 官方文档未描述局域网广播发现；IP 模式手工输入地址，ID 模式靠信令在线状态 | 已具备 mDNS `_airmirror._tcp.`、UDP 41524/41525、6 位投屏码、二维码 | 已具备 | 中 | 中 | 中 |
| F-08 | 跨平台端点覆盖 | 桌面 Windows/macOS/Linux/鸿蒙 PC 可控可被控；Android/iOS/鸿蒙移动、Web、CLI、MCP 可控制 | 跨网仅 Android 发送端/Android 接收端；PC 端无跨网；无 Web/CLI/MCP | 缺失 | 高 | 中 | 低 |
| F-09 | 可信设备/临时密码/邀请 | 可信设备 Ed25519 挑战（默认关闭、单向）、临时密码/邀请、设备 ID | 依赖投屏码 + 会话 token + 大屏确认；无跨网可信设备/临时密码流程 | 缺失 | 低 | 低 | 中 |
| F-10 | 信令鉴权与重放防护 | WSS TLS + Ed25519 登录；临时 TURN 凭据按连接签发；服务端按控制端/目标组合限流 | 已实现一次性会话 token（T06919）、8 字节慢 KDF 码哈希、打洞令牌 30s 档位 ±2 档；但 `http://` 允许、参考服务严格 token 默认关闭 | 体验短板 | 中 | 低 | 中 |
| F-11 | 断线重连/网络迁移 | 中继转直连、延后复查、路径缓存、提示重连；`onNetworkLost` 语义见官方排查文档 | `onNetworkLost()` 直接 FAILED；无路径缓存/重连迁移 | 缺失 | 中 | 中 | 低 |
| F-12 | 原生跨网开关与隐私默认 | 默认官方服务，也可自建；可关闭 IP 直连、代理等 | 跨网默认关闭，不预置信令地址，「同网不触云」；需用户自备信令服务并两端填写 | 已具备 | 中 | 低 | 正 |

### 3.3 体验层

| 编号 | 体验项 | CrossDesk 现状 | AirMirror 现状 | 状态 | 稳定性影响 | 响应速度影响 | 安全性影响 |
| --- | --- | --- | --- | --- | --- | --- | --- |
| E-01 | 复杂 NAT/企业网连接成功率 | 默认 TURN 自动回退 + 强制中继，UDP 被阻断可走 TURN TCP/TLS | 对称 NAT、UDP 受限、IPv6-only、仅 TCP 出站均无兜底；仅提示「改用同一网络/手机热点」 | 体验短板 | 高 | 中 | 中性 |
| E-02 | 建连耗时与首帧 | Trickle ICE、5 分钟同网/设备对直连缓存、备用 TURN/UDP 最多推迟 150ms、路径缓存、30s 内中继转直连 | 400ms 轮询 + 15s 匹配 + 15s 候选 + 15s 打洞 + 一次重试，最坏约 90s；无实测 P50/P95 | 体验短板 | 中 | 高 | 中性 |
| E-03 | 弱网流畅度与控制响应 | FEC/NACK/带宽估计/拥塞控制/自适应降级；可靠与非可靠数据流分离（键鼠走可靠流） | 自研可靠隧道无拥塞控制/FEC，音视频与控制同一可靠流；丢包下队头阻塞，控制时延可能被拖累（工程推断，待实测） | 体验短板 | 高 | 高 | 低 |
| E-04 | 零配置开箱即用 | 官方公共服务默认可用；也可自托管一键 Compose；用户只需 ID+密码 | 无默认信令地址；需自行部署 `scripts/signal-server.py`，两端手工填 URL，且 HTTPS 需自备反代 | 缺失 | 中 | 中 | 中 |
| E-05 | 状态透明与故障诊断 | 显示直连/中继、加密状态、本端/对端 IP:端口；日志/诊断导出 | 仅失败提示，无连接路径/加密/RTT/诊断导出；用户难以分辨「打不通」还是「配置错」 | 体验短板 | 中 | 低 | 中 |
| E-06 | 跨端一致性 | 桌面/移动/Web/CLI 多端覆盖，跨网远程控制可用 | 跨网仅 Android↔Android 投屏；A2P/P2A 跨网不可用；PC 用户无感知入口 | 缺失 | 高 | 中 | 低 |
| E-07 | 默认安全体验 | IP 模式强制全 SRTP；ID 模式旧端兼容分支存在明文/部分明文风险并提示 | 默认 E2E AES-256-GCM、跨网默认关闭、明文兼容需显式开启；相对优势；但 HTTP 信令与参考服务宽松默认带来部署安全隐患 | 已具备（相对）+ 体验短板 | 中 | 低 | 正/中 |

---

## 4. 核心结论与资源投入方向

### 4.1 核心结论

1. **对标 CrossDesk 的「跨网远程控制」，AirMirror 当前不是「差一点参数」，而是缺一条完整的能力链**：
   - 需求与范围上：三期 PRD 明确同一局域网、不含公网远控，Q-4 明确不自建中继；
   - 架构上：A2P/P2A 的 PC 端没有跨网传输，`protocol-core` 没有共享跨网抽象；
   - 功能上：Android `crossnet` 只有信令 + STUN + 自研打洞 + 自研可靠 UDP 隧道，无 TURN、无 IPv6、无 ICE 级选路、无 QoS；
   - 体验上：默认关闭且需用户自建信令，无零配置服务，无连接状态/加密状态可见性。
2. **中继（TURN）是跨网能力的分水岭**：CrossDesk 默认即为 P2P+TURN 混合模式，是因为对称 NAT、企业防火墙、UDP 限速等场景无法靠打洞保证可达；AirMirror 若坚持 Q-4「不自建中继」，就必须明确接受「部分网络永久无法连接」的产品承诺，无法在连接成功率上对标 CrossDesk。
3. **AirMirror 的可保留优势**：
   - 私有 AMRC E2E 加密（ECDH P-256 + HKDF-SHA256 + AES-256-GCM）默认开启，中继即使加入也看不到明文，安全性设计可保持；
   - 无账号、投屏码配对、同网不触云、跨网默认关闭的隐私模型更轻；
   - `UdpTunnel` 复用既有 `StreamConnection` 的思路降低了改造成本——应把这一抽象上移到 `protocol-core` 并被 PC 端复用，而不是重写一套新协议。
4. **不要复制 GPL/LGPL 代码**：CrossDesk 为 GPL-3.0、MiniRTC 为 LGPL-3.0-only；AirMirror 许可证尚未选定（PRD Q-2：GPL/LGPL/AGPL 只参考不引入）。建议只借鉴架构，用许可证兼容的 ICE 组件/自研传输实现。
5. **验证必须先补基线**：当前仓库没有任何真机跨网成功率/时延数据；在投入工程资源前，应先以现有 Android `crossnet` 做 NAT 矩阵基线测试，量化「无中继」的真实失败比例，作为是否反转 Q-4 的决策依据。

### 4.2 关键技术点补齐顺序与资源投入方向

> 以下投入为工程粗估，用于判断资源量级，需技术方案评审后校准；人力假设为 1 名熟悉 ICE/媒体传输的工程师、1 名 Android 工程师、1 名 PC/JVM 工程师、1 名后端/SRE、0.5–1 名 QA。基础设施成本主要是 TURN 公网带宽与服务器，按中继流量线性增长，仅回退路径可显著降低均值。

| 优先级 | 关键技术点 | 具体交付 | 粗估人力/周期 | 前置决策与依赖 |
| --- | --- | --- | --- | --- |
| P0 决策 | 范围与 Q-4 复核 | 明确跨网远程控制归属版本（三期扩围或四期立项）；复核 Q-4；产出 TURN 带宽成本模型与安全评审 | 产品+架构 0.5–1 人周 | 需产品负责人批准反转「不自建中继」；确认许可证兼容选型 |
| P1 最小闭环 | TURN 中继与回退 | 部署 Coturn/TURN 集群（UDP/TCP/TLS、临时凭据）；Android 端增加 RELAY 候选、RELAY 状态、自动回退与「强制中继」开关；信令服务下发带有效期的 ICE 配置 | 后端/SRE 2–3 人周 + 客户端 2–3 人周 | Q-4 决策；公网服务器、带宽预算、证书与安全组 |
| P1 最小闭环 | PC/`protocol-core` 传输接入 | 在 `protocol-core` 抽象可靠流/隧道接口；`pc-client` 接入信令、STUN/打洞/中继与连接状态；打通 A2P/P2A 跨网路径（或至少 Android↔PC 单向先通） | PC 端 2–3 人周 + Android 1–2 人周 | 三期范围确认；现有 AMRC TCP 会话管理改造；回归 LAN 基线 |
| P1 最小闭环 | 信令服务生产化 | WSS/TLS 或严格 HTTPS 反代；强制 token（`--require-token`）；限流/黑名单；多实例共享存储或按码哈希一致性路由；监控告警；自托管 Compose 与文档 | 后端/SRE 2–3 人周 | 部署环境；域名/证书；隐私合规（候选地址与哈希留存策略） |
| P2 体验 | ICE 级穿透增强 | 多候选/候选对检查与提名、Trickle ICE、IPv6 双栈、UPnP（桌面）、路径缓存、中继转直连（30s/延迟复查）、ICE restart/网络切换恢复 | 网络传输 3–4 人周 | 选型兼容 ICE 库或扩展现有打洞实现 |
| P2 体验 | 弱网 QoS | UDP 隧道拥塞控制（或基于 RTT/丢包的码率反馈）、FEC/NACK、控制帧与媒体帧分离（控制可靠有序、媒体可丢弃过期帧）、自适应码率 | 媒体/网络 3–5 人周 | 现有 AMRC 帧协议演进方案；真机弱网测试工具 |
| P2 体验 | 状态可见与诊断 | 显示直连/中继、加密状态、本端/对端地址、RTT/丢包；失败原因分类与一键诊断导出；两端配置引导 | 客户端 1–2 人周 + UX 0.5 人周 | 需产品定义 UI 文案与隐私遮挡规则 |
| P3 生态/安全 | 身份与信任增强 | 可选设备 ID/可信设备、临时密码/邀请、失败限流；信令 HTTPS 强制与证书校验；审计与日志脱敏 | 客户端+后端 2–4 人周 | 是否引入无账号设备目录需单独产品评审；与 Q-2 无账号定位不冲突才做 |

**基础设施与测试资源**：
- TURN 中继服务器（至少 2 节点、公网固定 IP、UDP 端口段、TLS 证书）与按流量计费的公网带宽；
- 信令服务 HA 部署与共享存储/一致性路由、TLS 证书生命周期管理、监控告警；
- NAT 测试矩阵环境：Full Cone / Restricted / Port Restricted / Symmetric NAT 模拟（iptables/netem 或专用 NAT 网关）、CGNAT/4G/5G、企业防火墙仅 TCP 出站、IPv6-only、Wi-Fi/有线切换、30 分钟稳定性压测；
- 测试设备：Android 手机/TV、Windows/macOS/Linux PC 双端，至少覆盖 A2P 与 P2A 各两条链路。

### 4.3 建议的验收指标（待评审确认，不是现有实测）

| 指标 | 当前状态 | 建议目标/口径 | 测量方式 |
| --- | --- | --- | --- |
| 跨网最终建连成功率（含中继） | 无数据 | 在 NAT 矩阵上建立基线，目标 ≥95%～99%（按场景加权） | 每种 NAT/网络场景 ≥30 次建连统计 |
| 直连成功率（成本/隐私指标） | 无数据 | 单独统计并作为 TURN 成本模型输入 | 记录直连/中继占比与 TURN 流量 |
| 建连耗时 P50/P95 | 仅代码上限约 45s/次、重试最坏约 90s | 建议先测基线，再定 P95 目标（如 ≤5–8s 为方向性目标） | 从提交投屏码到通道就绪计时 |
| 跨网控制指令 P95 | LAN 目标 ≤100ms（PRD NFR-01/02），跨网无数据 | 建议跨网先以 ≤150ms 为方向性目标并实测校准 | 控制端发出到被控端注入完成，≥300 样本 |
| 弱网稳定性 | 无数据 | 30 分钟无断连、无卡键；丢包/延迟注入下控制不中断 | 与 CrossDesk 同场景对比测试 |
| 安全验收 | E2E 加密已有 | 信令强制 TLS；`STRICT_TOKEN=True`；中继无法解密；未授权/重放 0 通过 | 协议抓包 + 负面用例 + 安全评审 |

---

## 5. 证据来源

### 5.1 CrossDesk / MiniRTC 官方资料

- CrossDesk 仓库（dev@`ee44f3f`）：<https://github.com/kunkundi/crossdesk>
- CrossDesk 连接架构：<https://github.com/kunkundi/crossdesk/blob/dev/docs/connection-architecture.md>
- CrossDesk 连接说明：<https://github.com/kunkundi/crossdesk/blob/dev/docs/CONNECTIONS.md>
- CrossDesk 用户指南：<https://github.com/kunkundi/crossdesk/blob/dev/docs/USER_GUIDE.md>
- CrossDesk 自托管指南：<https://github.com/kunkundi/crossdesk/blob/dev/docs/SELF_HOSTING.md>
- CrossDesk 中文 README：<https://github.com/kunkundi/crossdesk/blob/dev/README_ZH.md>
- MiniRTC 仓库（dev@`4cf8799`）：<https://github.com/kunkundi/minirtc>
- MiniRTC 集成文档：<https://github.com/kunkundi/minirtc/blob/dev/docs/INTEGRATION.md>
- MiniRTC 中文 README：<https://github.com/kunkundi/minirtc/blob/dev/README_ZH.md>
- CrossDesk Server（HEAD@`eb23af9`）：<https://github.com/kunkundi/crossdesk-server>
- CrossDesk Web Client（HEAD@`8774458`）：<https://github.com/kunkundi/crossdesk-web-client>
- CrossDesk 官网：<https://www.crossdesk.cn/>

### 5.2 AirMirror 仓库证据（main@`a4ac04e`）

- `app/src/main/java/io/github/wangnan05563/airmirror/crossnet/` 10 个源文件：
  - `CrossNetProtocol.kt`、`Signaling.kt`、`CandidateCollector.kt`、`UdpPuncher.kt`、`UdpTunnel.kt`、`CrossNetConnector.kt`、`CrossNetSession.kt`、`CrossNetInbound.kt`、`CrossNetLinkRegistry.kt`、`Stun.kt`
- `app/src/test/java/io/github/wangnan05563/airmirror/crossnet/` 13 个单测文件
- `app/src/main/java/io/github/wangnan05563/airmirror/ui/SenderActivity.kt`（`connectCrossNet`）
- `app/src/main/java/io/github/wangnan05563/airmirror/receiver/ReceiverHost.kt`（`startCrossNet`）
- `app/src/main/java/io/github/wangnan05563/airmirror/receiver/ReceiverSession.kt`（`offerTunnel`）
- `app/src/main/java/io/github/wangnan05563/airmirror/pairing/DeviceStore.kt`（`signalingUrl()` 默认空、`DEFAULT_STUN_HOST = "stun.qq.com"`）
- `scripts/signal-server.py`（参考信令服务，`STRICT_TOKEN=False` 默认兼容开关）
- `docs/product/AirMirror-PRD-跨终端远程控制-v1.3-20261206.md`（§1.3、§2.2、§3.2、§4.1、§4.2、§8、§11、§13）
- `docs/AirMirror-PRD-v1.1.md`（FS-04 跨网投屏、Q-4 裁定）
- `docs/security/AirMirror-规范-低码码暴露面-v1.md`、`docs/security/AirMirror-规范-重放防护-v1.md`
- `docs/validation/AirMirror-报告-性能测试-20261130.md`（信令服务本地压测）
- `docs/validation/evidence/t06919-signal-auth-20261202/`（信令 token 鉴权证据）

### 5.3 复核命令

```powershell
# 代码统计
(Get-ChildItem 'app\src\main\java\io\github\wangnan05563\airmirror\crossnet' -Filter *.kt).Count   # 10
(Get-ChildItem 'app\src\test\java\io\github\wangnan05563\airmirror\crossnet' -Filter *.kt).Count   # 13
git grep -i crossnet -- pc-client protocol-core                                                    # 0 命中

# 中继/IPv6 事实
git grep -n -i relay -- app/src/main/java/io/github/wangnan05563/airmirror/crossnet                 # 仅注释说明「无 RELAY」
git grep -n -i 'ipv6|Inet6' -- app/src/main/java/io/github/wangnan05563/airmirror/crossnet          # 0 命中

# 跨网接线与默认值
git grep -n 'SignalingSettings.enabled' -- app/src/main/java/io/github/wangnan05563/airmirror
git grep -n 'DEFAULT_STUN_HOST|fun signalingUrl' -- app/src/main/java/io/github/wangnan05563/airmirror/pairing/DeviceStore.kt
```