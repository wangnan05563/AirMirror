# AirMirror 设备身份锚 v3（T06827）

| 项 | 内容 |
| --- | --- |
| 任务 | T06827《deviceId 与凭据绑定：已信任设备身份可被冒充》 |
| 关联需求 | REQ-005（首次连接授权、撤销即时生效）、REQ-022（信任数据 schema 可迁移）、REQ-014（断线续会） |
| 验收项 | PRD 14.4「未授权设备无法直接上屏」；安全走查 T06827 项「deviceId 自报即可免确认」 |
| 上游 | `AirMirror-规范-信任存储-v2.md`（T06112，v2 快照与 30 天有效期） |
| 日期 | 2026-12-02 |
| 代码基线 | `DeviceIdentity.kt`、`Auth.kt`、`StreamConnection.kt`、`TrustRegistry.kt`、`AuthGate.kt`、`ReceiverSession.kt`、`RecoveryWindow.kt`、`DeviceStore.kt`、`CaptureService.kt`、`PcIdentity.kt`、`PcConnection.kt`、`SenderEngine.kt` |

## 01 基线问题

升级前接收端只信「AUTH 帧里自报的 `id=`」：

1. `TrustRegistry.decide(fingerprint)` 只要记录存在且未过期就返回 `TRUSTED`，**任何人知道 deviceId 就能免确认上屏**。deviceId 会出现在二维码、日志、备份、屏幕文案里，属可抄信息。
2. `resume=true` 的续会同样只认自报 deviceId + 断线保留窗口，攻击者趁断线窗口顶替原设备即可接走这块屏。
3. PIN / 仅已信任设备两种访问模式（T06114）也建立在同一个自报 id 上，模式开关挡不住冒名。

本任务不改变二维码/投屏码的一次性授权语义，也不引入证书链或配对密钥交换协议。

## 02 身份锚模型

发送端装机（PC 首次启动）时生成一把**长期 P-256（secp256r1）密钥**：

| 落点 | 内容 |
| --- | --- |
| Android 发送端 | `DeviceStore` 私有 SharedPreferences 键 `device_identity_key`，值 `私钥hex:公钥hex` |
| PC 发送端 | `%APPDATA%\AirMirrorPC\device-key`，同格式 |
| 接收端可信列表 | 只存公钥十六进制（`Record.deviceKey`），随 v3 快照落盘 |

私钥不进 Keystore 的理由：备份恢复后 `deviceId` 还在、Keystore 密钥却会丢，等于把整机已信任设备一次性打回未锚定；这把钥匙保护的是「这台设备是谁」，能读到它的进程本来也已能读到可信列表与 deviceId。

### 挑战值与签名

```text
challenge = SHA256("AMRC-ID/v1|" + deviceId + "|" + hex(clientEphemeralPub) + "|" + hex(serverEphemeralPub))
proof     = ECDSA-SHA256(privateKey, challenge)
```

两个临时公钥来自既有的 ECDH 握手（`KeyExchange`），因此：

- 只抄到 deviceId 的人算不出 `proof`；
- 抓一条旧 AUTH 原样重放到新连接也没用——新连接临时公钥不同，转录不同（同 `CodeAnchor` 口径）；
- 中间人换掉任一端公钥，转录即变，签名立刻验不过。

`DeviceIdentity.verify()` 恒不抛：公钥与签名都是攻击者可控字节，畸形 DER、超长、空值一律判「验不过」，不允许把会话线程炸成未预期异常。

### AUTH 载荷新增两列

```text
id=<deviceId>&cred=<凭据>[&resume=1][&pk=<公钥hex>&sg=<签名hex>]
```

`Auth.Request.identity()` 只做形状检查：两列任一缺失或非法十六进制即视为「这一端没带身份」，真不真由接收端在持有临时公钥处验。

## 03 接收端判定

| 场景 | 升级前 | 升级后 |
| --- | --- | --- |
| 已信任设备 + 公钥一致 + 验签通过 | TRUSTED 免确认 | TRUSTED 免确认（行为不变） |
| 已信任设备 + 只自报 deviceId（无 `pk`/`sg`） | TRUSTED 免确认 | 未锚定 → 退回大屏 `PendingPrompt` |
| 已信任设备 + 公钥不一致 | TRUSTED 免确认 | 未锚定 → 退回大屏 `PendingPrompt` |
| 老对端（未交换临时公钥，无转录） | TRUSTED 免确认 | 无挑战可签 → 未锚定 → 大屏确认（不默认放行） |
| 续会 `resume=1` + 窗口内公钥不一致 | 直接续会 | `REASON_LOST` 拒绝，回到正常授权 |
| 续会 `resume=1` + 那次会话本就没锚（老发送端） | 直接续会 | 空锚只与空锚相认，仍放行；递上别的公钥来顶替则拒绝 |
| 大屏点「允许」 | 写 `TRUSTED` | 写 `TRUSTED` 并**锚定本次验签通过的公钥** |

