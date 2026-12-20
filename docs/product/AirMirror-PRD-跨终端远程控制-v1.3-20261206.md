# AirMirror 三期远程控制能力 PRD v1.3

| 项 | 内容 |
| --- | --- |
| 文档版本 | v1.3（CrossDesk 调研与交互 Demo 修订稿） |
| 日期 | 2026-12-06 |
| 项目 | AirMirror 三期（`afe29f1b-d4a9-4eb5-9b4e-e1d3136df58a`） |
| 上游文档 | 跨终端远程控制 PRD v1.2、T06355 可行性评估、v2.0 性能与发布约束 |
| 调研对象 | CrossDesk / MiniRTC、RustDesk、ToDesk、向日葵 |
| 交互交付 | `docs/demo/remote_control_demo.html` |
| 文档性质 | 需求定义、技术路线与验收依据；不代表功能已经实现或通过实机验收 |
| 核心决策 | **AMRC 首发、A2P 先行、P2A 阶段二必做；CrossDesk 作为弱网与跨网演进参考，不在三期重写现有链路** |

---

## 0. 执行摘要

AirMirror 当前已经具备 PC→Android 的视频、音频、加密会话与双向 `CONTROL` 帧，但缺少控制授权、输入事件模型、坐标映射和被控端注入。三期首先交付 A2P（Android 控制 PC），让手机或平板成为 PC 的无线触控屏；随后交付 P2A（PC 控制 Android），以 Android→PC 反向视频、MediaProjection 和 AccessibilityService 为前置条件。

CrossDesk 的官方源码证明，采集渲染、业务协议与 MiniRTC 传输分层，以及 ICE 选择 P2P/TURN、SRTP、可靠/非可靠数据流、多显示器流 ID 和文件任务管理，都是可落地的工程方案。[cite:1][cite:2][cite:3] 但 AirMirror 三期仍聚焦同一局域网内、已建立投屏会话后的控制，不引入账号、无人值守或公网中继。WebRTC/ICE/SRTP 仅进入后续技术预研，不与 AMRC 双栈并行上线。

本版同时明确四项产品底线：

1. **先看见，再控制**：P2A 没有反向视频时不得开放“盲控”。
2. **授权在被控端**：A2P 在 PC 授权，P2A 在 Android 授权；已信任设备也不自动放行。
3. **默认只读**：观看、控制、文件、剪贴板分别授权；访客、明文和老版本会话始终只读。
4. **失败可恢复**：控制失败不中断投屏；断线可恢复观看，但不自动恢复控制。

---

## 1. 背景与现状

### 1.1 当前能力

- Android 手机/PC 发送端，Android TV、盒子和手机接收端。
- 私有 AMRC TCP 协议，固定 20 字节帧头，双向 `CONTROL` 帧。
- AES 端到端加密、投屏码、信任设备与 PIN 校验。
- PC→Android 的 H.264 视频、AAC 音频，以及暂停、恢复、接管和同步等会话控制。
- 协议预留 `TOUCH_INPUT`，但生产握手未声明，尚无完整输入编解码、坐标映射和注入实现。
- PC 已使用 `java.awt.Robot` 截屏，Android 尚无用于远程注入的 AccessibilityService。

### 1.2 核心痛点

| 场景 | 当前问题 | 三期目标 |
| --- | --- | --- |
| 会议演示 | 手机能看 PC，却只能走回电脑翻页 | 手机直接点击、拖拽、滚动 |
| 家庭观影 | 投屏后仍需 PC 或电视遥控器操作 | 手机成为可见、可停止的遥控器 |
| 远程协助 | 口头指导难以定位按钮 | PC 看见 Android 后再进行授权操作 |
| 弱网使用 | 用户无法区分“画面卡”与“控制失效” | 媒体质量与控制状态分别显示 |
| 安全信任 | 控制类能力容易让用户担心被静默操作 | 默认只读、逐会话授权、双端可见、随时停止 |

### 1.3 产品边界

本文的“远程控制”是**同一局域网内、已建立安全投屏会话后的增强能力**。不包含公网远控、无人值守、root/ADB/Shizuku、隐藏控制、DRM 绕过、账号体系，也不重构 DLNA、浏览器上传等非相关模块。

---

## 2. 调研与竞品分析

### 2.1 调研方法与证据边界

