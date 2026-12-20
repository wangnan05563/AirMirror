# AirMirror 两步投屏交互（T06105）

- 任务：`[PRD] 实现两步投屏交互`（T06105，urgent）
- 关联需求：REQ-002 / REQ-019；PRD 验收 AC-02
- 范围：发送端入口优先级、唯一已信任在线设备自动选中、扫码/投屏码回退、用户决策不超过 2 次；不含 TV 首次确认交互
- 日期：2026-11-23

## 01 结论

发送端从“手输投屏码 + 设备列表”升级为四层入口：

1. **唯一在线且上次成功投屏的设备**：发现窗口稳定后自动连接，0 次用户决策；
2. **同网在线设备列表**：任何两台及以上在线都必须显式选择，不允许自动猜；
3. **扫码**：默认入口；T09180 起改为应用内实时相机预览 + 连续对焦 + 逐帧 ZXing 识别 `airmirror://pair` 链接，成功即带一次性令牌连接；
4. **投屏码**：无相机、扫码取消识别失败、令牌失效时的回退，保留自动聚焦、粘贴和过期刷新。

两步投屏目标仍是单次尝试内用户主动选择不超过 2 次：扫码 1 次、手动切投屏码 1 次、展开设备 1 次 + 选择镜像 1 次；自动选中 0 次，输入投屏码和提交算执行，不重复计数。步骤计数只用于度量和约束单轮设备选择（展开设备 → 镜像屏幕），**不再作为交互阻断条件**：扫码/投屏码入口切换、返回扫码、取消或失败后的再次扫码都支持反复操作，每次切换/重试都会开启新回合并重置计数，不再弹出“本次投屏已用 2 步”。

## 02 自动选中口径

`TwoStepCastPolicy.autoTarget()` 是唯一判定入口，必须同时满足：

- 发现窗口已完整走完 3 轮（1.5s/轮，共 4.5s），避免第一台电视先到就抢先连、第二台晚到被忽略；
- 恰好 **1 台在线**（离线设备不计），且协议能力可用；
- 指纹命中本机「上次成功投屏设备」记录，记录不超过 30 天；
- 用户没有手动切过入口、本轮没有自动尝试过、当前不在连接/投屏中。

“已信任”在发送端的落地定义是 **本机上次真正出过首帧的电视**，不是“上次尝试过”。接收端的 `TrustRegistry` 记录的是被允许的发送端，发送端读不到，因此不能用它做自动选中；只有首帧成功这一事实能证明这台电视确实可投。首帧出现时写 `last_cast_target`，失败/取消不写。电视端首次确认仍可能弹出，但按任务范围不计入 2 次决策。

两台在线时自动逻辑返回 `null`，列表优先，扫码入口让位；这直接锁死 AC-02 “两台电视同时在线必须列表选择，不得自动连接”。

## 03 扫码与回退

- **CAMERA 权限**：T09180 起 `QrScanActivity` 在真正进入扫码页时申请 `CAMERA` 权限，页面内 `SurfaceView` 预览并连续对焦（优先 `FOCUS_MODE_CONTINUOUS_PICTURE`/`CONTINUOUS_VIDEO`，仅支持 `AUTO` 时每 1.5s 重对焦）；不再使用系统相机 `ACTION_IMAGE_CAPTURE`、`FileProvider` 与临时照片。Manifest 声明 `CAMERA` 权限并保留 `uses-feature camera required=false`。
- **无相机/无相机权限/打开失败**：不显示进入扫码页或提示原因后自动切回投屏码，不扣决策。
- **实时识别**：相机预览帧 Y 平面每 120ms 交后台线程做 ZXing 四向解码（`TRY_HARDER`），识别到非 AirMirror 二维码只在扫码页提示并继续识别；必须解析出 host、port 才能返回成功，否则回落投屏码并提示“二维码不完整”。
- **扫码成功**：`connectTo(target, link.token)` 复用既有连接链路，一次性令牌只存在内存；连接中显示设备名，失败按既有 `ErrorNotice` 回错误态。
- **扫码失败/令牌被拒**：自动切到投屏码，不额外扣一次决策；`codeRotationNotice` 命中时同样自动露出码输入框。
- **取消扫码**：不是失败，保持扫码入口并重置本次预算，用户可重试。

### 03.1 T09180 设备发现补充

- 发送端在原有 NSD（`_airmirror._tcp.`）与私有 UDP 探测之外新增 SSDP/UPnP 发现：`SsdpDiscovery` 解析 M-SEARCH 应答与 NOTIFY alive/byebye，`SsdpBrowser` 周期发送 M-SEARCH、获取 `WifiManager.MulticastLock`、按 USN 指纹上报 `DLNA` 协议设备并异步读取 `description.xml` friendlyName。
- 仅 MediaRenderer / DigitalMediaRenderer / AVTransport 进入列表；`SERVER` 含 `AirMirror/` 或同机地址的接收端广播会被过滤，避免与 NSD 结果重复。
- 仅支持 DLNA 的设备只展示“推送视频”动作，不提供会连错端口的“镜像屏幕”。

## 04 状态机与决策计数

| 入口/动作 | 决策数 | 状态迁移 |
| --- | --- | --- |
| 唯一在线上次设备，4.5s 稳定窗后 | 0 | `DISCOVERING -> AUTO_CONNECTING` |
| 扫码 | 1 | `SCAN -> SCANNING -> CONNECTING` |
| 扫码失败/无相机/令牌失效 | 0（自动回退） | `SCANNING -> CODE_ENTRY` |
| 手动“改用投屏码” | 1 | `SCAN -> CODE_ENTRY` |
| 返回扫码/再次切换入口 | 1（新回合，不累计） | `CODE_ENTRY -> SCAN` |
| 在线设备列表展开 | 1 | `DEVICE_LIST -> EXPANDED` |
| 选择“镜像屏幕” | 1（累计 2） | `EXPANDED -> CONNECTING` |
| 输入/提交投屏码 | 0（执行） | `CODE_ENTRY -> CONNECTING` |

