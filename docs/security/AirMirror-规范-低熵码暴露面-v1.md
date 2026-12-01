# AirMirror 安全规范 · 低熵投屏码的暴露面收口（T06828，v1）

> 状态：本轮落地。范围 = T05764 安全走查里四条「未强制」项（①HELLO 明文身份锚、②跨网信令码哈希、③任一端不交换公钥即整段明文、④访客网页纯 HTTP + 32 位 token）。
> 上游口径：`docs/security/AirMirror-规范-二维码配对-v2.0.md`（握手与身份锚）、`AirMirror-规范-设备身份锚-v3.md`（T04493/T06827）。

## 01 为什么「把码哈希一下再上线」不算修复

投屏码只有 6 位数字 = 10^6 种。任何**只由码决定**的线上传值（HMAC、摘要、探针令牌），攻击者都能把 10^6 个候选全部算一遍，拿抓到的字节直接查表还原出码。这是**离线**攻击：不需要大屏配合、不受限流影响、一次算完永久可用。

由此得到两条判据，本轮所有改动都按它检查：

1. **加固定盐 / 换哈希算法无效**：盐可预测就能预先建表，只是把一次工挪到攻击前。要堵住，盐必须**每会话新造且不上线**（信令分配的 sessionId、本端临时公钥这类）。
2. **抬单次成本仍然有价值**：慢派生（PBKDF2-HMAC-SHA256，轮数见 `CodeAnchor.slowAnchor`）把「一次猜测」从一次哈希抬到十二万轮 HMAC，且因为盐按会话变化，这笔开销**无法摊薄到下一条会话**。它不改变密码强度上限，但把「顺手抓包还原」变成「为一次会话花几小时算表」——低熵码场景下这就是可交付的量级差。

真正结构性的解法只有两种：不把码的任何派生物放上线，或换高熵配对令牌（`CastCode.TOKEN_LENGTH=16`）。后者牵动 PRD FS-01/FS-04 的码规则，已建派生单，不在本单内偷偷改产品口径。

## 02 四条未强制项的处置

| 项 | 位置 | 处置 | 剩余风险 |
| --- | --- | --- | --- |
| ① HELLO 明文 `clientProof` | `net/StreamConnection.kt`（发送端侧）、`pc/PcConnection.kt` | **撤出明文**：发送端 HELLO 只带临时公钥，不再带码派生的判别式；码的持有证明回到加密通道内的 AUTH 帧（`AuthGate` 判定），老发送端带签名时接收端**照旧**校验，双向兼容不破 | 握手阶段不再拦错码，错码要等 AUTH 才知道；主动中间人在「两端都已升级」这一格不再被锚挡住 |
| ② 跨网信令码哈希 | `crossnet/CrossNetProtocol.kt` | 从 `SHA-256(前缀|码)` 前 8 字节换成 `CodeAnchor.slowAnchor(码, 固定域分隔串)` 前 8 字节，长度与线格式不变、信令服务不改；打洞探针令牌改用 `CodeAnchor.punchKey(码, sessionId)`（按会话一个密钥） | 码只有 10^6 种这一事实没变：信令服务被拖库 + 愿意花几小时算表，仍能还原当次会话的码。信令哈希按「配对提示」而非「身份凭据」定性 |
| ③ 任一端不交换公钥即整段明文 | `receiver/ReceiverSession.kt`、`ui/ReceiverActivity.kt` | 明文会话**默认拒绝**，大屏设置页新增「兼容性 → 兼容老发送端（不加密）」显式开关；命中明文会话必记 `Log.w`，开启态文案直说「画面与投屏码都是明文」 | 用户主动打开开关后即回到明文，这是兼容老端的必要代价，只能靠可见性约束 |
| ④ 访客网页纯 HTTP、token 32 位 | `web/BrowserCastServer.kt` | token 抬到 **128 位**（`TOKEN_BYTES=16` 的十六进制），配合原有 5 分钟到期换新；`allowed()` 闸门与连接上限不变 | 整页仍是 HTTP：链路上的在路攻击者能看见 URL，也能改写响应。真解需要 HTTPS（要证书通道）或把入口收敛到本机，已建派生单 |

## 03 ① 的取舍（必须记清，别当成纯收益）

把码的签名挪出 HELLO，换来的是「线上再没有可由 10^6 穷举的判别式」；代价是 T04493 那道**握手期**的锚在「两端都是新版本」这一格不再参与密钥派生——一个能同时接管两条链路的主动中间人，此刻可以原样转发 HELLO/HELLO_ACK 并解出加密帧。

之所以仍然这么做：