- 时间口径：2026-12-06 可访问的官方资料。
- CrossDesk 核对了默认 `dev` 分支、MiniRTC、连接文档和采集/输入/文件源码；“已实装”只表示存在官方文档或源码证据，不代表所有 Release 均已包含。
- 商业产品只引用官网、官方帮助中心公开能力，不推断其未公开的内部协议。
- 未找到独立安全审计或统一环境下的竞品时延数据，因此本文不引用竞品量化性能作为 AirMirror 指标依据。
- 所有性能数值均为 AirMirror 的产品目标，不是调研观测值。

### 2.2 CrossDesk 架构与实装能力

| 维度 | 官方证据 | 对 AirMirror 的意义 |
| --- | --- | --- |
| 分层 | CrossDesk 负责采集、渲染与业务协议，MiniRTC 负责编解码和传输。[cite:1][cite:2] | 保持采集、会话、控制与传输模块边界，避免 UI 直接操作 socket |
| 连接 | ID 模式以 WSS 转发 SDP/ICE，媒体由 ICE 选择 P2P 或 TURN；IP 直连使用 TLS 认证和 UDP/DTLS/SRTP。[cite:1][cite:4] | 信令与媒体分离是后续跨网演进依据，不改变三期 LAN AMRC 路线 |
| 弱网 | MiniRTC 提供 ICE/STUN、TURN UDP/TCP、RTP/RTCP、SRTP、NACK、带宽估计和拥塞控制。[cite:2] | 后续预研重点应是重传、码率自适应与拥塞控制，而非只换编码器 |
| 数据通道 | 提供可靠和非可靠数据流，浏览器互通依赖 libdatachannel 路径。[cite:2] | 输入控制应优先可靠有序；媒体可按弱网策略丢弃过期帧 |
| 屏幕采集 | Windows DXGI/WGC/GDI，macOS ScreenCaptureKit，Linux X11/DRM/Wayland PipeWire/Portal。[cite:3] | 跨平台采集必须按平台能力矩阵交付，不能承诺单一 API 全覆盖 |
| 编码 | H.264/H.265/AV1、Opus，以及多平台硬编解和软件回退。[cite:1][cite:2] | 保留 H.264 首发兼容，硬解能力由握手协商，不强制 AV1 |
| 输入 | 键鼠经数据通道传输，Windows 使用 `SendInput`，并处理桌面绑定、锁屏和 UAC 限制。[cite:3] | PC 注入必须串行、可释放，并在安全桌面立即停止 |
| 安全 | ID 登录使用 Ed25519 挑战签名，目标密码与可选可信设备共同授权；官方同时提示部分原生 ID 会话可能未加密或仅部分加密。[cite:1][cite:4] | UI 必须展示真实加密状态，不能把“已连接”写成“已加密” |
| 文件与多屏 | 支持双栏文件/文件夹双向传输、拖放、ACK、取消，以及独立显示器流 ID。[cite:1][cite:5] | 文件任务与多显示器采用独立会话对象，不能塞进点击事件协议 |

### 2.3 同类产品对比

| 产品 | 连接与授权 | 控制与扩展 | 可借鉴点 | 不直接照搬的原因 |
| --- | --- | --- | --- | --- |
| CrossDesk | ID 或 IP 直连；密码、挑战签名、可选可信设备。[cite:1][cite:4] | 键鼠、文件、多显示器、浏览器互通。[cite:1][cite:5] | 传输分层、可靠数据流、连接/加密状态可见 | 三期不引入完整 WebRTC/TURN 体系，也不复制代码 |
| RustDesk | `hbbs` 注册寻址和打洞，失败后 `hbbr` 中继；一次性密码与访问权限。[cite:6] | 自托管、文件传输、多显示器、移动端控制。[cite:6] | 默认安全、权限入口、直连/中继状态表达 | AirMirror 不建设账号与中继运营体系 |
| ToDesk | 设备代码+密码、被控同意、设备列表或同账号免密。[cite:7] | 多屏、观看模式、多标签、文件中心、拖放、移动端手势。[cite:7] | 连接步骤短、会话工具栏、临时密码与安全设置 | 内部协议未公开，不据此作技术选型；不引入账号依赖 |
| 向日葵 | 识别码协助；无验证码时需被控接受；无人值守偏账号设备列表。[cite:8] | 分项限制键鼠/剪贴板/文件，多屏、隐私屏、企业审计。[cite:8] | 观看/控制/文件分权，协助场景的被控确认 | 企业屏幕墙和账号体系超出三期范围 |