判定层分工：`ReceiverSession.verifiedKey()` 负责验签（唯一做 IO 的地方），`RecoveryWindow.resumable()` 负责续会准入（设备标识 + 身份锚同时成立），`AuthGate`/`TrustRegistry` 只吃「已验签的公钥字符串」，都不碰网络与磁盘，保持可单测。

## 04 v3 落盘格式与迁移

```text
# AirMirror TrustRegistry v3
<escaped-fingerprint>\t<escaped-name>\t<lastUsedAt>\t<公钥hex | ->
```

- 第四列未锚定（v1/v2 迁移而来、或确认时该连接没有身份）写显式哨兵 `-`。**不能用空列**：行尾 trim 会吃掉结尾 TAB，三列行在 v3 严格解析下整份判坏，等于重启即清空信任列表。
- v3 行第四列若非 `-` 必须是合法十六进制，否则整份快照 `FAILED`（清空、回退每次确认），与 v2 的坏行口径一致。
- v2 头 → `MIGRATED`，按未锚定迁入；v1 无头三列 → 同样迁成未锚定；未知版本头 → `FAILED`。
- `merge()` 有锚定守卫：内存里已锚定的记录不会被不带公钥的旧行洗掉锚。
- 迁移后已信任设备**首次连接会多问一次确认**，确认即补锚，之后恢复免确认——这是有意的 fail-closed 代价。

`TrustedDevice` 新增 `anchored: Boolean`，供 TV 信任中心（T06113 的 UI）区分「已锚定 / 待重新确认」。

## 05 撤销与并发约束

沿用 v2：`revoke()` 立即删记录并释放会话，`deny()` 维持 10 分钟静默，同一时刻只有一个活动会话，全部读写 `@Synchronized`。锚定不改变这些约束，只改变「凭什么认定是同一台设备」。

## 06 验证

| 测试 | 覆盖 |
| --- | --- |
| `DeviceIdentityTest`（protocol-core，9 项） | 正常签验、密钥尺寸上限、挑战随 deviceId/任一端临时公钥变化、跨连接重放被拒、换私钥不能冒领、逐字节篡改签名、攻击者可控字节恒不抛、十六进制往返与非法输入 |
| `AuthTest`（protocol-core，10 项） | 带身份 AUTH 两列可解且验得过、无身份/无挑战不带列、只有半列不算身份、deviceId 里注入不了 `pk`/`sg` 列 |
| `SecureLinkTest`（app，新增 3 项） | 真 TCP 连接上两端算出的挑战同值、换 deviceId/换连接即变；老连接（不交换公钥）两端都拿不到挑战；用真实握手转录做重放与冒充判定 |
| `TrustRegistryTest`（app） | 锚定不一致不落 TRUSTED、重新确认可补锚、v2/v1 迁入未锚定、v3 坏公钥整份回退、合并不得洗掉锚 |
| `AuthGateTest` / `AuthGateAccessModeTest`（app） | 三种访问模式下「只偷到 deviceId」都不再免确认；PIN 模式不烧校验次数；无身份确认仍不写锚 |
| `PairingMigrationTest`（app） | 启动迁移写回 v3 头与 `-` 哨兵、重新确认补锚后跨重启仍可信 |
| `PcIdentityTest`（pc-client，4 项） | 私钥跨重启复用、损坏文件整把重写、只剩半截不沿用旧公钥 |
| `LogHygieneTest`（app，新增守卫） | 任何 `Log.` 行不得带出 `privatePkcs8`/`identityKey`/身份列原文 |

## 07 已知边界

- 锚定只解决「这台设备是不是那台」，不做证书链、不防已 root 的发送端本机被取证。
- 未升级的发送端永远不会带身份列，行为等同「未锚定」：大屏每次确认，不会静默放行——老版本可用但需要重确认。
- 30 天 TTL、PIN 锁定、会话互斥的实测边界仍沿用 v2 的记录，真机断电重启与系统时间篡改未实测。