`TwoStepCastPolicy.Budget` 保留 `MAX_DECISIONS = 2` 作为两步目标口径：`take()` 仍可判定本轮余量，页面改调用只记录不拦截的 `recordStep()`。`SenderActivity` 在扫码/投屏码入口切换、返回扫码、进入/取消扫码、换选/收起设备、失败或重新发起连接时都会重置计数；入口切换与重试属于可逆导航，不消耗全页累计预算，也不会出现“本次投屏已用 2 步”的阻断提示，用户可反复切换与重试。自动连接失败不重试，回到列表让用户决定，避免后台反复抢投。

`推送视频` 当前只有替代路径提示，不发起任何会话：点击后不记录步骤、不收起展开动作区，用户可直接改点同一张卡片的 `镜像屏幕`，避免一次失败提示就把本轮操作卡住。

## 05 代码改动

- `app/src/main/java/io/github/wangnan05563/airmirror/ui/TwoStepCastPolicy.kt`：入口优先级、自动选中纯判定、2 次预算。
- `app/src/main/java/io/github/wangnan05563/airmirror/ui/QrScanActivity.kt`：Camera1 实时预览、连续对焦、定时重对焦、异步逐帧解码、权限与异常回退。
- `app/src/main/java/io/github/wangnan05563/airmirror/ui/QrDecoder.kt`：Y 平面 ZXing 二维码解码与相机硬件判断。
- `app/src/main/java/io/github/wangnan05563/airmirror/dlna/SsdpDiscovery.kt`：SSDP/UPnP 解析与发送端设备浏览。
- `app/src/main/java/io/github/wangnan05563/airmirror/pairing/LastCastTarget.kt`：上次成功设备记录编解码、30 天有效期、损坏容错。
- `app/src/main/java/io/github/wangnan05563/airmirror/pairing/DeviceStore.kt`：持久化 `last_cast_target`。
- `app/src/main/java/io/github/wangnan05563/airmirror/ui/SenderActivity.kt`：扫码/投屏码入口面板、4.5s 自动选中、首帧写成功记录、扫码回退、步骤计数（可反复切换/重试不阻断）、取消/失败清理。
- `app/src/main/java/io/github/wangnan05563/airmirror/ui/A11yCopy.kt`：扫码/改用投屏码/返回扫码/识别失败读屏文案。
- `app/src/main/AndroidManifest.xml`：声明 `CAMERA` 权限、`QrScanActivity` 与 `uses-feature camera required=false`；移除旧 `FileProvider`/`IMAGE_CAPTURE` 查询。

## 06 验证

- `TwoStepCastPolicyTest` 10 项：唯一/多台/未信任/过期/未稳定/用户已动手/能力不支持/入口让位/预算上限/记录步骤不阻断。
- `LastCastTargetTest` 3 项：往返、损坏、30 天与时钟回拨。
- `QrDecoderTest` 3 项：Y 平面识别、90/180/270 旋转、空帧/无效尺寸返回 null。
- `SsdpDiscoveryTest` 5 项：极光盒子应答解析、非渲染器/AirMirror 自身过滤、NOTIFY alive/byebye、description.xml 名称解析、M-SEARCH 头。
- `SenderTwoStepUiTest` 10 项：默认扫码、扫码失败切投屏码、自动选中接线/首帧记录、CAMERA 权限与扫码页注册、入口反复切换/连续重试扫码、步骤计数耗尽后仍可切换设备。
- 既有守卫：`AccessibilityManifestTest` 12 项（Sender 点击接线点 11→16）、`EmptyDiagnosisGuardTest` 4 项、`CompactPagesRenderTest` 5 项、`CodeInputGuardTest`（换码提示改为先取 `rotation` 再回落）、`ThemeTokenGuardTest`（聚焦延迟改用 `Theme.DURATION_FOCUS_MS`）、`LogHygieneTest`（只放行 `MediaStore` 系统相机 action/`EXTRA_OUTPUT`，公共媒体库读写仍为 0）。
- 证据图：`docs/assets/two-step-cast-20261123/two-step-scan-360dp-20261123.png`、`two-step-code-360dp-20261123.png`。T06104 的 `sender-empty-360dp` 与 `sender-loading-360dp-cancel` 由同一 UI 测试刷新：空态新增无相机切换说明，加载态隐藏入口面板，属于本次入口改造的连带变化，用同一分支回归。

现场未覆盖：真实相机预览/对焦兼容性、真机扫码到首帧的 ≤15s、电视端首次确认 ≤5s、自动选中到首帧 ≤10s、局域网极光盒子 SSDP 实测，统一留现场复验。JVM 证据只能证明入口状态机、Y 平面解码、SSDP 解析链路与页面布局，不能替代摄像头/局域网盒子实测。

## 07 边界与后续

- 不含 TV 确认交互：发送端按 PRD 假设电视端自行完成首次确认，T06105 不实现 TV 弹窗/PIN。
- 自动选中使用 4.5s 完整发现窗，牺牲一点启动速度换取“不投错电视”；如果现场实测首帧超过 10s，优先调 `AUTO_SETTLE_MS` 与探测轮次，不建议缩短到一轮。
- 扫码改为实时预览后不再落地临时照片；不做相册选择与二维码图片导入。
- 下一步：T06106 空态网络检测，可复用本次的 `ErrorStateCard`/`LoadingStateCard` 与回退状态。