### 2.4 调研结论

1. 低延迟来自采集、编码、传输、渲染和输入注入的全链路预算，不能只以编码格式判断。
2. 远程控制必须同时提供“看、控、停、查”四种能力；只有输入注入不构成完整产品。
3. 文件、剪贴板和多显示器需要独立权限及状态，不应随控制授权自动开放。
4. AirMirror 的差异化仍是**无账号、局域网优先、投屏与控制一体、TV 友好**，不是复制通用远程桌面。

---

## 3. 用户故事与需求范围

### 3.1 用户故事

| ID | 用户故事 | 验收结果 |
| --- | --- | --- |
| US-01 | 作为演示者，我希望用平板点击 PC 画面中的按钮 | 授权后点按、拖拽和滚动在 PC 生效 |
| US-02 | 作为 PC 用户，我希望知道谁正在控制并能立即停止 | 授权弹窗说明来源和范围，控制中常驻标识，停止后释放输入 |
| US-03 | 作为协助者，我希望在 PC 上看见并操作 Android | Android 同意录屏和控制后，PC 显示画面并可执行手势/导航 |
| US-04 | 作为 Android 用户，我希望锁屏或撤销权限后立即停止 | 1 秒内停止注入并释放手势，解锁后不自动恢复 |
| US-05 | 作为弱网用户，我希望知道当前是观看、控制还是重连 | 媒体质量与控制状态分开显示，恢复后不自动重控 |
| US-06 | 作为隐私敏感用户，我希望只开放观看而不开放文件和剪贴板 | 权限独立，默认只读，未授权能力不可调用 |

### 3.2 版本范围

| 版本 | 必做范围 | 明确不做 |
| --- | --- | --- |
| v2.1-beta | A2P 能力协商、PC 授权、点击/拖拽/长按右键/滚动、坐标映射、双端标识、诊断 | 文本、文件、剪贴板、多显示器、公网 |
| v2.2-beta | P2A 反向视频、Android 权限向导、PC 远程 Android 工作区、Back/Home/Recents、双向互斥 | 文本/IME、无人值守、安全窗口注入 |
| v2.3 | 文本/键盘、多显示器、文件任务、剪贴板、控制 HUD、更多平台 | 群控、浏览器控制另立评审 |
| 后续预研 | WebRTC/ICE/SRTP、拥塞控制、跨网与中继安全模型 | 未评审前不进入稳定版承诺 |

---

## 4. 目标架构与数据流

### 4.1 技术路线决策

采用 **AMRC 首发、WebRTC 演进**：

- 近期复用现有 TCP 全双工连接、加密握手、`VIDEO/AUDIO/CONTROL` 帧与重连机制。
- 不新增帧类型，不并行维护 AMRC/WebRTC 两套生产会话。
- 控制面与媒体面逻辑分离：控制事件可靠、有序、可确认；媒体允许按现有策略丢帧。
- CrossDesk 的 ICE、SRTP、NACK、带宽估计和拥塞控制作为后续预研清单，先形成能力矩阵和实验报告再决定是否引入。[cite:2]

### 4.2 A2P 数据流

```text
PC 被控端                                             Android 控制端
ScreenCapture → H.264 编码 ───── VIDEO ───────────→ 解码渲染 → 视频内容矩形
AudioSender  → AAC 编码 ─────── AUDIO ───────────→ 音频播放
ControlRouter ←──── CONTROL(control_request) ─────── 控制入口
ControlRouter ───── CONTROL(control_result) ───────→ 等待授权状态
PcInputInjector ←── CONTROL(input, seq, x/y) ─────── TouchOverlay
     │                                                   │
     ├─ 校验会话、方向、requestId、nonce、seq              └─ 归一化坐标/手势状态机
     └─ 串行注入；停止/异常时 releaseAll()
```

关键约束：复用同一 AMRC TCP，不新增 Android 权限；视频方向保持 PC→Android；PC 只在 `ACTIVE` 状态注入。

### 4.3 P2A 数据流

```text
Android 被控端                                          PC 控制端
MediaProjection → MediaCodec ───── VIDEO ───────────→ PcRemoteReceiver → 解码渲染
AccessibilityService ←── CONTROL(input/global) ─────── RemoteAndroidWindow
     │                                                   │
     ├─ dispatchGesture / performGlobalAction             └─ 鼠标、滚轮、Back/Home/Recents
     └─ 权限撤销/锁屏/停止 → release + control_stop
```