- 旧口径的锚**本来就挡不住**这个中间人——它抓到 HELLO 后花 0.1 秒枚举 10^6 个码就能还原出锚，等于没有。撤出明文并没有让「可枚举」变得更好或更坏，只是不再把一个可枚举的判别式主动挂在线上。
- 保留握手期锚的等价做法是「慢派生 + 每会话新盐」，但**线格式会破**：老接收端（现网已装的 0.1.0-m0）算不出同一份签名，直接拒连；而本轮真机验收队列（T06877/T06843/T04497）依赖那台不重装的老包，签名通道 T06916 仍未打通。
- 结构上的正解是高熵配对令牌 / PAKE，已建派生单，不在本单里顺手改产品口径。

`acceptAsServer` 一侧**保留**对老发送端的锚校验（`matchedCredential`），因此：老发送端 → 新接收端仍然在握手期拒错码；新发送端 → 老接收端照旧能连。这条不降级。

## 04 落点

- `protocol-core/.../protocol/CodeAnchor.kt`：新增 `slowAnchor(credential, salt, iterations)`（PBKDF2-HMAC-SHA256，12 万轮，`iterations < 1000` 直接拒）与 `punchKey(credential, sessionId)`；原 `clientProof/serverProof/anchorTag` 保留供老端。
- `app/.../net/StreamConnection.kt`：`connectAsClient` 去掉 `credential` 形参，HELLO 的 proof 位写 `null`，锚不参与新会话的密钥派生；`acceptAsServer` 不改。
- `pc-client/.../PcConnection.kt`、`SenderEngine.kt`：与手机端同一口径。
- `app/.../sender/CaptureService.kt`：调用点同步；老接收端仍会在 HELLO 阶段因码错回 ERROR，那条文案原样传给用户（`ErrorNotice.Cause.CODE_WRONG`）。
- `app/.../crossnet/CrossNetProtocol.kt`：`codeHash` 换慢派生（仍是 8 字节）；`PunchWire` 改为「会话密钥 + 一次派生」，`encode/decode` 收密钥而不是码。
- `app/.../crossnet/UdpPuncher.kt`：`punch()` 开头派生一次密钥，探针与 ACK 复用——**不把 PBKDF2 放进每个收包路径**，否则伪造的 `AMP1` 包能把它变成 CPU 放大器。
- `app/.../receiver/ReceiverSession.kt`、`pairing/DeviceStore.kt`、`pairing/Pairing.kt`、`ui/ReceiverActivity.kt`：明文闸门 + `plain_legacy` 落盘键 + 设置页开关行。
- `app/.../web/BrowserCastServer.kt`：`newToken()` 16 字节。

## 05 验证

| 测试 | 覆盖 |
| --- | --- |
| `CodeAnchorTest`（protocol-core，新增 4 项） | 慢派生同盐确定、异盐发散、不等于快派生锚标签；轮数真的参与计算；**单次猜测成本 ≥ 一次 SHA-256 的 200 倍**（相对成本判据，CI 快慢自适应）；`punchKey` 按会话独立 |
| `CrossNetProtocolTest`（app，新增 2 项 + 改写 1 项） | 码哈希不再等于旧 `SHA-256(前缀|码)` 前 8 字节；打洞包回环与错密钥/坏包；换 sessionId 即解不开同一码的探针 |
| `TunnelStreamConnectionTest`（app，拆成 2 项） | 新发送端 HELLO/HELLO_ACK 都不带码派生物且加密照旧；老发送端带快派生签名时错码仍在握手期被拒 |
| `SecureLinkTest`（app） | 带码连接两端仍加密互解；`hello.proof == null`；老发送端错码 → HELLO 阶段 `ERROR` + `CodeAnchor.REFUSED` |
| `PlainLegacyWiringTest`（app，新增） | 拒绝点位于读 AUTH 之前、必须真的 `refuse` 并计入限流；命中明文必记 `Log.w` |
| `PlainLegacySettingsUiTest`（app，新增） | 设置页有「兼容性」段；开关默认关、点击落盘、开启态文案说明画面与码都是明文 |
| `BrowserCastServerTest`（app，新增 1 项） | token 128 位、十六进制、64 枚互不相同，对外 URL 段同长度 |
| `PcConnectionTest`（pc-client） | 真 TCP 上 HELLO 不带码派生物、AUTH 走加密通道、帧可互解 |

## 06 已知边界

- ①②③ 都没有改变「投屏码 = 6 位数字」这一产品事实；本轮把可离线穷举的暴露面从 0.1 秒级抬到小时级，并把不该出现在明文里的东西挪出明文。彻底解靠高熵配对令牌（派生单）。
- ④ 的 HTTP 本质未解：无证书通道就上不了 HTTPS，loopback 化又会杀掉「访客零安装投屏」这个功能。本轮只抬熵并如实记录，证书/HTTPS 与「仅本机模式」建单。
- 慢派生的耗时落在一次性路径（每次连接 1 次 codeHash、每次打洞 1 次 punchKey），实测在门禁与真机链路里不可感知；若后续把 `codeHash` 移进任何循环，必须先重新评估成本。