P2A 入口必须同时满足：反向视频可用、API 24+、MediaProjection 已授权、前台服务可用、AccessibilityService 已连接、安全会话已建立。任一条件失效即回到只读或停止状态。

### 4.4 控制状态机

```text
IDLE → REQUESTED → GRANTED → ACTIVE → STOPPED
           │            │         └→ ERROR → STOPPED
           │            └→ ERROR
           ├→ DENIED → IDLE
           └→ TIMEOUT → IDLE

RECONNECTING：由连接层触发；先停止控制并释放输入，媒体恢复后回到 IDLE。
```

- `requestId` 在会话内唯一，`nonce` 由被控端生成且一次性使用。
- 同会话同方向仅一个控制器；A2P/P2A 不得同时 `ACTIVE`。
- 旧 `requestId+nonce` 不得复用；重连、换向和权限撤销后必须重新授权。

### 4.5 输入与坐标

- 复用 `CONTROL`，新增 `control_request/control_result/control_stop/input/input_stats`。
- 载荷使用严格白名单 `k=v`、UTF-8 百分号转义和长度上限；未知键、重复键、非法转义整帧拒绝。
- `seq` 单调递增，重复或倒退事件丢弃；限流时优先保留 down/up，避免卡键。
- 坐标使用相对视频内容矩形的 `[0,1]` 归一化值，不包含黑边、工具栏或系统栏。
- A2P 映射到 PC 主显示器；P2A 映射到 Android 主显示；目标误差不超过 2px。

---

## 5. 功能需求

| ID | 功能 | 版本 | 需求与通过标准 |
| --- | --- | --- | --- |
| FR-01 | 能力协商 | v2.1 | `CONTROL_A2P/CONTROL_P2A` 为唯一门禁；老端和 `TOUCH_INPUT` 单声明端只读 |
| FR-02 | 被控授权 | v2.1 | 展示设备、来源、范围和 30 秒倒计时；默认拒绝；结果绑定 requestId+nonce |
| FR-03 | 防刷防重放 | v2.1 | 60 秒最多 3 次请求；拒绝冷却；重复 nonce、旧 requestId 和倒退 seq 零注入 |
| FR-04 | A2P 手势 | v2.1 | 单击、拖拽、500ms 长按右键、双指滚动；内容矩形外不注入 |
| FR-05 | PC 注入 | v2.1 | `Robot` 串行执行；停止、断线、UAC、锁屏后 1 秒内释放全部按键 |
| FR-06 | A2P 控制 UI | v2.2 | 默认直接触控；顶部控制状态常驻；右下常驻左键/滚轮/右键鼠标条与快捷操作面板；停止按钮始终可达 |
| FR-07 | PC 被控 UI | v2.1 | 总开关默认关闭；授权在 PC；控制中置顶标识和托盘停止入口 |
| FR-08 | P2A 反向视频 | v2.2 | 默认 720p30，能力允许时 1080p30；旋转可见；安全窗口黑屏；无反向视频不开放控制 |
| FR-09 | Android 权限生命周期 | v2.2 | MediaProjection 每次会话重新授权；Android 14 前台服务通知可见；撤销即停止 |
| FR-10 | P2A 注入 | v2.2 | API 24+；不读窗口节点；`dispatchGesture` 失败最多重试 1 次；不申请 INJECT_EVENTS |
| FR-11 | PC 远程 Android 工作区 | v2.2 | 设备、连接、视频和工具条完整；PC 只显示“等待 Android 授权”，不得代替确认 |
| FR-12 | 双向互斥 | v2.2 | 反向请求返回方向冲突，同向第二请求返回 busy；换向必须停止并重新授权 |
| FR-13 | 断线与弱网 | v2.1 | 媒体降级不伪造控制成功；断线先停控；重连恢复观看但不恢复控制 |
| FR-14 | 诊断 | v2.1 | 记录请求、授权、注入、失败、停止和延迟；错误文案包含原因与下一步 |
| FR-15 | 多显示器 | v2.3 | 独立 displayId 与视频流；切换前重新计算内容矩形；不继承旧坐标 |
| FR-16 | 文件任务 | v2.3 | 独立授权、双栏目录、进度、ACK、取消和失败原因；控制授权不隐含文件权限 |
| FR-17 | 文本与剪贴板 | v2.3 | 默认关闭、独立授权、长度与频率限制；日志不记录文本内容 |
| FR-18 | 连接与加密状态 | v2.1 | 分别展示连接、加密、媒体和控制状态；任何状态下不得把未加密标为安全 |

---

## 6. 安全、权限与审计

### 6.1 权限模型

| 权限 | 默认值 | 授权位置 | 会话结束动作 |
| --- | --- | --- | --- |
| 观看屏幕 | 按现有投屏授权 | 当前被投屏端 | 停止解码与渲染 |
| 控制键鼠/手势 | 拒绝 | A2P 在 PC，P2A 在 Android | 释放按键、手势和队列 |
| 文件访问 | 拒绝 | 被访问文件的一端 | 取消任务、关闭句柄、清理临时文件 |
| 剪贴板 | 拒绝 | 发送剪贴板内容的一端 | 清空会话缓存，不读取系统剪贴板 |

### 6.2 强制安全门

1. 仅安全加密会话可申请控制；明文类型帧不得注入加密会话。
2. 访客 token、一次性访客会话和跨网信令访客均只读；P2P 场景由双端本地硬拒绝。
3. 跨网信令只使用既有 8 字节哈希投屏码，不增加原始码明文传输。
4. 控制授权不读取窗口文本、文件、剪贴板；P2A `canRetrieveWindowContent=false`。
5. PC 不绕过 UAC，Android 不绕过锁屏、安全窗口或 DRM。
6. 所有网络发送在后台线程执行；停止、授权和输入控制帧发送后按既有控制帧规则及时 flush。
7. 会话停止沿用半关闭与资源收口，避免直接 close 导致停止帧丢失。

### 6.3 审计与隐私

- 本地保留会话 ID、方向、开始/结束、事件计数、拒绝原因和错误码，默认保留 7 天且不超过 10MB。
- 不记录坐标轨迹、文本、文件内容、窗口节点、原始投屏码和完整 IP。
- 诊断导出沿用现有脱敏规则，不上传云端。
- 安全事件至少覆盖：未授权输入、旧 nonce、重复 seq、权限撤销、锁屏停止和方向冲突。

---

## 7. UI 与交互规范

### 7.1 视觉方向

远程控制工作区采用干净、明亮的商务扁平风格：页面背景 `#F4F6FA`，卡片 `#FFFFFF`，主色 `#2563EB`，正文 `#172033`，次级文字 `#64748B`，边框 `#E2E8F0`。卡片圆角统一 16px，按钮圆角 10px，使用浅阴影和细分隔线，不使用大面积浓重色块。视频内容区域可保持深色，以保证画面边界清晰。

- 字体：系统字体；正文 14–16px，标题 20–28px，辅助信息不小于 12px。
- 触控目标：移动端至少 48dp，桌面端至少 36px；键盘焦点清晰可见。
- 状态不得只依赖颜色，必须同时提供文字或图标。
- 动效使用 120/200/320ms 三档，并尊重“减少动态效果”。

### 7.2 会话布局

```text
┌──────────────────────────────────────────────────────────────┐
│ 设备名  方向徽标  加密状态  网络状态       [停止] [结束会话] │
├──────────────────────────────────────────────────────────────┤
│                                                              │
│                     远程画面内容矩形                         │
│          点击反馈 / 等待授权 / 重连状态覆盖层                │
│                                                              │
├──────────────────────────────────────────────────────────────┤
│ [控制] [显示器] [画质] [手势] [文件 P1] [更多]               │
└──────────────────────────────────────────────────────────────┘
```

### 7.3 工具栏规则

- 未控制时主操作是“请求控制”；控制中主操作变为“停止控制”。
- A2P 默认直接触控；参考 CrossDesk 交互，控制中右下角常驻「鼠标左键 / 滚轮 / 右键」悬浮条（轻点点击、按住拖动、滚轮滑动），底栏提供快捷操作入口，把复杂键盘组合收敛到 2×3 卡片面板（常用/按键/方向/系统）及「文本输入 / 发送剪贴板」，协议仅接受白名单组合键。
- 首页「最近连接」展示最近 3 台设备（本地加密保存），点击卡片可一键发起直连并复用原有局域网发现与授权。
- P2A 提供 Back/Home/Recents；文本键盘在 v2.3 前不显示。
- 多显示器、文件和剪贴板只在版本能力满足时出现；不可用时说明原因，不显示可点击的假入口。
- 工具栏可自动隐藏，但控制状态、停止和断线提示不得自动消失。

### 7.4 核心状态与文案

| 状态 | 主文案 | 主操作 | 约束 |
| --- | --- | --- | --- |
| 未连接 | 选择设备以开始远程会话 | 连接 | 不展示控制工具 |
| 连接中 | 正在建立安全连接 | 取消 | 显示当前阶段，不伪造进度百分比 |
| 等待授权 | 等待被控端确认 | 取消请求 | 30 秒默认拒绝 |
| 只读 | 已连接，当前仅观看 | 请求控制 | 不注入输入 |
| 控制中 | 正在控制此设备 | 停止控制 | 双端常驻标识 |
| 弱网 | 网络质量下降，画面已降级 | 查看详情 | 控制状态单独显示 |
| 重连中 | 连接中断，正在恢复画面 | 结束会话 | 已停止控制，不自动重控 |
| 已拒绝 | 被控端拒绝了控制请求 | 知道了 | 遵守冷却，不反复弹窗 |
| 权限失效 | 权限已撤销，控制已停止 | 重新检查权限 | 必须重新授权 |
| 已结束 | 会话已结束 | 返回设备 | 清理临时状态 |

### 7.5 Demo 交互映射

`remote_control_demo.html` 必须覆盖：设备连接、被控授权、允许/拒绝、只读/控制切换、模拟点击反馈、显示器切换、画质切换、弱网、重连、停止控制和结束会话。文件与剪贴板作为 v2.3 权限说明展示，不伪装成已实现的真实文件访问。

---

## 8. 非功能需求

| ID | 指标 | 目标 | 测量口径 |
| --- | --- | --- | --- |
| NFR-01 | A2P 控制指令 P95 | ≤100ms | Android 发送→PC 注入完成，LAN，至少 300 个样本 |
| NFR-02 | P2A 控制指令 P95 | ≤100ms | PC 发送→Android 注入完成，LAN，至少 300 个样本 |
| NFR-03 | 首次输入生效 | ≤2 秒 | 控制授权完成→第一次点击注入完成 |
| NFR-04 | P2A 首帧中位数 | ≤3 秒（beta） | 发起反向视频→PC 首帧，720p/1080p 各 10 次 |
| NFR-05 | 停止生效 | ≤1 秒 | 停止/断线/锁屏/权限撤销→全部输入释放 |
| NFR-06 | 注入成功率 | ≥99% | 成功注入/合法接收事件 |
| NFR-07 | 稳定性 | 30 分钟无卡键、卡手势、漂移或崩溃 | 60Hz 合法事件，控制开关各执行 10 次 |
| NFR-08 | 资源增量 | PC CPU 增量≤3%，双端内存各≤10MB | 控制开关 A/B，相同媒体参数 |
| NFR-09 | 媒体不回归 | 控制不降低既有帧率、首帧和丢帧基线 | 同设备同网络 A/B |
| NFR-10 | 安全 | 未授权、访客、明文、旧请求均为 0 注入 | 自动化负面用例与审计计数 |
| NFR-11 | 可访问性 | 核心流程键盘/读屏可完成，200% 字体不截断 | Android、PC 核心页实测 |
| NFR-12 | Demo 离线性 | 断网打开无外部请求，核心流程无脚本错误 | 浏览器离线模式与控制台检查 |

> 上述数值是验收目标，不是当前实测结果。任何设备未执行的矩阵项必须标为“待环境验证”。

---

## 9. 错误处理与诊断

### 9.1 错误分类

| 分类 | 示例错误码 | 用户动作 |
| --- | --- | --- |
| 能力不支持 | `unsupported`、`control_disabled` | 升级客户端或保持只读 |
| 授权失败 | `denied`、`grant_timeout`、`stale_request`、`rate_limited` | 等待冷却后重新请求 |
| 安全拒绝 | `insecure_session`、`guest_forbidden` | 使用安全、非访客会话 |
| 会话冲突 | `control_busy`、`control_direction_conflict` | 停止当前控制后重新请求 |
| 输入异常 | `bad_payload`、`bad_event`、`injection_failed` | 保持投屏并查看诊断 |
| 桌面限制 | `desktop_locked`、`coordinate_out_of_bounds` | 解锁或调整窗口后重试 |
| Android 权限 | `projection_denied`、`projection_revoked`、`accessibility_revoked`、`foreground_service_denied` | 重新完成权限向导 |
| 连接状态 | `session_ended` | 返回设备或重新连接 |

### 9.2 恢复原则

- 控制失败优先回到只读，不直接断开媒体会话。
- 重连期间冻结输入队列；恢复后丢弃旧队列，避免补发历史点击。
- 错误提示只显示原因和动作，不显示异常类名、堆栈、token 或完整网络地址。
- 诊断页能区分未授权、注入失败、权限撤销、桌面锁定和网络断开。

---

## 10. 验收标准

### 10.1 功能与负面用例

| ID | 验收项 | 通过线 |
| --- | --- | --- |
| AC-01 | 能力与兼容 | 新端显示对应控制入口；老端、API 22 P2A、仅遥控器 TV 控制器均正确只读 |
| AC-02 | 默认安全 | 总开关关闭、未授权、访客和明文会话均 0 注入 |
| AC-03 | 授权状态 | 允许、拒绝、30 秒超时、取消和冷却行为正确，授权只出现在被控端 |
| AC-04 | A2P 手势 | 四角/中心/边缘误差≤2px；拖拽、长按和滚动正确，无重复事件 |
| AC-05 | P2A 可见可控 | PC 看见 Android 后才能控制；旋转、切应用、Back/Home/Recents 正确 |
| AC-06 | 停止释放 | 用户停止、断线、锁屏、权限撤销和进程退出后 1 秒内释放 |
| AC-07 | 双向互斥 | 同向第二请求 busy，反向请求冲突，旧 requestId/nonce 拒绝 |
| AC-08 | 载荷安全 | 非法转义、重复/未知键、超长载荷、倒退 seq 均 0 注入且不断开投屏 |
| AC-09 | 弱网恢复 | 媒体降级有提示；重连后旧输入不补发，控制不自动恢复 |
| AC-10 | 权限独立 | 控制授权不能访问文件/剪贴板；文件取消和剪贴板关闭立即生效 |
| AC-11 | 多显示器 | 切换 displayId 后坐标重新映射，不向旧显示器继续注入 |
| AC-12 | 可访问性 | 读屏可完成请求、授权、控制和停止；焦点不丢失 |
| AC-13 | Demo 主流程 | 连接→授权→控制→弱网→重连→停止→结束全部可复现 |
| AC-14 | Demo 负面流程 | 拒绝、取消、权限说明和重连不自动控制均可复现 |

### 10.2 测试矩阵

| 环境 | 范围 | 当前证据要求 |
| --- | --- | --- |
| Win10 + Android API 34 模拟器 | A2P 全用例、性能、30 分钟稳定 | 实现后实测 |
| Win11 + 物理 Android 手机/平板 | A2P/P2A、旋转、高 DPI、权限 | 待环境验证 |
| Android API 24 | P2A 最小版本 | 待环境验证 |
| Android API 22 | P2A 只读降级 | 待环境验证 |
| Android TV/盒子 | P2A 被控、D-pad 授权、A2P 控制器只读降级 | 待环境验证 |
| 弱网/断网模拟 | 降级、重连、队列清理、重新授权 | 实现后实测 |
| 浏览器离线模式 | 单文件 Demo 无外部依赖、控制台无错误 | 本次交付可验证 |

---

## 11. 风险与依赖

| 风险 | 影响 | 应对 |
| --- | --- | --- |
| 首次投屏稳定性基线未收口 | 控制体验被首帧和断连拖累 | 控制保持 beta，独立记录控制指标，不掩盖既有问题 |
| `Robot` 无法处理 UAC/锁屏 | 部分桌面不可控 | 明确停止并提示，不尝试提权 |
| Android 权限被系统回收 | P2A 中断 | 生命周期监听、1 秒停止、重新向导和授权 |
| 坐标受黑边/旋转/系统栏影响 | 误点 | 统一内容矩形，旋转中丢弃事件，执行矩阵测试 |
| 双向控制形成回环 | 双光标和误操作 | 单方向 ACTIVE、单控制器、换向重授权 |
| 功能范围膨胀 | 首发延期与安全面扩大 | A2P/P2A/扩展能力分版本，文件和剪贴板独立评审 |
| WebRTC 双栈过早引入 | 协议、安全和测试成本倍增 | 三期只做 AMRC，跨网另行预研和评审 |
| 竞品许可证与宣传口径 | 合规和误导风险 | 只参考公开架构，不复制 GPL/AGPL 代码，不引用未证实性能 |

依赖包括现有 `TrustRegistry`、`PairingLink`、`MediaCipher`、`ReceiverSession.sendControl()`、PC 采集编码链路、Android MediaProjection/MediaCodec，以及 Win11、物理 Android 和 TV 测试环境。

---

## 12. 需求追溯

| 原始需求 | 功能需求 | 验收 |
| --- | --- | --- |
| 手机/平板控制 PC | FR-01～FR-07 | AC-01～AC-04、AC-06 |
| PC 看见并控制 Android | FR-08～FR-12 | AC-05～AC-07 |
| 默认安全、权限独立 | FR-02、FR-03、FR-16～FR-18 | AC-02、AC-07、AC-08、AC-10 |
| 弱网可解释、可恢复 | FR-13、FR-14 | AC-09 |
| 多显示器与文件扩展 | FR-15、FR-16 | AC-10、AC-11 |
| UI 升级与核心交互 | §7、Demo | AC-12～AC-14 |
| 性能与稳定性 | NFR-01～NFR-11 | 性能测试报告与设备矩阵 |

---

## 13. Sources

- [cite:1] CrossDesk 中文 README、构建与能力说明：<https://github.com/kunkundi/crossdesk/blob/dev/README_ZH.md>
- [cite:2] MiniRTC 官方 README：<https://github.com/kunkundi/minirtc/blob/dev/README_ZH.md>
- [cite:3] CrossDesk 采集与 Windows 输入源码：<https://github.com/kunkundi/crossdesk/tree/dev/apps/desktop/src/platform/windows/screen_capturer>；<https://github.com/kunkundi/crossdesk/tree/dev/apps/desktop/src/platform/macos/screen_capturer>；<https://github.com/kunkundi/crossdesk/tree/dev/apps/desktop/src/platform/linux/screen_capturer>；<https://github.com/kunkundi/crossdesk/blob/dev/apps/desktop/src/platform/windows/input/windows_input_injector.cpp>
- [cite:4] CrossDesk 连接架构、可信设备与加密边界：<https://github.com/kunkundi/crossdesk/blob/dev/docs/connection-architecture.md>；<https://github.com/kunkundi/crossdesk/blob/dev/docs/CONNECTIONS.md>
- [cite:5] CrossDesk 文件传输与显示器流源码：<https://github.com/kunkundi/crossdesk/blob/dev/apps/desktop/src/tools/file_transfer.h>；<https://github.com/kunkundi/crossdesk/blob/dev/libs/wire/include/display_stream_id.h>
- [cite:6] RustDesk 官方功能、安全、自托管与客户端文档：<https://github.com/rustdesk/doc.rustdesk.com/blob/master/content/_index.en.md>；<https://github.com/rustdesk/doc.rustdesk.com/blob/master/content/self-host/_index.en.md>；<https://github.com/rustdesk/doc.rustdesk.com/blob/master/content/client/_index.en.md>
- [cite:7] ToDesk 官方功能、连接与安全说明：<https://www.todesk.com/special.html>；<https://www.todesk.com/helpcenter/solo-290.html?v=3>；<https://www.todesk.com/mobile/#/special/special_securityguard>
- [cite:8] 向日葵官方使用手册与功能说明：<https://sunlogin.oray.com/news/10549.html>；<https://sunlogin.oray.com/product/feat>

### 变更记录

| 版本 | 日期 | 变更 |
| --- | --- | --- |
| v1.2 | 2026-11-26 | 双向控制、协议安全、P2A 生命周期与 UI 2.0 基线 |
| v1.3 | 2026-12-06 | 新增 CrossDesk/MiniRTC 源码调研、RustDesk/ToDesk/向日葵对比；确定 AMRC 首发路线；补齐权限模型、弱网恢复、文件/多屏扩展、商务浅色 UI 与离线 Demo 验收 |
| v1.3（修订） | 2026-12-21 | FR-06/§7.3 同步 CrossDesk 风格 A2P 鼠标条、快捷操作面板与首页最近连接一键直连 |

> 本文为需求与架构评审稿。除明确标记为当前能力的项目外，其余功能均为规划，不代表已经实现或验收。
