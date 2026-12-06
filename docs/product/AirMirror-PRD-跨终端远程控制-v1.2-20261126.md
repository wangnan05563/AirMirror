# AirMirror 跨终端远程控制 PRD v1.2（协议 / 安全修订 + UI 2.0）

| 项 | 内容 |
| --- | --- |
| 文档版本 | v1.2（协议 / 安全修订稿） |
| 日期 | 2026-11-26 |
| 项目 | AirMirror 三期（`afe29f1b-d4a9-4eb5-9b4e-e1d3136df58a`） |
| 上游输入 | v1.0 / v1.1 PRD、T06355 可行性评估、v1.1 全面评审报告 |
| 下游实施单 | A2P 新单（待审核）；T06405（原 P2A，阶段二需重定范围） |
| 竞品/设计基准 | GitHub 8 个同类产品；Apple HIG、Material 3、TeamViewer、AnyDesk、RustDesk、Moonlight、Google Home、Apple TV Remote、Spotify、Linear |
| 测试基线 | E 盘 AVD `airmirror_ui2` / `emulator-5556`，Android 14 / API 34，1920×1080@320dpi；release 003 |
| 文档性质 | 需求定义与架构建议；**不包含代码实现，不宣称功能已验收** |
| 结论 | **A2P 与 P2A 均为必做范围，分两阶段交付；v1.2 补齐能力门禁、载荷边界、授权防刷、P2A 生命周期与验收口径** |

---

## 0. 结论先行

1. **A2P、P2A 都要，不再二选一。** A2P（Android 控制 PC）先跑通闭环；P2A（PC 控制 Android）在阶段二补齐反向视频与 Android 无障碍注入。两者共享同一套控制协议、安全门和 UI 语言。
2. **A2P 仍是首发，因为现有链路已经闭环。** PC 画面已经在 Android 上显示，只缺 Android→PC 的输入回传与 PC 注入；预计 19–29 人日，不需要反向投屏、不需要 Android 无障碍。
3. **P2A 是阶段二必做，不是可选项。** 必须新增 Android→PC 反向视频、PC 接收端/解码器、Android AccessibilityService 与权限向导；T06355 估算 8–12 周，按本文拆分为 30–45 人日。
4. **整体 UI 2.0 不是换肤。** 参考 Apple HIG、Material 3 与 TeamViewer / AnyDesk / RustDesk / Moonlight / Google Home / Apple TV Remote / Spotify / Linear 等头部产品的**结构与交互规律**，重做设计系统、信息架构、核心页面、动效、无障碍和三端适配。
5. **双向控制必须互斥。** 同一会话同一时刻只能有一个控制方向；禁止“手机控电脑、电脑同时控手机”形成回环。切换方向必须停止当前控制，并在新的被控端重新授权。
6. **发布门仍受 T06402 约束。** T06129 首次投屏 18/20（90%）、首帧中位 12.56s，未达到 95% 发布门；A2P/P2A 都只能先作为 v2.1/v2.2 beta，不能拿来掩盖首次投屏问题。

**一句话定位：A2P 先把“手机/平板当 PC 无线触控屏”跑通；P2A 再把“PC 当 Android 的远程键盘鼠标”补齐；两向共用一套安全门与 UI 2.0。**

### v1.2 修订摘要（相对 v1.1）

| 修订项 | v1.1 问题 | v1.2 决策 |
| --- | --- | --- |
| 能力门禁 | `TOUCH_INPUT` 与 `CONTROL_A2P/P2A` 双轨，入口/授权不唯一 | `CONTROL_A2P` / `CONTROL_P2A` 为唯一门禁；`TOUCH_INPUT` 仅旧位兼容，不得授权控制 |
| 载荷边界 | `k=v` 未定转义、白名单、长度；`kind` 同名不同义 | 定义严格 `k=v` 白名单 + 百分号转义 + 最大长度；控制器类型改名 `controllerType` |
| 授权防刷 | 只有 30 秒超时，无 nonce/requestId/冷却 | 每会话 nonce；`control_result` 绑定 `requestId`；频率上限、拒绝冷却、重放失败 |
| 事件模型 | P2A 使用 `kind=global`，但未定义 | 新增 `kind=global` + `action=back/home/recents`；未知 kind 显式拒绝并计数 |
| P2A 生命周期 | 未定义后台/锁屏/MediaProjection/Android 14 前台服务 | 补齐授权、前台服务、通知、拒绝/撤销/进程被杀状态机与错误码 |
| P2P 安全 | 写“服务端拒绝访客”，与实际 P2P 不符 | 改为双端本地校验；guest/明文在 `AUTH_RESULT` 后硬拒绝 |
| A2P 隐私 | “不读窗口内容”与“能看到 PC 画面”口径冲突 | 新增数据可见性矩阵；授权文案区分“屏幕画面可见”与“不读取窗口对象/文件/剪贴板” |
| P2A 键盘 | “键盘”既是文本输入又是导航键，范围不清 | v2.2 首版只做 Back/Home/Recents 导航键；文本/IME P1 |
| A2P 中键/手势 | 中键 P0/P1 矛盾；工具条按钮替代手势 | MVP 不做中键；默认直接触控，工具条仅辅助；触控板模式 P1 |
| 单控制器/多显示器 | 只规定方向互斥，未规定同向多控制器/多屏 | 单会话单控制器；第二请求 busy；MVP 主显示器；多显示器 P1 |
| 验收 | 缺控制质量量化与负面安全用例 | 新增 nonce/防刷、载荷转义、UAC/锁屏、后台/锁屏 P2A、性能与设备矩阵 |
| 工量 | 分项 75–115，合计写 74–115 | 修正为 75–115，并标注 UI 分批 |

---

## 1. 背景与问题

### 1.1 现状

AirMirror 已有：

- Android 手机/PC 发送端，Android TV/盒子/手机接收端；
- 私有 AMRC TCP 协议，双向 `CONTROL` 帧，AES 端到端加密，投屏码/信任/PIN；
- PC→Android 的 H.264 视频、AAC 音频、暂停/恢复/接管/同步等会话控制；
- 协议层预留 `TOUCH_INPUT` 能力位，但生产握手没有声明，也没有输入事件编解码、坐标映射和注入端。

也就是说：**“门”留了，路没修。**

### 1.2 用户真实痛点

| 场景 | 现在怎么做 | 痛点 |
| --- | --- | --- |
| 会议室 | PC 投到电视，想翻页/暂停/切应用 | 要么走回电脑，要么找电视遥控器；电视遥控器在谁手里不确定 |
| 家庭客厅 | PC 投到电视看视频/照片 | 想暂停、快进、选片，得回电脑操作 |
| 手机看电脑 | PC 投到手机/平板，但只能看 | 手机明明有触摸屏，却不能点 PC 上的按钮 |
| 父母/同事求助 | 电话里说“点左上角” | 看不到对方屏幕，说不清；AirMirror 目前也不支持公网远控 |
| 展示/教学 | 讲师在平板看 PC 画面 | 平板只能当第二屏，不能当触控板/遥控器 |

### 1.3 为什么现在做

- T06355 已完成可行性评估，协议能力位、加密、信任、会话控制都可复用；
- T06129/T06402 暴露了首次投屏稳定性问题，但控制可以作为“会话建立后的增强能力”，与首帧问题解耦验收；
- GitHub 同类产品已经把“低延迟 + 键鼠/触控 + 多设备 + 剪贴板”验证成成熟方向，但消费级产品普遍要求 ADB/账号/云；AirMirror 的“无账号、局域网优先、TV 友好”仍有差异化空间。

### 1.4 产品边界

**“远程控制”在本文中指同一局域网内、已建立投屏会话后的控制，不是公网远控、不是无人值守远控、不是 root/ADB 调试。**

---

## 2. 调研方法与证据边界

### 2.1 方法

- GitHub REST API 取仓库快照（stars/forks/language/description），只用于量级参考，不按 star 排序下产品结论；
- 只读各仓库 README、LICENSE、开发文档中**明示**的能力与架构；
- 不抓取 issue 区做“用户普遍抱怨”的推断；
- 代码事实以 AirMirror 当前 HEAD `c4ca889`（v1.1 PRD + Demo v1 提交后）为准；
- 设备事实以 E 盘 AVD `emulator-5556` 实测为准。

### 2.2 当前代码事实（可复核）

| 事实 | 证据 |
| --- | --- |
| 帧头固定 20 字节，类型含 `CONTROL(5)` | `protocol-core/.../Protocol.kt` |
| `TOUCH_INPUT` 能力位已预留 | `protocol-core/.../Handshake.kt:13` |
| 生产握手未声明 `TOUCH_INPUT` | `ReceiverSession.kt:472`、`CaptureService.kt:1344`、`SenderEngine.kt:121` |
| `CONTROL` 现有 op 只有 pause/resume/takeover/takeover_result/sync/audio/audio_silent | `protocol-core/.../SessionControl.kt` |
| Android 清单无 AccessibilityService、无 `INJECT_EVENTS` | `app/src/main/AndroidManifest.xml` |
| PC `Robot` 目前只截屏，不注入 | `pc-client/.../ScreenCapture.kt` |
| 线上协议规范冻结，未知 type 必须断连 | `docs/protocol/AirMirror-协议-私有通道线协议-v1.md` §3 |

### 2.3 E 盘模拟器基线（2026-11-26 实测）

| 项 | 值 |
| --- | --- |
| 设备 | `emulator-5556`，`sdk_gphone64_x86_64` |
| Android | 14 / API 34 |
| 物理尺寸 | 1080×2340 |
| 当前 override | 1920×1080 |
| 已安装包 | `io.github.wangnan05563.airmirror`，`versionName=0.1.0-m0.20261126-003`，`versionCode=261126003` |
| `enabled_accessibility_services` | `null` |
| `dumpsys accessibility` | `Enabled services:{}`、`Bound services:{}`、`installedServiceCount=4` |
| 权限 | `dumpsys package` 无 `INJECT_EVENTS/ACCESSIBILITY/WRITE_SECURE_SETTINGS` |

> 结论：当前 APK 没有任何可用的无障碍注入端；`adb shell input keyevent` 能执行是 adb 的调试权限，不能当作普通 APK 的能力。

### 2.4 未完成项（诚实标注）

- 未实现输入事件编解码、坐标映射、PC 注入、Android 触控 UI；
- 未做 E AVD 上的控制链路实测（因为功能不存在）；
- 未做物理电视/盒子、Win11、真实手机/平板矩阵；
- 本文的工期是估算，不是承诺；最终以拆单估算为准。

---

## 3. GitHub 同款产品调研

### 3.1 竞品快照

| 仓库 | 定位 | 技术栈 | Stars / Forks（2026-11-26） | License | 控制路径 | 对 AirMirror 的启示 |
| --- | --- | --- | ---: | --- | --- | --- |
| `Genymobile/scrcpy` | Android→PC 镜像+控制 | C / SDL / FFmpeg | 155,773 / 14,290 | Apache-2.0 | ADB 推 server，`app_process` 以 shell 运行；video/audio/control 三 socket；`InputManager.injectInputEvent()` | 低延迟、首帧、键鼠/手柄、无账号无广告的标杆；但依赖 USB 调试，消费级不可照搬 |
| `barry-ran/QtScrcpy` | scrcpy 的桌面 GUI | C++ / Qt / OpenGL | 33,033 / 3,910 | Apache-2.0 | 复用 scrcpy core；Qt 异步；按键映射脚本；多设备/群控；文件/剪贴板 | 把“多设备、分组、按键映射、文件传输”产品化；桌面中心、信息密度高，不适合 TV |
| `rustdesk/rustdesk` | 跨平台远程桌面 | Rust / Flutter | 131,547 / 21,265 | AGPL-3.0 | `libs/scrap` 采集、`libs/enigo` 键鼠、`src/server` 音频/剪贴板/输入/视频；rendezvous + 直连/中继 | 自托管、直连/中继、文件传输、跨平台；AirMirror 不做账号/云，但可借鉴“会话授权/可见状态” |
| `deskflow/deskflow` | 软件 KVM（键鼠共享） | C++ / Qt | 31,739 / 5,201 | GPL-2.0（OpenSSL exception） | 一台电脑的键鼠跨屏控制 nearby computers；TLS 默认；剪贴板共享；**没有视频** | 证明“输入共享”本身是强需求；AirMirror 的差异是“输入 + 视频 + TV UI” |
| `KDE/kdeconnect-kde` | 手机↔电脑互联 | C++ / Qt / DBus | 4,197 / 325（Android 端 1,529 / 274） | GPL-2.0/3.0 | core + LinkProviders + Devices + NetworkPackets + Plugins；TLS；虚拟触控板、演示遥控、媒体控制、剪贴板、通知、文件 | **虚拟触控板 + 演示遥控**与本文 A2P MVP 最接近；插件化可增量扩展 |
| `SunshineStream/Sunshine` | 自托管游戏串流主机 | C++ | 43,932 / 2,456 | GPL-3.0 | 采集（DXGI/WGC/KMS/NvFBC/ScreenCaptureKit）+ 硬件编码（NVENC/AMF/QSV/VAAPI/VideoToolbox）；Web UI 配置/配对；手柄 | 低延迟采集/编码、Web 配对、手柄；场景是游戏，不是办公投屏 |
| `moonlight-stream/moonlight-qt` | Sunshine 客户端 | C++ / Qt / SDL | 19,789 / 1,596 | 见仓库 | 客户端解码渲染；手柄/键盘；低延迟串流 | 客户端→主机的输入回传模型，与 A2P 的“观看端控制主机”同构 |
| `pavlobu/deskreen` | 浏览器副屏 | TypeScript / Electron / WebRTC | 21,818 / 1,235 | AGPL-3.0 | 电脑屏幕经 WebRTC 推到任意浏览器；二维码/URL；整屏/单窗口；**无控制** | 零安装入口、二维码/自定义 IP 的体验；AGPL 不并入 |

### 3.2 两种控制范式，不要混为一谈

| 范式 | 谁看谁 | 视频方向 | 输入方向 | 代表产品 | AirMirror 现状 |
| --- | --- | --- | --- | --- | --- |
| **P2A：PC 控制 Android** | PC 看 Android 屏幕 | Android→PC | PC→Android | scrcpy / QtScrcpy | **缺 Android→PC 视频**；只有 PC→Android 视频，所以 PC 看不到被控端 |
| **A2P：Android 控制 PC** | Android 看 PC 屏幕 | PC→Android | Android→PC | KDE Connect 虚拟触控板 / Moonlight（客户端控制主机） | **视频已有，只缺输入回传与 PC 注入** |

这是本文最重要的调研结论：**AirMirror 现有视频方向天然适合 A2P；P2A 需要补 Android→PC 反向视频，因此放在阶段二，但不是不做。** T06355 把 P2A 作为 MVP，工程上能讲通，但产品上是盲控；直接照搬会把“看不到被控端”做成首发体验。

### 3.3 可借鉴 / 不可照搬

**可借鉴**

- scrcpy：低延迟优先、控制事件与视频分离、无账号无广告、首帧/帧率可度量；
- QtScrcpy：设备列表、多设备、分组、按键映射、文件/剪贴板；把“控制”做成显式模式；
- RustDesk：会话授权、可见状态、文件传输、直连/中继分层；安全默认；
- Deskflow：输入共享的边界与剪贴板；TLS 默认；
- KDE Connect：虚拟触控板、演示遥控、插件化；手机作为 PC 的输入设备；
- Sunshine/Moonlight：Web 配对、硬件编码、手柄、低延迟 HUD；
- Deskreen：二维码/URL、浏览器零安装、共享范围选择。

**不可照搬**

- scrcpy 的 ADB/USB 调试依赖：普通家庭用户不会开开发者选项；
- QtScrcpy 的桌面参数海洋：TV/手机主路径必须 2 个决策以内；
- RustDesk 的账号/中继/商业化体系：与 AirMirror“无账号、局域网优先”冲突；
- Deskflow 的“只有输入没有视频”：AirMirror 的核心是投屏，控制是增强；
- GPL/AGPL 代码直接并入 Apache-2.0 仓库：只参考架构与交互，不复制代码；
- 第三方远控 SDK：许可、隐私、数据出境、可审计性都不可控。

### 3.4 竞品给出的五条产品规律

1. **控制的第一体验是“延迟”，不是“功能多”。** scrcpy 把 35–70ms、1 秒首帧写在首页；QtScrcpy 把 30–60fps 写在首页。控制一旦卡，功能越多越烦。
2. **控制必须是一个“模式”，不是散落的按钮。** QtScrcpy 的启动配置、scrcpy 的快捷键、KDE Connect 的触控板/演示遥控都是模式化入口。
3. **多设备/分组是桌面工具的分水岭。** QtScrcpy 的群控、RustDesk 的地址簿都证明：单设备是玩具，多设备才是生产力。
4. **安全不是“加个密码”，而是“看得见 + 停得掉”。** RustDesk 的会话窗口、KDE Connect 的配对、Deskflow 的 TLS 默认，都把“谁在控制”放在界面上。
5. **零安装/零账号是拉新入口，但不是控制的前提。** Deskreen 用浏览器解决“看”，KDE Connect 用已安装 App 解决“控”；AirMirror 应先把已安装双端的控制闭环跑通，再谈浏览器控制。

---

## 4. 产品目标与非目标

### 4.1 目标

| 目标 | 判据 |
| --- | --- |
| 双向控制 | A2P 与 P2A 都可用；同一会话同一时刻只有一个方向；不出现控制回环 |
| A2P 闭环 | Android 看 PC 画面，点按/拖拽/滚动在 PC 生效；控制指令 P95 ≤100ms |
| P2A 闭环 | PC 看 Android 屏幕，PC 鼠标/键盘/返回键在 Android 生效；API 24+；控制指令 P95 ≤100ms |
| UI 2.0 | 设计系统覆盖 100% 页面；新用户 3 秒内说出“投屏/接收”；任务成功率与误触率达标 |
| 默认安全 | 控制默认关闭；被控端逐会话授权；未授权 0 注入；访客 token 0 控制；明文会话 0 控制 |
| 可见可停 | 控制中双端常驻标识；任意一端 1 秒内可停止；断线/锁屏/切后台自动释放 |
| 不回归投屏 | 控制开启后视频首帧/帧率/内存不出现可观测退化；控制关闭时与 v2.0 基线一致 |
| 可诊断 | 控制请求/授权/注入/停止/失败有本地计数与错误码；不记录坐标轨迹和文本内容 |

### 4.2 非目标

- 不做 Android→Android 控制（A2A）：价值弱、系统碎片化高，且同样受无障碍开启率限制。
- 不做公网远程控制、云中继、无人值守、账号体系；控制只做同一局域网、已建立投屏会话后的场景。
- 不做 iOS/AirPlay/Google Cast。
- 不做 root/ADB/Shizuku 注入；P2A 只走官方 AccessibilityService。
- 不做全局键盘监听/隐藏注入；P2A 的键盘输入只在控制会话内、且 Android 端可见。
- 不做文件传输/剪贴板/游戏手柄的首版；这些放 P1。
- 不做纯视觉换肤：UI 2.0 必须同时改信息架构、组件、状态、动效与无障碍。
- 不把 GPL/AGPL 代码并入本仓库；只参考架构与交互。
- P2A 不在 v2.1 首发，但它是 **v2.2 必做范围**，不是“可选 P1”。

### 4.3 与既有版本的关系

- **不改变 v2.0 的 9 项 P0 承诺**；控制是 v2.1/v2.2 增量，不抢占首帧/稳定性修复资源。
- **v2.1**：A2P MVP + UI 2.0 基础（令牌、导航、首页、会话页、授权页）。
- **v2.2**：P2A beta + UI 2.0 全量（PC 接收端、TV、设置、诊断、无障碍）。
- T06402（冷启动断连/首帧超时）未收口前，控制不进入稳定版发布门。

---

## 5. 用户与场景

| 用户 | 场景 | 关键诉求 | 成功判据 |
| --- | --- | --- | --- |
| 办公演示者 | PC 投到会议室电视，用手机/平板控 PC（A2P） | 翻页、暂停、切窗口、点按钮，不想走回电脑 | 手机点一下，PC 1 秒内响应；电视画面不变 |
| 家庭用户 | PC 投到客厅电视/手机，窝在沙发看片（A2P） | 暂停、快进、选片、调音量（P1） | 不用起身；手机就是触控板 |
| 平板用户 | 平板接收 PC 画面，想直接点 PC 应用（A2P） | 平板当无线触控屏 | 点按坐标准确；拖拽不丢 |
| IT/售后 | PC 看 Android 手机/TV 屏幕并操作（P2A） | 远程帮父母/同事点设置、装应用、退弹窗 | 能看到 Android 屏幕；有授权；能停止 |
| 开发/演示 | PC 控制 Android 样机/电视做演示（P2A） | 鼠标键盘操作 Android，避免一直低头点手机 | 键鼠/返回键可用；延迟可接受 |
| 父母/同事 | 同网求助，PC 投到对方手机（A2P） | 对方能看到画面并点按 | 有授权、有指示、能停止；不做公网 |
| 教室/会议室 | 讲师用平板控 PC，或用 PC 控 Android 大屏（A2P/P2A） | 不离开讲台；画面稳定 | 10 英尺可读；焦点/工具条不挡内容 |

### 5.1 核心旅程（A2P）

1. PC 打开 AirMirror，投屏到 Android 手机/平板（现有链路）。
2. Android 端看到 PC 画面，底部出现“控制这台电脑”按钮（默认不自动进入）。
3. 点击后，PC 端弹出“允许 <设备名> 控制这台电脑？”；默认 30 秒不操作即拒绝。
4. 允许后，Android 进入触控模式：单指点击=左键，拖拽=按住移动，长按=右键，双指上下滑=滚轮。
5. PC 端出现常驻“正在被控制”条；Android 端出现“正在控制 PC”条；任意一端可停止。
6. 停止/断线/锁屏/切后台：立即释放所有按键与鼠标，显示“控制已停止”。

### 5.2 核心旅程（P2A）

1. PC 打开“远程 Android”工作区，选择同一局域网内已配对的 Android 手机/TV。
2. Android 端弹出“允许这台电脑控制？”；用户允许后，PC 看到 Android 屏幕。
3. PC 用鼠标点击、拖拽、滚轮，用键盘/工具条执行 Back/Home/Recents；Android 端出现“PC 正在控制”常驻条。
4. Android 锁屏/安全窗口/停止：控制立即停止；PC 显示原因；重新解锁后需重新请求。
5. 任意一端停止/断线：Android 释放手势，PC 释放按键，双方回到只读。

### 5.3 明确不承诺的场景

- 公网/跨网控制（AirMirror 跨网投屏默认关闭，控制不叠加）。
- Android→Android 控制（A2A）。
- iOS/AirPlay/Google Cast。
- PC 锁屏/UAC 安全桌面/登录界面（A2P 的 `Robot` 无法可靠注入，直接停止并提示）。
- Android 锁屏/安全窗口/部分 DRM 界面（P2A 的 AccessibilityService 不注入，显示“当前界面不支持控制”）。
- 多显示器（首版仅主显示器；P1 再做显示器选择）。
- 游戏低延迟串流（不是本产品目标）。

---

## 6. 原始需求池（RN）

> 这一节是“用户语言/竞品明示能力”的原始需求，不是最终承诺。P0 = A2P MVP 必须；P1 = 下一版；P2 = 后续；NG = 本项目不做。

### 6.1 连接与入口

| ID | 原始需求（用户语言） | 竞品证据 | 优先级 | 决策 |
| --- | --- | --- | --- | --- |
| RN-01 | 不要账号、不要广告、不要联网也能用 | scrcpy “no account, no ads, no internet required” | P0 | 保持现有定位 |
| RN-02 | 第一次投屏最好两步内完成 | AirMirror v2.0 CX-02；Deskreen 二维码/URL | P0 | 现有 v2.0 已做；控制不增加前置步骤 |
| RN-03 | 自动发现失败时，能手动输 IP/URL | Deskreen `--ip`；QtScrcpy 手动无线连接 | P1 | 现有 PC 手动 IP 可用；控制复用同一连接 |
| RN-04 | 连接前告诉我“将看到什么、能控制什么” | Deskreen 共享范围；RustDesk 会话授权 | P0 | 控制前必须有范围/权限说明 |
| RN-05 | 我有多个设备，想列表选择/分组 | QtScrcpy 多设备/群控 | P1 | MVP 单设备；P1 设备列表/多设备 |
| RN-06 | 断线后能自动恢复，不要重新配对 | AirMirror FS-10；RustDesk 重连 | P1 | MVP 断线即停止控制；P1 续会 |

### 6.2 控制能力

| ID | 原始需求（用户语言） | 竞品证据 | 优先级 | 决策 |
| --- | --- | --- | --- | --- |
| RN-07 | 鼠标左键点击、右键菜单、中键（可配置） | scrcpy 鼠标绑定 | P0（左/右）；P1（中键） | A2P MVP：左键/右键；长按=右键；**中键不做，P1 再评估**；P2A：PC 左/右键+滚轮 |
| RN-08 | 拖拽、滚动、长按 | scrcpy/QtScrcpy | P0 | 单指拖拽、双指滚动、长按右键 |
| RN-09 | 双指缩放、旋转、多指手势 | QtScrcpy 多点触控 | P1 | MVP 不做缩放/旋转；P1 映射 Ctrl+滚轮 |
| RN-10 | 键盘输入、中文、快捷键 | scrcpy 文本/UHID；QtScrcpy 中文输入 | P1 | MVP 不做文本；P1 做焦点文本/IME |
| RN-11 | 返回/Home/最近任务/音量/电源 | scrcpy/QtScrcpy 快捷键 | P1（A2P）/ P0（P2A Back/Home/Recents） | A2P P1；P2A 首版做 Back/Home/Recents，音量/电源 P1 |
| RN-12 | 手柄/按键映射/玩游戏 | QtScrcpy keymap；Sunshine 手柄 | P1 | 不在 MVP；P1 评估 |
| RN-13 | 手机当触控板/演示遥控 | KDE Connect virtual touchpad / presentation remote | P0 | **A2P MVP 的核心形态** |
| RN-14 | 控制中要看得见、随时能停 | RustDesk 会话窗口；AirMirror 信任中心 | P0 | 双端常驻标识 + 1 秒停止 |
| RN-15 | 不要读我的窗口文本/文件，不要偷看 | RustDesk 隐私；AirMirror 日志脱敏 | P0 | 屏幕画面可见是控制前提；不通过 API 读窗口文本、文件、剪贴板；不录屏、不落盘 |

### 6.3 画质与性能

| ID | 原始需求（用户语言） | 竞品证据 | 优先级 | 决策 |
| --- | --- | --- | --- | --- |
| RN-16 | 控制要跟手，不能点了半天才动 | scrcpy 35–70ms；QtScrcpy 30–60fps | P0 | 控制 P95 ≤100ms；视频延迟另测 |
| RN-17 | 打开就能看到画面，不要等太久 | scrcpy ~1s 首帧 | P0 | 受 T06402 阻塞；先修首帧 |
| RN-18 | 1080p 清楚、码率可调 | scrcpy/QtScrcpy 1080p+ | P1 | 现有 1080p30；控制不改视频参数 |
| RN-19 | 声音要过来，音画同步 | scrcpy/QtScrcpy 音频 | P1 | 现有 PC 音频链路；控制不新增音频 |
| RN-20 | 不要吃满 CPU/GPU | QtScrcpy 低 CPU；Sunshine 硬编 | P1 | 控制不新增视频编码；仅输入注入 |
| RN-21 | 卡不卡、延迟多少，最好能看见 | AirMirror CX-03；UxPlay FPS | P1 | 控制 HUD/诊断 P1 |
| RN-22 | 录制/截图/关屏/虚拟显示 | scrcpy 录制/虚拟显示 | P2 | 不在控制范围 |

### 6.4 数据与生态

| ID | 原始需求（用户语言） | 竞品证据 | 优先级 | 决策 |
| --- | --- | --- | --- | --- |
| RN-23 | 电脑和手机剪贴板互通 | scrcpy/QtScrcpy/Deskflow/KDE Connect | P1 | 控制 MVP 不做；P1 单独做 |
| RN-24 | 拖文件/装 APK | QtScrcpy/scrcpy/RustDesk/KDE Connect | P1 | 不在控制 MVP；复用既有文件互传计划 |
| RN-25 | 手机看通知/短信/媒体控制 | KDE Connect | P2 | 不是投屏主路径 |
| RN-26 | 自托管/直连/中继/跨网 | RustDesk | NG | 控制只做局域网；跨网不叠加 |

### 6.5 安全与隐私

| ID | 原始需求（用户语言） | 竞品证据 | 优先级 | 决策 |
| --- | --- | --- | --- | --- |
| RN-27 | 加密、配对、PIN、白名单 | RustDesk/KDE Connect/Deskflow | P0 | 复用现有 AES/投屏码/信任/PIN |
| RN-28 | 不把画面/输入内容传上云、不落盘 | AirMirror FS-11；RustDesk 自托管 | P0 | 控制事件不落盘；日志只记计数 |
| RN-29 | 访客/临时 token 不能控制 | AirMirror 访客 token | P0 | 访客会话一律只读 |
| RN-30 | 平板/大屏 3 米看得清 | AirMirror UI-01 | P0 | A2P 控制器 UI 也要大屏可读（平板/横屏） |

### 6.6 体验与 UI

| ID | 原始需求（用户语言） | 竞品证据 | 优先级 | 决策 |
| --- | --- | --- | --- | --- |
| RN-31 | 无障碍/大字体/高对比/读屏 | AirMirror EN-03；KDE Connect | P0（UI 2.0）/ P1（控制态全量） | UI 2.0 按 P0；控制态首版至少内容描述，P1 全量 TalkBack |
| RN-32 | 不装 App 也能看/控 | Deskreen 浏览器 | P2 | 控制不做浏览器；先把双端闭环 |
| RN-33 | Windows/Mac/Linux 都能用 | scrcpy/QtScrcpy/RustDesk/Deskflow | P1 | MVP Windows；macOS 后续 |
| RN-34 | 不要 root、不要开 ADB | AirMirror 消费级定位；scrcpy 的反例 | P0 | A2P 不需要；P2A 也不用 ADB |
| RN-35 | 默认关闭、可审计、可撤销 | RustDesk；AirMirror TrustRegistry | P0 | 逐会话授权、可见、可停 |
| RN-36 | 老设备/老版本不能误开控制 | AirMirror 协议版本化 | P0 | 能力位协商；老端只读 |

### 6.7 整体 UI 与品牌

| ID | 原始需求（用户语言） | 参考 | 优先级 | 决策 |
| --- | --- | --- | --- | --- |
| RN-37 | 整个 App 看起来像一套产品，不是拼出来的 | Apple HIG / Material 3 | P0 | 三层设计令牌 + 组件库 |
| RN-38 | 首页 3 秒内知道“投屏”还是“接收” | Google Home / Apple TV Remote | P0 | 唯一主操作 + 两个模式 |
| RN-39 | 设备列表要像卡片，状态一眼看懂 | Google Home / TeamViewer | P0 | 设备卡 + 状态胶囊 |
| RN-40 | 会话页要沉浸，工具条不要挡内容 | Moonlight / TeamViewer | P0 | 自动隐藏 + 安全区 |
| RN-41 | 控制授权要一眼看懂“谁能做什么、怎么停” | TeamViewer / RustDesk | P0 | 授权页 + 倒计时 + 双端标识 |
| RN-42 | 深色/浅色/系统主题都要好看 | Material 3 / Linear | P0 | Light/Dark/System 三套令牌 |
| RN-43 | 动效要克制，不要花哨 | Linear / Apple HIG | P0 | 120/200/320ms 三档 |
| RN-44 | 大字、读屏、高对比都能用 | Apple HIG / Material 3 | P0 | WCAG 2.2 AA |
| RN-45 | 电视 3 米看得清，遥控器能走完 | Apple TV Remote | P0 | 10-foot + 2dp 焦点环 |
| RN-46 | PC 端要像桌面工具，不要手机放大版 | Microsoft Remote Desktop / RustDesk | P0 | 侧边栏 + 工作区 |
| RN-47 | 错误/空态要告诉我下一步，不要死胡同 | Airbnb / Spotify | P0 | 一图一因一动作 |
| RN-48 | 组件和颜色不要每个页面各写一套 | Material 3 | P0 | 20+ 组件 + 令牌 |
| RN-49 | 不要为了好看拖慢性能 | Apple HIG / Linear | P0 | 无重模糊/大图预算 |
| RN-50 | UI 改版要能度量好坏 | Spotify / Google Home | P1 | 任务成功/误触/时长 |

---

## 7. 方向裁决：A2P 先闭环，P2A 阶段二必做

### 7.1 双向控制矩阵

| 方向 | 谁看谁 | 视频方向 | 输入方向 | 被控端授权 | 版本 | 结论 |
| --- | --- | --- | --- | --- | --- | --- |
| **A2P：Android 控制 PC** | Android 看 PC 屏幕 | PC→Android（已有） | Android→PC（新增） | PC 端弹窗 | v2.1 | **首发** |
| **P2A：PC 控制 Android** | PC 看 Android 屏幕 | Android→PC（新增反向视频） | PC→Android（新增） | Android 端弹窗 | v2.2 | **必做** |
| A2A：Android 控制 Android | Android 看 Android | Android→Android（已有） | Android→Android（新增） | Android 端弹窗 | 不做 | 价值弱 |

### 7.2 原 T06355 的“盲控”缺口

T06355 的结论“PC→Android 触控 MVP 有条件可行”在**单点技术**上成立：PC 能发 `CONTROL`，Android 能开 AccessibilityService，`dispatchGesture` 能注入触摸。

但它漏了一个产品前提：**PC 端必须能看见 Android 屏幕，才能知道自己点到了什么。** 原链路只有“PC 画面 → Android 显示”，没有“Android 画面 → PC 显示”；PC 发送点击时，用户看到的仍是自己的桌面，点击却落在 Android 上，属于盲控。

v1.1 的修正不是砍掉 P2A，而是**把反向视频作为 P2A 的必做前置**：先让 PC 看到 Android 屏幕，再谈 PC 控制 Android。P2A 因此从“不推荐”变成“阶段二必做”。

### 7.3 为什么 A2P 先上

- **视频已存在**：PC 发送端 → Android 接收端，画面就是 PC 桌面。
- **连接已存在**：同一条 TCP 连接是全双工，`CONTROL` 双向可用。
- **注入已存在**：PC 端已有 `java.awt.Robot`，补 `mouseMove/mousePress/mouseWheel` 即可。
- **无需 Android 无障碍**：不碰 `INJECT_EVENTS`、不读窗口内容、不需要用户开无障碍。
- **无需反向视频**：不新增 Android 采集/编码/PC 解码。
- **风险更低**：被控端是 PC，授权弹窗在 PC 上，用户看得见；Android 只是控制器。

### 7.4 P2A 阶段二必做条件

只有满足以下全部条件，P2A 才能进入 v2.2：

1. 新增 Android→PC 反向视频（Android MediaProjection/MediaCodec + PC 解码渲染）。
2. PC 端有“远程 Android”接收窗口/控制工具条。
3. Android 端有 AccessibilityService、权限向导、常驻控制标识。
4. API 24+ 才允许 P2A；API 22–23 只读投屏。
5. Android 端逐会话授权；锁屏/安全窗口/停止立即释放。
6. 有物理 Android 手机、Android TV/盒子、Win10/11 测试矩阵。

### 7.5 双向互斥规则

- 同一会话同一时刻只允许一个控制方向；A2P 与 P2A 不能同时 ACTIVE。
- 第二个方向请求返回 `control_direction_conflict`，不排队、不静默切换。
- 切换方向 = 停止当前控制 → 在新的被控端重新请求 → 重新授权。
- 双端 UI 必须显示方向徽标：“手机控制电脑”/“电脑控制手机”，不能让用户猜。
- 禁止“控制回环”：手机控电脑的同时电脑控手机；发现即拒绝并记录。

---

## 8. 版本范围

| 版本 | 范围 | 入口条件 | 出口条件 |
| --- | --- | --- | --- |
| v2.0 | 不做控制 | 当前发布 | 保持 9 项 P0 承诺 |
| v2.1-beta | A2P MVP + UI 2.0 基础（令牌、导航、首页、会话页、授权页） | T06402 首帧收口或明确 beta 免责 | A2P 控制 P95 ≤100ms；0 未授权注入；30 分钟稳定；E AVD + Win10 通过 |
| v2.2-beta | P2A：反向视频 + AccessibilityService + PC 接收端 + UI 2.0 全量 | v2.1 数据达标；P2A 反向视频/权限链路通过 | P2A 控制 P95 ≤100ms；API24+；0 未授权注入；物理 Android/TV + Win10/11 通过 |
| v2.3 | 双向控制打磨 + P1：文本/键盘、剪贴板、多显示器、多设备、HUD | v2.2 数据达标 | 各项独立验收 |
| v3.0 | 群控/多接收端/浏览器控制（另立项目） | 产品/安全/预算批准 | 另立 PRD |

### 8.1 A2P MVP 边界

**做**

- Android 手机/平板作为控制器；PC 作为被控端；
- 单 PC、单 Android、单会话；
- 单指点击/拖拽/长按；双指上下滚动；右键；**默认直接触控，工具条只做辅助**；
- 手机 390dp 竖屏/横屏可用；1.5×/2× 缩放与平移（P0 基础），触控板模式 P1；
- PC 端逐会话授权；双端常驻标识；1 秒停止；
- 加密会话才允许控制；访客 token 禁止；
- 错误码/本地计数/诊断；
- 1080p 与 720p；横竖屏；Windows 10/11；
- UI 2.0 基础：设计令牌、首页、发现、会话、授权、设置。

**不做**

- 文本/中文输入、全局快捷键、游戏手柄；
- 中键（P1；MVP 不做）；
- 多显示器、多设备、群控；
- 剪贴板、文件传输、录制；
- P2A/A2A（P2A 见 §8.2）；
- 公网/跨网。

### 8.2 P2A 阶段二边界

**做**

- PC 作为控制器；Android 手机/平板/TV 作为被控端；
- Android→PC 反向视频（720p/1080p、30fps）；
- PC 鼠标/滚轮、Back/Home/Recents 导航键；**文本/IME P1，不进 v2.2 首版**；
- Android AccessibilityService + MediaProjection + 前台服务通知 + 权限向导 + 常驻控制标识；
- Android 端逐会话授权；后台/锁屏/未前台状态必须可解释；双端可见；1 秒停止；
- API 24+；API 22–23 只读；
- 1080p/720p；横竖屏；Win10/11；物理 Android/TV。

**不做**

- 文本/中文输入（P1；P2A 首版只做键鼠/全局动作）；
- 文件传输/剪贴板/多设备/群控；
- Android 锁屏/安全窗口/DRM 界面注入；
- root/ADB/Shizuku；
- 公网/跨网。

### 8.3 UI 2.0 边界

**做**

- 设计令牌：Raw/Semantic/Component 三层；Light/Dark/System；
- 信息架构：连接 / 会话 / 设置与安全；
- 核心页面：启动、首页、发现、接收、会话、授权、信任中心、设置、诊断；
- 三端适配：360dp 手机、720p/1080p 平板、Windows PC、TV 1080p/720p/4:3/21:9；
- 组件库、状态、动效、触感、无障碍、视觉回归。

**不做**

- 品牌重置/换 Logo；
- 官网/营销页；
- Web 控制台；
- AR/VR/车机。

---

## 9. 功能需求（FR）

> v1.1 说明：FR-01～FR-12 是 **A2P 基线**；P2A 专项在 **FR-13～FR-16**；整体 UI 2.0 在 **FR-17～FR-20**。A2P 与 P2A 共用安全门，但被控端授权分别在 PC / Android。

### FR-01 控制能力协商与会话状态

**目标**：只有双方都支持、且会话已授权时才允许输入。

**要求**

1. **唯一门禁**：A2P 必须双方声明 `CONTROL_A2P`；P2A 必须双方声明 `CONTROL_P2A`；`TOUCH_INPUT` 仅作为旧版兼容位，不再作为控制授权依据。能力矩阵见 §10.3.1。
2. PC 声明 `CONTROL_A2P` 的条件：Windows + 输入注入可用 + 用户未关闭“允许被控制” + 安全会话。Android 声明 `CONTROL_A2P` 的条件：触摸控制器 UI 可用（手机/平板）；Android TV 仅遥控器时不声明（P1 再评估 D-pad）。
3. Android 声明 `CONTROL_P2A` 的条件：API 24+ + AccessibilityService 可开启 + MediaProjection/前台服务可用；PC 声明 `CONTROL_P2A` 的条件：远程 Android 接收端/解码器可用 + 安全会话。
4. 控制状态机：`IDLE → REQUESTED → GRANTED → ACTIVE → STOPPED / DENIED / ERROR`；`REQUESTED` 必须有唯一 `requestId`。
5. 控制必须发生在 `AUTH_RESULT ok=1` 之后；未授权、访客 token、明文会话一律拒绝。
6. 同一 PC/Android 同时只允许一个控制器；同一会话同一时刻只允许一个方向 ACTIVE；第二个请求返回 `control_busy` 或 `control_direction_conflict`，不排队、不静默切换。
7. 控制停止后，能力位仍保留，但输入入口回到 `IDLE`；不自动重新授权。
8. 老版本不认识 `CONTROL_A2P`/`CONTROL_P2A`/新 op：按现有规则忽略，不影响投屏；只声明 `TOUCH_INPUT` 的老端显示“仅投屏”，不显示控制入口。

**验收**

- 老 APK/老 PC 客户端：控制入口不出现，投屏正常。
- 未授权会话注入 0 次；访客 token 注入 0 次；明文会话注入 0 次。
- 第二个控制器请求被明确拒绝，不影响第一个会话。

**追溯**：RN-04、RN-14、RN-27、RN-35、RN-36。

### FR-02 控制授权与同意

**目标**：被控端（PC）明确知道“谁要控制、控制多久、怎么停”。

**要求**

1. 被控端（A2P 为 PC，P2A 为 Android）在会话建立/接入后生成 16–32B `nonce`；控制器点击“控制这台电脑/手机”后发送 `control_request`，携带 `direction`、控制器生成的 `requestId`（会话内唯一）、回传的 `nonce`、`controllerType`、设备名、会话 ID。`nonce` 不得由控制器自选，一次性使用，授权完成或拒绝后作废。
2. PC 端弹出模态确认：设备名、来源 IP 掩码、可执行的操作（点击/拖拽/滚动/右键）、**数据可见性说明**、30 秒倒计时；默认拒绝。数据可见性说明必须写清“可见 PC 屏幕画面；不通过 API 读取窗口文本、文件、剪贴板；不录屏”。
3. 允许后 PC 返回 `control_result allow=1`，并绑定 `requestId` + `nonce`；Android 校验不一致、过期或重复的结果必须拒绝。拒绝返回 `allow=0` + `reason` + 同一 `requestId`。
4. **防刷**：同一会话 60 秒内最多 3 次 `control_request`；拒绝后 60 秒冷却；连续 3 次拒绝进入 10 分钟冷却；冷却期返回 `rate_limited`，不弹窗。PC 端可对单设备“10 分钟内不再询问”。
5. 已信任设备也**不自动允许控制**；每次会话独立确认（可在设置中关闭“允许被控制”，但不能跳过确认）。
6. PC 端可在控制中随时 `control_stop`；Android 端也可主动停止；停止必须广播同一 `requestId`。
7. 授权超时、窗口关闭、PC 锁屏、应用退出、控制端进程退出都按拒绝/停止处理，并清理 nonce/requestId。

**验收**

- 30 秒不操作自动拒绝；再次请求必须使用新 requestId+nonce 才可重新弹窗。
- 拒绝后 Android 显示“电脑拒绝了控制请求”，不反复弹窗；60 秒第 4 次 `rate_limited`，连续 3 次拒绝 10 分钟冷却。
- 已信任设备首次控制仍弹窗；不存在“信任=自动控制”。
- 错 requestId/nonce、重复 nonce、过期 nonce 一律拒绝且不注入。

**追溯**：RN-04、RN-14、RN-27、RN-35。

### FR-03 输入事件模型

**目标**：用最小、可校验的事件表达触摸/滚轮/按键，不传屏幕内容。

**要求**

1. 复用 `CONTROL` 帧，新增 op：`control_request`、`control_result`、`control_stop`、`input`、`input_stats`。
2. 不改 20 字节帧头；不新增帧类型；未知 type 仍按线协议断连。
3. `input` 载荷为 UTF-8 `k=v`，只允许以下字段；`kind` 只表示输入事件类型，控制端形态一律用 `controllerType`（`phone/tablet/desktop/tv`），禁止再用 `kind` 表示设备类型：
   - `seq`：单调递增 uint32；接收端丢弃重复/倒退；
   - `kind`：`tap/drag/long/scroll/button`（MVP）；`global` 仅 P2A；`text/key` 为 P1；`middle` 不作为独立事件类型；
   - `action`：`tap/drag/long/scroll/button` 用 `down/move/up/cancel`；`global` 仅用 `back/home/recents`；
   - `x/y`：归一化 [0,1]，相对**视频内容矩形**，不是屏幕像素；`global` 不带 x/y；
   - `pid`：指针 ID（MVP 0/1）；
   - `btn`：`left/right`（MVP）；`middle` P1，不进 MVP；
   - `dy`：滚轮格数，整数 [-10,10]；
   - `t`：控制器单调时间 ms（仅诊断，不用于跨设备相减）。
4. **`k=v` 编码边界**：
   - 原样只允许 ASCII `A-Z a-z 0-9 - _ . ~`；其余字符按 UTF-8 字节转义为 `%HH`（大写十六进制）；`%`、`&`、`=` 必须转义；`+` 不作为空格；
   - key 必须命中白名单：`seq/kind/action/x/y/pid/btn/dy/t/direction/controllerType`；未知 key、重复 key、空 key 整帧拒绝并返回 `bad_payload`，不得部分注入；
   - 单 key ≤32B、单值 ≤96B、整帧 ≤200B；`x/y` 最多 4 位小数，`seq` 必须为 uint32；超长/超范围拒绝；
   - 解码顺序必须是“先按 `&` 切分、再逐段 `=` 切分、再百分号解码、最后校验”；禁止先整体解码再切分，防止 `%26` 被二次解析。
5. 单事件 ≤200B；MVP 上限 60 事件/秒，突发 120；超过限流丢弃 move，保留 down/up，避免卡键。
6. 文本/按键 P1 时单独增加 `text`/`key` kind；MVP 不实现；P1 的 `key` 只允许白名单键值，文本必须走独立 `text` 帧并限长。
7. 接收端对未知 kind/action 显式拒绝并计数 `bad_event`，不断连；未知 key/超长/转义错误拒绝整帧，不断连。

**验收**

- 编解码单测覆盖：正常、缺字段、超范围、重复 seq、乱序、超长 payload、`%26/%3D/%25`、UTF-8 多字节、重复 key、未知 key。
- `bad_payload`/`bad_event` 有计数且不注入；不影响同会话后续合法事件。
- 60Hz 连续 30 分钟无积压；限流后无卡键/卡鼠标。
- 事件载荷不含设备名、IP、投屏码、屏幕内容。

**追溯**：RN-07、RN-08、RN-15、RN-16。

### FR-04 坐标映射

**目标**：手机点哪，PC 光标就到哪；letterbox/旋转/缩放都不偏。

**要求**

1. Android 端以当前视频内容矩形为基准，计算归一化坐标；忽略黑边、系统栏、工具栏。
2. PC 端按主显示器分辨率映射：`screenX = x * screenWidth`、`screenY = y * screenHeight`；MVP 只支持主显示器。
3. 支持横竖屏切换：旋转后重新计算内容矩形；旋转中的事件丢弃并提示“方向已变化，请重试”。
4. 坐标越界 clamp 到 [0,1]；内容矩形外的事件不注入。
5. 误差目标：1080p/720p/手机 360dp 下 ≤2px（以视频内容矩形为基准）。
6. 双指滚动不做坐标映射，只发 `dy`。

**验收**

- 四角点击、中心点击、边缘拖拽在 1920×1080、1280×720、1080×2340 上误差 ≤2px。
- 旋转后 3 秒内重新可用；不出现“点左上角跑到右下角”。
- 黑边区域点击被忽略，不产生误点。

**追溯**：RN-08、RN-13、RN-16。

### FR-05 PC 输入注入

**目标**：用现有 `java.awt.Robot` 完成鼠标/滚轮注入，不引入额外驱动。

**要求**

1. 新增 `PcInputInjector`：`mouseMove`、`mousePress`、`mouseRelease`、`mouseWheel`；MVP 映射左键/右键/滚轮；中键 P1，不进入 MVP。
2. 只在 `GRANTED/ACTIVE` 状态注入；`IDLE/STOPPED` 不接收 `input`。
3. 任何停止/断线/异常都执行 `releaseAll()`：释放左/右键；若 P1 启用中键，一并释放；清理按下状态，避免 PC 卡键。
4. 控制期间 PC 端显示常驻指示；停止按钮优先响应。
5. PC 锁屏/UAC 安全桌面：注入失败或检测到不可用，立即停止并提示“当前桌面不支持控制”。
6. MVP 只支持主显示器；多显示器 P1。
7. 不读取 PC 屏幕内容以外的数据；不记录鼠标轨迹。

**验收**

- 点击/拖拽/右键/滚轮在 Win10/11 正常应用生效；中键为 P1，不计入 MVP 通过线。
- 停止后 1 秒内鼠标按键全部释放；任务管理器/资源管理器无卡键。
- 锁屏/UAC 下不产生盲注入；提示可理解。
- 连续 30 分钟无鼠标漂移/卡死。

**追溯**：RN-07、RN-08、RN-14、RN-15。

### FR-06 Android 控制器 UI

**目标**：手机/平板看 PC 画面时，能自然地从“看”切换到“控”。

**要求**

1. 接收页底部增加“控制这台电脑”入口；未授权/不支持时隐藏或置灰并说明原因。
2. **默认直接触控**：视频画面即触控面；底部半透明工具条只保留 `退出控制`、`手势提示`、`停止`，不再用左键/右键/滚动按钮替代手势。触控板模式（P1）与键盘（P1）不进入 MVP 工具条。
2.1 手势提示以首次 3 秒 hint 或可展开卡呈现，不占常驻按钮；工具条不遮挡视频内容矩形，点击画面可恢复/隐藏。
3. 手势：
   - 单指点击 = 左键单击；
   - 单指拖拽 = 左键按下移动；
   - 长按 500ms = 右键；
   - 双指上下滑 = 滚轮；
   - 三指点击 = 中键（P1）。
4. 顶部常驻“正在控制 PC · 设备名”与“停止”；停止按钮 48dp 可点。
5. 控制中禁止误触返回/Home 导致会话中断；返回键先弹“退出控制？”确认。
6. 收到 PC 的 `control_stop` 后 1 秒内退出控制态，显示“电脑已停止控制”。
7. 无障碍：所有按钮有 contentDescription；TalkBack 可读出“正在控制”“停止控制”；不依赖颜色。
8. TV/平板 10 英尺：工具条文字 ≥24sp；焦点环 ≥2dp；3 米可读。

**验收**

- 360dp 手机、720p/1080p 平板无截断；横竖屏可用。
- 默认直接触控下单击/拖拽/长按/双指滚动全部生效；误触率可接受；工具条不替代手势。
- 停止按钮 1 秒内生效；返回键不会直接断会话。
- TalkBack 能读出控制状态和停止按钮。

**追溯**：RN-13、RN-14、RN-30、RN-31。

### FR-07 PC 被控 UI

**目标**：PC 用户随时知道“谁在控制”，并能一键停止。

**要求**

1. PC 客户端增加“允许被控制”总开关，默认关闭；关闭时 Android 端不显示控制入口。
2. 收到 `control_request` 弹模态：设备名、来源、可执行操作、30 秒倒计时；按钮“拒绝”“允许控制”。
3. 控制中显示 always-on-top 小条：红点 + “正在被控制 · 设备名” + “停止控制”；不遮挡主内容。
4. 停止后显示 3 秒“控制已停止”，随后恢复普通投屏状态。
5. 控制中 PC 端退出/最小化到托盘时，仍保留指示；托盘菜单有“停止控制”。
6. 控制错误显示错误码 + 原因 + 下一步；不显示异常类名/堆栈。
7. 控制不改变现有投屏参数；不新增全屏遮罩，避免影响演示。

**验收**

- 默认关闭；打开后 Android 端才出现入口。
- 弹窗 30 秒倒计时；拒绝/允许行为正确。
- 指示条始终置顶；停止 1 秒内生效。
- 托盘退出/恢复不丢控制状态。

**追溯**：RN-04、RN-14、RN-35。

### FR-08 安全与隐私

**目标**：控制是高风险能力，按“默认关闭、显式授权、最小权限、可审计”设计。

**要求**

1. **默认关闭**：PC 总开关默认关；每个会话独立授权；不记忆“自动允许控制”。
2. **只允许安全会话**：`conn.secure=true` 才可控制；明文/老端只读。
3. **访客禁止（P2P 双端本地拒绝）**：一次性 token/访客会话禁止控制；P2P 无服务端可依赖，必须由**两端本地**在 `AUTH_RESULT` 后硬拒绝，不把拒绝责任推给服务端。拒绝原因 `guest_forbidden`，不进入 `GRANTED`，不创建授权记录。
4. **最小数据**：只传坐标/手势/时间戳/序号；不传屏幕内容、窗口文本、剪贴板、按键内容；日志不记坐标轨迹。
5. **限流/防重放**：`seq` 单调；重复/倒退丢弃；>120 事件/秒限流；会话结束清队列。
6. **敏感场景**：PC 锁屏/UAC 安全桌面/登录界面停止控制；Android 端切后台/锁屏停止控制。
7. **可见状态**：双端常驻标识；任意一端可停止；停止后释放所有输入状态。
8. **审计**：本地记录会话 ID、控制开始/结束、事件计数、拒绝原因；保留 7 天/10MB；不上传。
9. **不引入新 Android 权限**：A2P 不需要 AccessibilityService、`INJECT_EVENTS`、`WRITE_SECURE_SETTINGS`。
10. **PC 注入边界**：`Robot` 不用于提权/绕过 UAC；不向安全桌面注入。

**验收**

- 未授权/访客/明文/老端：注入 0 次。
- 重复 seq 不产生重复点击；超速被限流且不卡键。
- 锁屏/UAC/Android 切后台：1 秒内停止并提示。
- 日志无坐标、无文本、无设备名/IP 明文（按现有 Redactor 口径）。

**追溯**：RN-15、RN-27、RN-28、RN-29、RN-35。

### FR-09 诊断与错误码

**目标**：失败能定位，不把“控制没反应”变成黑盒。

**要求**

1. 统一错误码：`control_disabled`、`control_busy`、`control_direction_conflict`、`stale_request`、`grant_timeout`、`denied`、`insecure_session`、`guest_forbidden`、`unsupported`、`bad_payload`、`bad_event`、`injection_failed`、`coordinate_out_of_bounds`、`rate_limited`、`session_ended`、`desktop_locked`、`projection_denied`、`foreground_service_denied`、`projection_revoked`、`accessibility_revoked`、`unknown`。
2. 双端显示“原因一句话 + 主操作 + 兜底”；禁止裸异常。
3. 本地计数：请求数、授权数、拒绝数、注入数、失败数、P95 注入延迟、卡键释放次数。
4. 诊断页可看最近 20 条控制事件；导出走现有脱敏。
5. 控制失败不影响投屏；投屏可继续只读。

**验收**

- 每个错误码都有稳定文案和可执行动作。
- 诊断页能区分“没授权”“注入失败”“桌面锁定”“网络断开”。
- 控制失败后投屏仍在，不需要重新连接。

**追溯**：RN-14、RN-21、RN-35。

### FR-10 兼容与降级

**目标**：老设备/老版本不被新功能拖坏。

**要求**

1. 协议版本不提升；只加 capability 位与 CONTROL op；未知 op 忽略。
2. Android 接收端 API 22+ 可运行投屏；A2P 控制器 UI 要求触摸屏；TV 仅遥控器不声明控制（P1 再评估 D-pad）。
3. PC Windows 10/11 为 MVP；macOS/Linux P1。
4. 控制不可用时，入口显示“当前设备不支持控制”或“请使用手机/平板”，不阻塞投屏。
5. 控制中降级/断线：停止控制，保留投屏重连逻辑。

**验收**

- API 22/24/29/31/34 接收端投屏正常；不支持控制的设备只读。
- 老 PC 客户端不显示控制；新 PC + 老 Android 不显示控制。
- 控制失败后投屏可恢复。

**追溯**：RN-33、RN-34、RN-36。

### FR-11 性能与稳定性

**目标**：控制不拖慢投屏，不引入卡键/漂移。

**要求**

1. 控制指令 P95 ≤100ms（Android 发送 → PC `Robot` 注入完成，LAN）。
2. 控制事件 60Hz 连续 30 分钟；PC CPU 增量 ≤3%（相对空闲）。
3. 控制不改变视频编码参数；视频帧率/丢帧不因控制下降。
4. 内存增量 ≤10MB（双端各自）；无单调增长。
5. 停止/断线/异常后 1 秒内释放所有输入状态。
6. 控制关闭时，性能与 v2.0 基线一致。

**验收**

- E AVD + Win10 连续 30 分钟：P95、CPU、内存达标；无卡键。
- 开关控制 10 次：视频不中断、首帧不重来。
- 控制中拔网线/关 Wi-Fi：1 秒内停止，恢复后不自动控制。

**追溯**：RN-16、RN-20、RN-21。

### FR-12 发布与文案

**目标**：不把 beta 说成正式能力。

**要求**

1. 发布说明写清：局域网、已建立投屏会话、PC 端授权、默认关闭、当前仅 Windows/手机平板。
2. 帮助文档给“3 步开启控制”“控制中怎么停”“常见失败”。
3. 应用内入口用“控制这台电脑（Beta）”标识；不承诺公网/无人值守。
4. T06402 未收口时，发布说明必须保留“首次投屏仍在修复”的已知问题。
5. 不把控制作为 v2.0 发布门；不拿控制掩盖 18/20 首投问题。

**验收**

- 发布说明/帮助文档/应用内文案一致。
- Beta 标识可见；用户能一键关闭“允许被控制”。
- 已知问题清单包含 T06402。

**追溯**：RN-02、RN-17、RN-35。

---

### FR-13 P2A 反向视频通道（阶段二）

**目标**：PC 能看到 Android 屏幕，P2A 才不是盲控。

**要求**

1. Android 复用现有 `CaptureService`/MediaProjection/MediaCodec 作为发送端；PC 新增 `PcRemoteReceiver` 接收 `VIDEO/AUDIO`；不新增帧类型、不改 20 字节帧头。
2. PC 解码优先 FFmpeg，JCodec 回退；窗口按内容矩形 letterbox；支持 Android 横竖屏/分辨率切换。
3. P2A 默认 720p30，能力允许时 1080p30；首帧 LAN 目标 ≤3s（beta），不承诺 1s；码率/帧率与现有 SLO 一致。
4. Android 录屏必须经 MediaProjection 系统授权；通知常驻；停止即释放；不后台偷录。
5. 安全窗口/DRM 显示黑屏，不做绕过；PC 端不得缓存/录制。
6. 反向视频不可用时 P2A 入口禁用，A2P 不受影响。
7. 同一会话只允许一条反向视频；多设备 P1。
8. **Android 14 前台服务**：`CaptureService` 必须声明 `android:foregroundServiceType="mediaProjection"`，持有 `FOREGROUND_SERVICE_MEDIA_PROJECTION`；MediaProjection 同意后、首帧编码前调用 `startForeground`；通知渠道 `airmirror_control` 常驻，文案“正在共享屏幕给 PC · 点击停止”。Android 14 每次会话必须重新弹系统授权，不得复用旧 token。
9. **MediaProjection 生命周期**：`IDLE → CONSENT_REQUIRED → FOREGROUND → CAPTURING → STOPPING → RELEASED`。只允许用户在前台点击“开始共享”进入 `CONSENT_REQUIRED`；`MediaProjection.Callback.onStop`、用户撤销、系统回收都进入 `STOPPING → RELEASED`，1 秒内停止编码、释放 encoder/surface，并广播 `control_stop reason=projection_revoked`。
10. **后台/锁屏/进程被杀**：App 退后台且未启动 FGS 时不得开始采集；已启动 FGS 可继续编码，但锁屏/息屏 1 秒内停止注入并暂停采集（MVP 不提供“锁屏继续共享”开关）；服务进程被杀时 PC 收到 `session_ended`，重连必须重新授权。
11. **权限拒绝**：MediaProjection 拒绝、FGS 启动失败、通知权限被关，入口置灰并显示 `projection_denied` / `foreground_service_denied`；不得降级为后台偷录。

**验收**

- PC 看到 Android 屏幕；旋转/返回桌面/切应用可见；30 分钟无花屏/崩溃。
- 首帧中位记录；1080p/720p 各 10 次。
- 安全窗口黑屏，无内容泄露。
- 反向视频关闭后 PC 端资源释放，无残留进程/句柄。
- Android 14 FGS 通知可见；撤销 MediaProjection 后 1 秒内停止并广播 `projection_revoked`。
- 切后台/锁屏/进程被杀：PC 显示对应状态；重连必须重新授权。

**追溯**：RN-16、RN-17、RN-18、RN-34。

### FR-14 P2A Android 输入注入与权限

**目标**：PC 鼠标/键盘在 Android 生效，权限最小、用户可感知。

**要求**

1. 新增 `AccessibilityService`；`canRetrieveWindowContent=false`，只声明手势注入，不读节点树；使用 `dispatchGesture` / `performGlobalAction`。
2. **API 24+** 才声明/允许 P2A；API 22–23 只读投屏，不提供 P2A 控制。
3. 权限向导：说明用途 → 去系统设置开启 → 返回检测；不能自动开启；未开启显示只读。
4. 坐标：PC 视频内容矩形 → Android 屏幕像素；处理旋转/系统栏/挖孔；误差 ≤2px。
5. 手势：tap/drag/long、滚轮、Back/Home/Recents；文本/音量 P1。
6. Android 端必须有常驻可见标识：Accessibility overlay 小条“PC 正在控制”+ 停止；控制结束移除。
7. 锁屏/安全窗口/系统弹窗：不注入，显示“当前界面不支持控制”；恢复后需重新请求。
8. 日志只记计数/时延/错误码，不记坐标/文本/节点内容。
9. 不申请 `INJECT_EVENTS`、root、ADB、Shizuku。
10. **AccessibilityService 生命周期**：`onServiceConnected` 后才可注入；`onUnbind`/用户关闭/系统回收 → 立即 `control_stop reason=accessibility_revoked`，PC 1 秒内显示 `injection_failed`；重开必须重新走权限向导与授权。
11. **后台/锁屏**：监听 `ACTION_SCREEN_OFF`、`KeyguardManager` 与 `PowerManager.isInteractive`；息屏/锁屏 1 秒内停止注入并释放手势，PC 显示 `desktop_locked`；解锁后不自动恢复，必须重新请求授权（MVP）。
12. **注入失败**：`dispatchGesture` 回调 cancelled/失败最多重试 1 次，仍失败计 `injection_failed`，不得无限重试或静默卡住。
13. **overlay 边界**：被控标识用 `TYPE_ACCESSIBILITY_OVERLAY`，不申请 `SYSTEM_ALERT_WINDOW`；overlay 不可点击穿透关键系统弹窗，不遮挡授权对话框。

**验收**

- API 34 / API 24 可控制；API 22 只读；权限关闭时入口置灰并说明。
- 30 分钟连续控制无卡死/无残留手势；overlay 不遮挡关键内容。
- 日志无坐标、无文本、无节点内容。
- 停止/断线/无障碍被关闭/息屏锁屏 1 秒内释放；PC 显示对应错误码。
- 注入失败最多重试 1 次，不出现无限重试/卡手势。

**追溯**：RN-07、RN-08、RN-11、RN-14、RN-15、RN-31、RN-34。

### FR-15 P2A PC 接收端 UI 与 Android 授权

**目标**：PC 有“远程 Android”工作区，Android 有明确授权与可见状态。

**要求**

1. PC 新增“远程 Android”Tab/窗口：设备列表、连接、视频、工具条；与“投屏发送”并列，不混在一个页面。
2. Android 收到 P2A 请求弹窗：设备名、来源、操作范围（点击/拖拽/返回键）、30 秒倒计时；默认拒绝。
3. PC 显示等待/拒绝/已授权/控制中；Android 被控 banner + 停止。
4. PC 工具条：Back/Home/Recents、画质、键盘（P1）、停止；不默认展示全部。
5. 已信任设备不自动允许 P2A；每次会话确认；访客/明文拒绝。
6. Android 锁屏/息屏/停止：控制立即停止；PC 显示原因；重新解锁后重新请求。
7. 停止 1 秒释放 PC 按键与 Android 手势；不出现“按住不放”。
8. PC 窗口最小 1024×720；支持高 DPI；多显示器 P1。
9. **授权位置**：P2A 授权弹窗必须在 **Android 被控端**（手机/平板/TV）弹出；PC 的“远程 Android”窗口只显示 `等待 Android 授权`，不得在 PC 窗口内代替 Android 确认。A2P 反向亦然：授权在 PC 主窗口，手机只显示等待。
10. **P2A 授权状态机**：`IDLE → REQUESTED → GRANTED → ACTIVE → STOPPED / DENIED / ERROR`；`REQUESTED` 绑定 `requestId+nonce`，`GRANTED` 后 1 秒内进入 `ACTIVE`；任一端 `control_stop`、锁屏、MediaProjection/Accessibility 撤销、进程被杀都落到 `STOPPED/ERROR`，旧授权不得复用。
11. PC 状态文案：`等待 Android 授权` / `Android 已拒绝` / `控制中` / `已停止：锁屏` / `已停止：录屏授权撤销` / `已停止：无障碍关闭`；不显示裸异常。

**验收**

- 授权/拒绝/超时/停止四态正确；拒绝不反复弹窗。
- 授权弹窗出现在 Android 被控端，PC 窗口只显示等待；不存在“PC 代替 Android 确认”。
- PC 能看见 Android 屏幕并完成点击、拖拽、返回、Home、最近任务。
- Android banner 常驻；任意一端停止 1 秒内生效。
- 30 分钟无卡键/卡手势；窗口缩放不花屏。

**追溯**：RN-04、RN-14、RN-30、RN-35、RN-46。

### FR-16 双向互斥与会话切换

**目标**：A2P/P2A 都可用，但不形成控制回环。

**要求**

1. 新增能力位：`CONTROL_A2P = 1 shl 3`、`CONTROL_P2A = 1 shl 4`；`TOUCH_INPUT` 保留为旧位。只有双方交集才显示对应入口。
2. `control_request` 增加 `direction=a2p|p2a`；`control_result` 回传同一 direction；`control_stop` 可带 direction。
3. 同一会话同一时刻只允许一个控制方向 ACTIVE；第二个方向请求返回 `control_direction_conflict`，不排队、不静默切换。
4. 切换方向 = 停止当前控制 → 在新的被控端重新请求 → 重新授权；不得复用旧授权。
5. 双端 UI 显示方向徽标：“手机控制电脑”/“电脑控制手机”；颜色+文字+图标，不只靠颜色。
6. 两向共用 `seq`/限流/加密/访客限制；不允许某一方向绕过安全门。
7. 老版本不认识新位/新 op：忽略，不影响投屏；控制入口不出现。
8. **单会话单控制器**：同一方向同一时刻只允许一个 `requestId` 处于 `GRANTED/ACTIVE`；第二个同向请求返回 `control_busy`，不排队、不抢占、不弹第二个授权框。
9. **方向冲突矩阵**：

| 当前状态 | 新请求 | 结果 |
| --- | --- | --- |
| A2P ACTIVE | P2A request | `control_direction_conflict`，拒绝 |
| P2A ACTIVE | A2P request | `control_direction_conflict`，拒绝 |
| 任一方向 ACTIVE | 同方向第二 request | `control_busy`，拒绝 |
| 已 STOPPED/DENIED | 复用旧 requestId/nonce | `stale_request`，拒绝，必须新建 requestId+nonce |
| 老端仅 TOUCH_INPUT | 任一新控制请求 | 只读，不显示入口 |

10. **多显示器/多设备**：MVP 单会话单主显示器；同方向第二设备、第二显示器均 P1，不进 v2.1/v2.2 首版。
11. **方向切换**：只允许“停止当前 → 在新被控端重新请求 → 重新授权”；不提供一键静默切换，不复用旧 nonce。

**验收**

- A2P ACTIVE 时 P2A 请求被拒；反之亦然。
- 切换方向后旧方向输入 0 注入；新方向必须重新授权。
- 同向第二请求 `control_busy`；反向请求 `control_direction_conflict`；旧 requestId/nonce `stale_request`。
- 不出现控制回环/双光标/双按键；多显示器/多设备不进入 MVP。
- 老 APK/老 PC 客户端只读，投屏正常。

**追溯**：RN-04、RN-14、RN-35、RN-36。

### FR-17 UI 2.0 设计系统

**目标**：统一视觉/交互/状态，不是换肤。

**要求**

1. 三层令牌：Raw / Semantic / Component；沿用现有 `theme` 结构，页面禁止硬编码颜色/字号/圆角。
2. Light / Dark / System 三套；品牌深海蓝 + 青绿；语义色 danger/warning/success；正文对比 ≥4.5:1。
3. 字体 8 级：Display 32/40、H1 28/36、H2 24/32、H3 20/28、Body 16/24、BodyS 14/20、Caption 12/16、Overline 11/16；TV 标题 40/48、正文 24/32。
4. 4/8 网格；间距 4/8/12/16/24/32/48；圆角 8/12/16/20/28；阴影 0–3 级；图标 24dp、2dp 线宽。
5. 每屏一个主操作；首次启动 ≤2 个决策；关键动作不被折叠进“更多”。
6. 平台适配：Android 用 Material 3 的触控/状态层；PC 用 Windows 的信息密度/键盘；TV 用 10-foot；同一品牌，不要求三端像素一致。
7. 组件库 20+：按钮、图标按钮、卡片、列表行、筛选 chip、状态胶囊、会话条、控制 dock、底部弹层、对话框、Toast、Banner、二维码面板、投屏码输入、进度、骨架、空态、错误卡、滑杆、分段控件、Tooltip。
8. 状态必须齐全：default/hover/pressed/focus/disabled/loading/error；TV 焦点 2dp + 1.04 放大。
9. 性能预算：不用重度实时模糊；单页位图 ≤200KB；字体只用系统字体；动效不阻塞主线程。

**验收**

- 设计令牌覆盖 100% 页面；页面代码无硬编码色值（静态扫描）。
- Light/Dark 对比度达标；200% 字体不截断。
- 组件库清单与页面使用一一对应；无“野生按钮”。
- 首页 5 人 3 秒测试：至少 4 人说出“投屏/接收”。

**追溯**：RN-37、RN-38、RN-42、RN-48、RN-49。

### FR-18 信息架构与页面重构

**目标**：从“功能堆叠”改为“连接 / 会话 / 设置与安全”三段式。

**要求**

1. 移动端底部导航 3–4 项：首页、设备、设置；会话进行中用常驻 session bar 回到会话，不新增第 5 个 tab。
2. PC 端左侧栏：设备、会话、设置；主区域放投屏发送/远程 Android；不把控制塞进二级弹窗。
3. TV 端一级入口 3 个：投屏、接收、设置；D-pad 可达；不展示长列表。
4. 页面清单：启动/引导、首页、发现设备、接收页、会话页（投屏/A2P/P2A）、授权页、信任中心、设置、诊断、关于。
5. 首页：唯一主操作 + 最近设备 + 扫码/投屏码兜底；不展示 8 个功能入口。
6. 会话页：沉浸视频 + 顶部状态（设备/方向/延迟）+ 底部工具条自动隐藏；点击画面恢复工具条。
7. 设置：分组列表（通用、投屏、控制与安全、无障碍、诊断、关于）；信任中心可撤销、可查看最近会话。
8. 空态/错误：一图 + 一句原因 + 一个主操作 + 一个兜底；禁止死胡同。
9. 删除重复入口/旧 tab；保留 URL/深链兼容（如有）。

**验收**

- 任一核心任务 ≤3 次点击；首次投屏 ≤2 个决策。
- 5 人可用性测试：4/5 能独立完成“投屏到电视”。
- 首页无滚动也能看到主操作；会话页工具条不遮内容矩形。
- 设置页 200% 字体不截断；TV 焦点顺序合理。

**追溯**：RN-38、RN-39、RN-40、RN-41、RN-47。

### FR-19 组件、动效与触感

**目标**：让界面“快、稳、可预期”，不靠装饰。

**要求**

1. 组件必须有状态、尺寸、内容规则、无障碍属性；不允许页面自绘同类控件。
2. 动效 3 档：120ms（按压/淡入）、200ms（页面/弹层）、320ms（复杂转场）；统一 ease-out；不使用弹跳/闪烁。
3. 共享元素转场只用于“设备卡→会话”；不做全屏 3D/视差。
4. 触感：轻（点击）、中（长按/停止）、成功（连接成功）、警告（拒绝/错误）；不连续震动。
5. 焦点：TV/键盘焦点 2dp 高对比环 + 1.04 放大；焦点不丢失、不跳序。
6. 图标 24dp 线性、2dp 线宽；关键动作图标 + 文字，不只用图标。
7. 插画用代码绘制/现有 Canvas 风格；不引入大位图；空态插画不超过 2 色 + 品牌青绿。
8. 支持“减少动态效果”；系统设置开启时去掉非必要转场。

**验收**

- 组件视觉回归 0 意外差异；所有状态可复现。
- 120/200/320ms 与设计令牌一致；无 >400ms 阻塞转场。
- TV 焦点环 3 米可见；键盘 Tab 顺序合理。
- 触感不连发；关闭系统触感后不震动。

**追溯**：RN-43、RN-48。

### FR-20 无障碍、多端适配与 UI 验收

**目标**：手机、平板、PC、TV 都能用；无障碍不是补丁。

**要求**

1. WCAG 2.2 AA：正文 4.5:1、大字 3:1、触控 48dp、焦点可见、键盘可达。
2. TalkBack 朗读所有图标按钮/状态/错误；控制状态用文字+图标+颜色三重表达。
3. 200% 字体不截断；长设备名 2 行省略；横竖屏不丢主操作。
4. Light/Dark/System；高对比模式；不只靠红绿。
5. 断点：360/600/840/1280/1920；TV 1080p/720p/4:3/21:9；PC 最小 1024×720、高 DPI。
6. TV 5% 安全区、3 米可读、D-pad 全可达；PC 键盘快捷键（Esc 停止、F 全屏、Ctrl+± 缩放）。
7. 视觉回归矩阵：360dp/720p/1080p/4:3/21:9 + Light/Dark + 200% 字体。
8. UI 性能：首屏 <1s（本地）；页面切换 <200ms；无掉帧 >2 帧。

**验收**

- TalkBack 全流程可完成“看画面→授权→控制→停止”。
- 200% 字体 6 个核心页无截断；TV 3 米测试 5/5 可读。
- 对比度扫描 0 失败；焦点顺序 0 跳过。
- 视觉回归矩阵 0 未解释差异。

**追溯**：RN-30、RN-31、RN-42、RN-44、RN-45、RN-46、RN-50。

## 10. 架构与技术实现

### 10.1 A2P MVP 目标架构

```text
┌──────────────────────────────┐         AMRC TCP（双向）         ┌──────────────────────────────┐
│ PC 客户端（被控端）           │ ◄────── VIDEO ────────────────── │ Android 接收端（控制端）      │
│                              │                                  │                              │
│ ScreenCapture ──► VideoEnc   │ ────── VIDEO ──────────────────► │ VideoDec ──► SurfaceView     │
│ AudioSender  ──► AAC         │ ────── AUDIO ──────────────────► │ AudioDec ──► AudioTrack      │
│                              │                                  │                              │
│ ControlRouter ◄── CONTROL ─── │ ◄────── CONTROL(op=input) ────── │ TouchOverlay ──► ControlTx   │
│      │                       │                                  │      ▲                       │
│      ▼                       │ ────── CONTROL(op=result) ─────► │      │                       │
│ PcInputInjector (Robot)      │                                  │ ControlUi（授权/状态/停止）   │
└──────────────────────────────┘                                  └──────────────────────────────┘
```

关键点：

- **不新增 socket**：复用现有 TCP 全双工连接；
- **不新增帧类型**：复用 `CONTROL`，只加 op；
- **不新增 Android 权限**：不加 AccessibilityService；
- **不新增反向视频**：视频方向仍是 PC→Android；
- **PC 注入用现有 `Robot`**：`ScreenCapture.kt` 已持有 `Robot`，扩展输入方法即可。

### 10.2 P2A（v2.2）目标架构

```text
┌──────────────────────────────┐         AMRC TCP（双向）         ┌──────────────────────────────┐
│ Android 被控端                │ ────── VIDEO(H.264) ───────────► │ PC 控制端                     │
│                              │                                  │                              │
│ MediaProjection ──► MediaCodec│ ◄───── CONTROL(op=input) ─────── │ PcRemoteReceiver ──► Decoder  │
│ AccessibilityService ◄─ input │ ────── CONTROL(op=result) ─────► │      │                       │
│ ControlOverlay（被控标识）     │                                  │      ▼                       │
│                              │                                  │ RemoteAndroidWindow（工具条） │
└──────────────────────────────┘                                  └──────────────────────────────┘
```

P2A 不是第二条协议，而是同一 AMRC TCP 上的“反向视频 + 反向输入”会话模式：

- **Android 侧**：复用现有 `CaptureService` 的 MediaProjection/MediaCodec 发送能力；新增 `ControlAccessibilityService` 做手势/全局动作注入；新增被控端 overlay/通知。
- **PC 侧**：新增 `PcRemoteReceiver` 接收 `VIDEO/AUDIO`；新增 `AndroidVideoDecoder`（FFmpeg 优先、JCodec 回退）；新增 `RemoteAndroidWindow` 与工具条。
- **协议侧**：复用 `VIDEO/AUDIO/CONTROL`，不新增帧类型；`CONTROL` 增加 `direction/role` 字段。
- **权限侧**：P2A 必须 API 24+；API 22–23 只读；AccessibilityService 由用户手动开启，不能自动开启。
- **安全侧**：Android 端逐会话授权、常驻标识、1 秒停止；锁屏/安全窗口不注入。
- **构建侧**：P2A 用独立功能开关；反向视频/权限未就绪时不暴露入口，不影响 A2P 与投屏。

### 10.3 协议扩展

#### 10.3.1 能力位

| 位 | 名称 | 声明端 | 条件 |
| --- | --- | --- | --- |
| 0x04 | `TOUCH_INPUT` | PC + Android | 旧位；仅兼容，不得单独授权控制，也不得单独显示控制入口 |
| 0x08 | `CONTROL_A2P` | PC + Android | PC“允许被控制”开关开启；Android 有直接触控 UI；安全会话；双方显式声明 |
| 0x10 | `CONTROL_P2A` | PC + Android | PC 有远程 Android 接收端/解码器；Android API 24+、AccessibilityService 可开启、MediaProjection+FGS 可用；安全会话；双方显式声明 |

> 新位只加在 `Capability` 里，不改 20 字节帧头；老端不认识新位时按现有规则忽略。`ALL` 是否包含新位由实现决定，但生产握手应显式声明，不依赖 `ALL`。

#### 10.3.2 CONTROL 新 op

| op | 方向 | 字段 | 说明 |
| --- | --- | --- | --- |
| `control_request` | 双向 | `direction=a2p/p2a`、`role=controller/controlled`、`from`、`sid`、`requestId`、`nonce`、`controllerType=phone/tablet/desktop/tv` | 请求控制；direction 决定谁控谁；controllerType 只表示控制端形态 |
| `control_result` | 双向 | `direction`、`requestId`、`nonce`、`allow=1/0`、`reason` | 被控端授权结果；必须回传同一 requestId+nonce |
| `control_stop` | 双向 | `direction`、`requestId`、`reason=user/timeout/lock/error/conflict/projection_revoked/accessibility_revoked` | 停止当前方向；旧 requestId 不得再次授权 |
| `input` | 双向 | `direction`、`requestId`、`seq`、`kind`、`action`、`x`、`y`、`pid`、`btn`、`dy`、`t` | 输入事件；方向/requestId 必须与 ACTIVE 一致；`kind=global` 仅 P2A |
| `input_stats` | 双向 | `direction`、`requestId`、`seq`、`injected`、`latencyMs`、`dropped`、`badPayload`、`badEvent` | 统计/诊断；`badPayload` 为整帧拒绝数，`badEvent` 为未知 kind/action 数 |

**兼容处理**：`SessionControl.decode` 当前只解析 `op/from/allow`，新字段会被丢弃；实现时应新增 `ControlPacket` 编解码器，按 `op` 分发，保留旧 `SessionControl` 不变。未知 op 继续忽略。

> **字段口径**：`controllerType` 只表示控制端形态；`kind` 只表示输入事件类型。`kind=global` 仅 P2A 合法，A2P 收到按 `bad_event` 拒绝。`requestId` 16–64B，`nonce` 16–32B base64url，由被控端生成、控制器原样回传；二者都必须进入 `control_result` 回传校验。

#### 10.3.3 事件示例

```text
# A2P：Android 控 PC
op=control_request&direction=a2p&role=controller&from=phone&sid=s1&requestId=r1&nonce=n1&controllerType=tablet
op=control_result&direction=a2p&requestId=r1&nonce=n1&allow=1&reason=ok
op=input&direction=a2p&requestId=r1&seq=42&kind=tap&action=down&x=0.4231&y=0.3187&pid=0&btn=left&t=123456
op=input&direction=a2p&requestId=r1&seq=43&kind=tap&action=up&x=0.4231&y=0.3187&pid=0&btn=left&t=123502
op=control_stop&direction=a2p&requestId=r1&reason=user

# P2A：PC 控 Android
op=control_request&direction=p2a&role=controller&from=pc&sid=s2&requestId=r2&nonce=n2&controllerType=desktop
op=control_result&direction=p2a&requestId=r2&nonce=n2&allow=1&reason=ok
op=input&direction=p2a&requestId=r2&seq=7&kind=tap&action=down&x=0.31&y=0.62&pid=0&btn=left&t=223456
op=input&direction=p2a&requestId=r2&seq=8&kind=global&action=back&t=223612
op=control_stop&direction=p2a&requestId=r2&reason=user
```

### 10.4 坐标映射算法

**A2P：Android 视频内容 → PC 主屏**

```text
Android:
  content = videoContentRect()            // 去掉黑边/工具栏/系统栏
  nx = (touchX - content.left) / content.width
  ny = (touchY - content.top) / content.height
  clamp(nx, 0..1), clamp(ny, 0..1)

PC:
  screenX = round(nx * primaryScreen.width)
  screenY = round(ny * primaryScreen.height)
  Robot.mouseMove(screenX, screenY)
```

**P2A：PC 视频内容 → Android 屏幕**

```text
PC:
  content = remoteAndroidContentRect()    // PC 窗口内视频内容，去掉黑边/工具条
  nx = (mouseX - content.left) / content.width
  ny = (mouseY - content.top) / content.height
  clamp(nx, 0..1), clamp(ny, 0..1)

Android:
  screenX = round(nx * displayWidth)
  screenY = round(ny * displayHeight)
  dispatchGesture(Path.moveTo(screenX, screenY), ...)
```

要求：

- 以**视频内容矩形**为基准，不用 `SurfaceView` 全尺寸；
- 旋转后重新测量 `content`；旋转中的事件丢弃并提示；
- A2P 只主屏；P2A 只 Android 主显示；多显示器 P1；
- P2A 的 MediaProjection 帧若包含系统栏，按完整帧映射；若窗口裁掉系统栏，按裁切后的内容矩形补偿；
- 2px 误差用四角/中心/边缘用例验收。

### 10.5 手势状态机

```text
IDLE
  │ down
  ▼
PRESSED ── move > slop ──► DRAGGING ── up ──► CLICK_END
  │ up (short)                │
  ▼                           ▼
CLICK                       DRAG_END
  │ long press
  ▼
RIGHT_CLICK
```

- `slop` 建议 8dp；长按 500ms；
- 拖拽中每 16–33ms 发一个 move；
- 双指滚动独立状态，不与拖拽混用；
- 任何 `cancel`/停止/断线 → 发 `up`/`cancel` + PC `releaseAll()`。

### 10.6 PC 注入实现

- 复用 `ScreenCapture.kt` 的 `Robot` 实例（或新建 `Robot`，二选一，需保证线程安全）；
- `PcInputInjector` 串行化所有注入调用，避免多线程鼠标事件交错；
- `Robot.mouseMove` / `mousePress` / `mouseRelease` / `mouseWheel`；
- `releaseAll()` 在 `finally` 与停止路径调用；
- MVP 不做键盘/文本；P1 文本用 Unicode `SendInput` 或剪贴板粘贴，需单独安全评审；
- 锁屏/UAC：捕获 `AWTException`/无响应，停止控制并提示，不重试。

### 10.7 Android 控制 UI 实现

- 在接收页 `SurfaceView` 上叠加 `ControlOverlayView`（平台 View，不引入 AndroidX）；
- `onTouchEvent` + `GestureDetector`/自定义状态机；
- 底部工具条独立于视频，不遮挡内容矩形；
- 控制态通过 `ReceiverSession.sendControl()` 发送；该通道已存在；
- 收到 `control_result/control_stop/input_stats` 更新 UI；
- 控制中保持屏幕常亮（现有投屏已可能持有 WakeLock；复用）。

### 10.8 代码落点（建议，不含实现）

| 模块 | 文件 | 改动 |
| --- | --- | --- |
| 协议 | `protocol-core/.../SessionControl.kt` | 保留旧 op；新增 `ControlPacket` 或独立编解码 |
| 协议 | `protocol-core/.../Handshake.kt` | 新增 `CONTROL_A2P/CONTROL_P2A` 位；`TOUCH_INPUT` 保留 |
| Android | `app/.../receiver/ReceiverSession.kt` | 握手声明、双向控制状态机、input 路由、发送 result/stats |
| Android | `app/.../receiver/ReceiverActivity.kt` | A2P 控制入口/工具条/状态提示 |
| Android | `app/.../control/ControlOverlayView.kt`（新） | A2P 触摸手势与坐标归一化 |
| Android | `app/.../control/ControlState.kt`（新） | 双向状态机/错误码 |
| Android | `app/.../control/ControlAccessibilityService.kt`（新） | P2A 手势/全局动作注入；不读节点树 |
| Android | `app/.../control/P2aConsentActivity.kt`（新） | P2A 被控授权/倒计时/常驻标识 |
| Android | `app/.../control/ControlOverlayBanner.kt`（新） | P2A 被控 overlay |
| Android | `app/.../sender/CaptureService.kt` | P2A 反向视频发送开关/能力声明 |
| PC | `pc-client/.../SenderEngine.kt` | 声明能力、接收 input、发送 result/stats |
| PC | `pc-client/.../input/PcInputInjector.kt`（新） | A2P Robot 注入/释放 |
| PC | `pc-client/.../input/CoordinateMapper.kt`（新） | A2P 归一化→屏幕坐标 |
| PC | `pc-client/.../receiver/PcRemoteReceiver.kt`（新） | P2A 反向视频接收/会话 |
| PC | `pc-client/.../receiver/AndroidVideoDecoder.kt`（新） | FFmpeg/JCodec 解码 |
| PC | `pc-client/.../ui/RemoteAndroidWindow.kt`（新） | P2A 视频窗口/工具条 |
| PC | `pc-client/.../ui/ControlConsentDialog.kt`（新） | A2P 授权弹窗 |
| PC | `pc-client/.../ui/ControlIndicator.kt`（新） | A2P 置顶指示/停止 |
| UI | `app/.../ui/theme/Tokens.kt`（新） | Raw/Semantic/Component 三层令牌 |
| UI | `app/.../ui/components/*`（新） | 20+ 组件与状态 |
| UI | `pc-client/.../ui/theme/*`（新） | PC 端同源令牌/组件 |
| 文档 | `docs/protocol/AirMirror-协议-私有通道线协议-v1.md` | 追加 CONTROL op/能力位语义，不改帧头 |

### 10.9 架构决策记录（ADR）

| ADR | 决策 | 理由 | 代价 |
| --- | --- | --- | --- |
| ADR-01 | 复用 `CONTROL` op，不新增帧类型 | 线协议冻结；未知 type 必须断连，新增 type 会破老端 | 载荷是字符串，需严格校验 |
| ADR-02 | A2P 首发、P2A 阶段二，两者都做 | A2P 现有视频闭环；P2A 需反向视频但产品已确认必做 | 总工期变长，需分版本 |
| ADR-03 | PC 注入用 `Robot`，不引入驱动 | 已有依赖；用户态可用；无额外安装 | 不能处理 UAC/锁屏 |
| ADR-04 | 坐标归一化，不传像素 | 分辨率/旋转/letterbox 解耦 | 需内容矩形测量 |
| ADR-05 | 控制默认关闭、逐会话授权 | 控制风险高于投屏 | 多一步确认 |
| ADR-06 | 控制与视频解耦验收 | T06402 未收口；控制不能掩盖首帧问题 | 发布说明需写已知问题 |
| ADR-07 | 双向互斥，不排队 | 防止控制回环/双光标/误操作 | 切换需停止+重新授权 |
| ADR-08 | P2A 用最小 AccessibilityService，不读节点树 | 降低隐私与审核风险 | 文本/复杂控件 P1 再评估 |
| ADR-09 | UI 2.0 先令牌/组件，再页面 | 避免页面各写一套 | 前期设计/改造成本 |
| ADR-10 | P2A 反向视频复用 `VIDEO` 帧 | 不破线协议 | PC 需新增解码/接收端 |

---

## 11. UI 升级方案

### 11.1 设计原则

- **控制是一个模式，不是一排按钮。** 进入控制后，界面变“触控板”，退出恢复“播放器”。
- **双端可见。** 被控端和控制器都必须有常驻状态，不能只在一端提示。
- **不遮挡内容。** 工具条/指示条放在安全区，3 米可读，不压字幕/画面关键区。
- **颜色只表达状态。** 青绿=可用/品牌；红色=正在被控制/危险；琥珀=等待授权；不要用颜色作为唯一信息。
- **默认极简。** 未进入控制时只多一个入口；进入后最多 4 个主操作。

### 11.2 视觉令牌（唯一来源）

| 类别 | 令牌组 | 唯一来源 |
| --- | --- | --- |
| 颜色 | `bg/surface/surfaceElevated/border/text/accent/danger/warning/success` | §11.9.1 |
| 字体 | Display/H1/H2/H3/Body/BodyS/Caption/Overline/TV | §11.9.2 |
| 间距/圆角/阴影 | 4/8 网格、8–28 圆角、0–3 阴影 | §11.9.3 |
| 动效 | 120/200/320ms | §11.9.3 |

> **v1.2 删除旧十六进制表**：v1.1 的 `#0B1F3A / #17C3B2` 与 §11.9.1 的 `#071A2F / #19D3C5` 并存会造成实现二选一。v1.2 起颜色/字体/间距/圆角/动效一律以 §11.9.1–§11.9.3 为唯一来源；旧值只用于历史截图对照，不得进入新页面、Demo 或代码。

### 11.3 Android 控制端

**入口（未控制）**

```text
┌────────────────────────────────────┐
│  PC 画面                           │
│                                    │
│  [ 控制这台电脑 ]   ← 底部安全区   │
└────────────────────────────────────┘
```

**控制中**

```text
┌────────────────────────────────────┐
│ ● 正在控制 PC · DESKTOP-ABC        │
│                                    │
│  PC 画面（内容矩形）                │
│                                    │
│      [退出] [手势] [停止]           │
└────────────────────────────────────┘
```

**要求**

- **默认直接触控**：画面即触控面；工具条只有退出/手势/停止，不提供左键/右键/滚动按钮替代手势；触控板模式 P1。
- 工具条高 56–64dp，半透明 surface，3 秒无操作自动淡出；点击画面恢复。
- 停止按钮固定右侧，48dp；红色 danger；有 contentDescription。
- 控制中顶部状态条常驻，不自动淡出。
- 触控点显示 24dp 半透明圆点，150ms 淡出；不遮挡内容。
- 横屏/竖屏都保持工具条在底部安全区；平板 1080p 字号 ≥24sp。

### 11.4 PC 被控端

**授权弹窗**

```text
┌──────────────────────────────────────┐
│  允许这台设备控制电脑？               │
│  设备：Pixel 7（来自 192.168.1.***）  │
│  • 点击、拖拽、滚动                  │
│  • 可见屏幕画面，但不通过 API 读取窗口文本、文件、剪贴板；不录屏 │
│  • 控制中会显示“正在被控制”          │
│  • 可随时停止                        │
│  30 秒后自动拒绝                     │
│        [拒绝]          [允许控制]     │
└──────────────────────────────────────┘
```

**控制中指示条**

```text
┌ ● 正在被控制 · Pixel 7        [停止控制] ┐
│  投屏窗口保持原样，不遮挡内容             │
└──────────────────────────────────────────┘
```

**要求**

- 弹窗居中，不遮挡投屏主画面；默认焦点“拒绝”。
- 指示条 always-on-top，高 40–48px，贴屏幕顶部安全区；不抢焦点。
- 停止后 3 秒“控制已停止”提示，随后隐藏。
- 托盘菜单：`停止控制`、`允许被控制`开关、`控制记录`。
- 错误卡：错误码 + 原因 + “重试/关闭”。

### 11.5 状态与文案

| 状态 | Android 端 | PC 端 | 文案要求 |
| --- | --- | --- | --- |
| 可控制 | 显示“控制这台电脑” | 总开关开 | 说明“需要电脑确认” |
| 等待授权 | “等待电脑确认…” + 取消 | 授权弹窗 + 倒计时 | 30 秒超时 |
| 已拒绝 | “电脑拒绝了控制” + 重试 | “已拒绝” | 不反复弹 |
| 控制中 | 顶部红点 + 工具条 | 置顶红点 + 停止 | 双端可见 |
| 已停止 | “控制已停止” | “控制已停止” | 3 秒后恢复 |
| 权限/兼容失败 | “当前设备不支持控制” | “当前桌面不支持控制” | 原因 + 下一步 |
| 断线 | “连接已断开，控制已停止” | 同上 | 不自动重控 |
| 锁定/UAC | “电脑已锁定，控制停止” | 同上 | 不重试 |

### 11.6 无障碍与十英尺

- 所有可交互控件 48dp 可点区；TV/平板焦点环 2dp、1.04 放大；
- 控制状态用文字 + 图标 + 颜色三重表达，不能只靠红点；
- TalkBack 朗读“正在控制电脑”“停止控制”“等待电脑确认”；
- 200% 字体不截断；英文长设备名 2 行省略；
- 动效 120/200/320ms 三档；支持“减少动态效果”；不使用闪烁。

---

### 11.7 整体 UI 2.0 目标：不是换肤

UI 2.0 要解决的不是“好不好看”，而是四个更底层的问题：

| 问题 | 现状 | UI 2.0 目标 |
| --- | --- | --- |
| 看不懂 | 功能入口多、术语多、首次使用靠猜 | 新用户 3 秒内说出“投屏/接收”，首页只有一个主操作 |
| 找不到 | Tab/弹窗/二级页分散 | 连接 / 会话 / 设置与安全 三段式，核心任务 ≤3 击 |
| 不信任 | 控制/权限/错误状态说不清 | 授权、被控、停止、失败全部可见、可解释、可恢复 |
| 不一致 | 页面各自写颜色/按钮/间距 | 三层令牌 + 20+ 组件，三端同源 |

**八条原则**

1. **一屏一个主操作**：主按钮只有一个；次级动作放工具条/更多，不抢主按钮。
2. **内容优先**：视频/设备/会话是主角；导航和装饰退后。
3. **状态可见**：连接中、等待授权、控制中、已停止、失败，都要有稳定文案与视觉。
4. **渐进披露**：首屏只给必要信息；高级设置、诊断、多设备后置。
5. **平台原生**：Android 像 Android，Windows 像 Windows，TV 像 TV；品牌一致，不要求像素一致。
6. **克制动效**：动效解释空间/因果，不做装饰；120/200/320ms 三档。
7. **无障碍即质量**：对比度、字体缩放、TalkBack、D-pad/键盘焦点是验收项，不是补丁。
8. **可度量**：每个改版都要有任务成功、误触、时长、对比度指标。

### 11.8 行业顶流基准：学结构，不抄皮肤

| 参考 | 学什么 | 不学什么 |
| --- | --- | --- |
| **Apple HIG** | 目标感、能动性、责任感、熟悉感、简洁、匠心；权限先解释再请求 | 不复制 Liquid Glass/半透明堆叠；性能与可读性优先 |
| **Material 3** | 颜色角色、状态层、组件状态、自适应布局、物理动效 | 不盲目跟随动态取色，保持 AirMirror 品牌色 |
| **Google Home** | 设备卡、房间分组、在线/离线状态、首屏直达设备 | 不要账号墙/家庭邀请的复杂度 |
| **Apple TV Remote** | 触控面、极简、触感反馈、单手操作 | 不做“只有手势没有按钮”的无障碍反例 |
| **TeamViewer** | 设备列表、会话工具条、连接质量、授权/会话状态 | 不学企业级参数密度/多级菜单 |
| **AnyDesk** | 快速连接、极简首页、状态优先 | 不学“ID 优先”的陌生连接模型 |
| **RustDesk** | 简洁深色 UI、会话工具条、连接状态 | 不学桌面端的工具条堆叠 |
| **Microsoft Remote Desktop** | 工作区、设备分组、多会话、PC 信息架构 | 不学凭据/网关的复杂配置 |
| **Moonlight / Parsec** | 全屏沉浸、HUD、低延迟状态、输入优先 | 不学游戏 RGB/高饱和视觉 |
| **Spotify** | 内容层级、底部导航、常驻播放条、深色内容 | 不学内容密度/推荐流 |
| **Linear** | 字体层级、深色模式、克制动效、信息密度 | 不学纯生产力工具的冷感 |
| **Airbnb** | 卡片、图片层级、信任信息、空态引导 | 不学营销式大图/促销模块 |

> 只参考公开设计系统与产品界面的**结构与交互规律**；不复制截图、图标、插画、代码或品牌资产。

### 11.9 设计系统：Deep Current / 深海流光

**品牌方向**：深海蓝底 + 青绿光，像“水流/信号”而不是“科技黑”。延续 v1.1 的深海蓝/青绿方向，但具体色值一律以 §11.9.1 的 Dark/Light 令牌为准，不再引用旧 `#0B1F3A / #17C3B2` 表。

#### 11.9.1 颜色令牌

| Token | Dark | Light | 用途 |
| --- | --- | --- | --- |
| `bg` | `#071A2F` | `#F6FAFD` | 页面底色 |
| `surface` | `#0F2A45` | `#FFFFFF` | 卡片/面板 |
| `surfaceElevated` | `#153654` | `#EDF5FA` | 浮层/工具条 |
| `border` | `#26FFFFFF` | `#DCE8F0` | 分隔/描边 |
| `textPrimary` | `#F2FBFF` | `#0B1F3A` | 主文字 |
| `textSecondary` | `#A9C3D6` | `#52697D` | 次级文字 |
| `accent` | `#19D3C5` | `#0E9F95` | 品牌/主操作 |
| `accentPressed` | `#0FA9A0` | `#0B7F78` | 按压态 |
| `danger` | `#FF6B6B` | `#D92D20` | 停止/被控/错误 |
| `warning` | `#FFB84D` | `#B54708` | 等待授权/权限缺失 |
| `success` | `#43D17A` | `#067647` | 连接成功/已授权 |

规则：

- 不用纯黑 `#000000`；Dark 用深蓝黑，避免 OLED 拖影。
- 不用红绿作为唯一状态；必须配文字/图标。
- 正文对比 ≥4.5:1；大字 ≥3:1；焦点环 ≥3:1。
- 页面禁止硬编码色值；一律走 Semantic Token。

#### 11.9.2 字体与排版

| 样式 | 字号/行高 | 用途 |
| --- | --- | --- |
| Display | 32/40 | 首页品牌/大数字 |
| H1 | 28/36 | 页面标题 |
| H2 | 24/32 | 区块标题 |
| H3 | 20/28 | 卡片标题 |
| Body | 16/24 | 正文/表单 |
| BodyS | 14/20 | 次级信息/列表 |
| Caption | 12/16 | 辅助说明/时间 |
| Overline | 11/16 | 标签/分组 |
| TV Title | 40/48 | 电视标题 |
| TV Body | 24/32 | 电视正文 |

- 系统字体：Android Roboto/系统默认，Windows Segoe UI Variable，TV 系统 sans；不引入自定义字体包。
- 正文最小 14sp；TV 正文 24sp；按钮 16sp/600。
- 数字用 tabular figures（延迟/码率/计时不跳动）。

#### 11.9.3 间距、圆角、阴影

- 4pt 基础网格；常用 4/8/12/16/24/32/48。
- 手机边距 16dp；平板 24dp；PC 32px；TV 5% 安全区。
- 圆角：8（小）、12（中）、16（大）、20（胶囊）、28（底部弹层）。
- 阴影 0–3 级；Dark 用 surface tint，不用纯黑大阴影；TV 不用模糊阴影。
- 图标 24dp，2dp 线宽；激活态填充；关键动作图标+文字。

#### 11.9.4 动效与触感

| 场景 | 时长 | 曲线 | 说明 |
| --- | --- | --- | --- |
| 按压/勾选 | 120ms | ease-out | 立即反馈 |
| 页面/弹层 | 200ms | ease-out | 不阻塞 |
| 设备卡→会话 | 320ms | ease-in-out | 共享元素 |
| 错误/停止 | 200ms | ease-out | 不弹跳 |

- 触感：轻（点击）、中（长按/停止）、成功（连接成功）、警告（拒绝/错误）。
- 支持“减少动态效果”；关闭后去掉非必要转场/缩放。
- 禁止：全屏 3D、视差滚动、持续闪烁、彩色渐变文字。

### 11.10 信息架构与页面重构

```text
AirMirror
├─ 连接
│  ├─ 首页（投屏 / 接收）
│  ├─ 发现设备
│  ├─ 扫码 / 投屏码
│  └─ 最近设备
├─ 会话
│  ├─ 投屏（只读）
│  ├─ A2P 控制（手机控 PC）
│  ├─ P2A 远程 Android（PC 控 Android）
│  └─ 授权 / 被控标识 / 停止
└─ 设置与安全
   ├─ 通用（主题/语言/关于）
   ├─ 控制与安全（默认关闭/信任中心/最近会话）
   ├─ 无障碍（权限向导/TalkBack/字体）
   ├─ 诊断（首帧/延迟/丢帧/日志）
   └─ 关于/帮助
```

#### 11.10.1 移动端首页

```text
┌────────────────────────────────────┐
│ AirMirror            [LAN ●] [⚙]  │
│                                    │
│   [ 投屏 ]  [ 接收 ]                │  ← 分段控件，唯一主操作
│                                    │
│   最近设备                          │
│   ┌──────────────┐ ┌──────────────┐│
│   │ TV · 客厅     │ │ 手机 · 我的   ││
│   │ 在线 · 2.4G   │ │ 最近 2 天     ││
│   └──────────────┘ └──────────────┘│
│                                    │
│   [扫码连接]      [输入投屏码]      │
│                                    │
│   发现附近设备…                     │
└────────────────────────────────────┘
  首页        设备        设置
```

规则：首屏不滚动也能看到主操作；最近设备最多 2 个；没有设备时直接显示“扫码/输码”兜底，不先弹教程。

#### 11.10.2 发现设备

```text
┌────────────────────────────────────┐
│ ← 发现设备                 [刷新]  │
│ [全部] [在线] [最近] [收藏]         │
│                                    │
│ ┌────────────────────────────────┐ │
│ │ ● TV · 客厅          在线 2.4G │ │
│ │   192.168.1.***        [连接]  │ │
│ └────────────────────────────────┘ │
│ ┌────────────────────────────────┐ │
│ │ ○ 手机 · 我的        最近 2 天 │ │
│ │   上次投屏 18:42       [连接]  │ │
│ └────────────────────────────────┘ │
│                                    │
│ 找不到？[手动输入 IP] [扫码]        │
└────────────────────────────────────┘
```

#### 11.10.3 接收页（手机/平板/TV）

```text
┌────────────────────────────────────┐
│ AirMirror · 等待连接                │
│                                    │
│        ┌──────────────┐            │
│        │   QR CODE    │            │
│        └──────────────┘            │
│         投屏码  482 913             │
│                                    │
│  [控制这台电脑]（A2P，默认隐藏）     │
│  网络：192.168.1.*** · 2.4G         │
└────────────────────────────────────┘
```

TV：二维码 200/240dp 分档，投屏码 6 位大字号，5% 安全区，2dp 焦点环；不显示手机端的小字说明。

#### 11.10.4 会话页（A2P）

```text
┌────────────────────────────────────┐
│ ● 手机控制电脑 · DESKTOP-ABC   [×] │
│                                    │
│          PC 画面（letterbox）       │
│                                    │
│ [退出] [左键] [右键] [滚动] [停止] │
└────────────────────────────────────┘
```

#### 11.10.5 会话页（P2A）

```text
┌────────────────────────────────────┐
│ ← 远程 Android · Pixel 7     [×]   │
│ [Back] [Home] [Recents] [画质]     │
│                                    │
│          Android 屏幕               │
│                                    │
│ ● PC 正在控制 · [停止]              │
└────────────────────────────────────┘
```

P2A 的“被控标识”在 Android 端用 Accessibility overlay 常驻；PC 端工具条不超过 5 个主操作。

#### 11.10.6 PC 客户端

```text
┌──────────────┬──────────────────────────────┐
│ AirMirror    │  投屏发送 / 远程 Android       │
│              │                              │
│ ● 设备        │  ┌────────────────────────┐  │
│   客厅 TV     │  │                        │  │
│   手机        │  │     视频 / 空态        │  │
│              │  │                        │  │
│ ● 会话        │  └────────────────────────┘  │
│   进行中 1    │  [停止] [画质] [诊断]         │
│              │                              │
│ ● 设置        │                              │
└──────────────┴──────────────────────────────┘
```

PC 默认 Light 主题，跟随系统；支持 1024×720 起，窗口缩放不挤压工具条。

#### 11.10.7 TV 首页

```text
┌────────────────────────────────────┐
│             AirMirror              │
│                                    │
│  ┌──────────┐ ┌──────────┐         │
│  │  投屏     │ │  接收     │         │
│  └──────────┘ └──────────┘         │
│  ┌──────────┐                       │
│  │  设置     │                       │
│  └──────────┘                       │
│  最近：TV · 客厅   [连接]           │
└────────────────────────────────────┘
```

TV 不展示底部导航；用方向键在卡片间移动；标题 40sp，正文 24sp；3 米可读。

#### 11.10.8 设置与信任中心

```text
┌────────────────────────────────────┐
│ ← 设置与安全                        │
│ 通用           主题/语言/关于   ›   │
│ 控制与安全     默认关闭 [开关]  ›   │
│ 信任中心       3 台设备         ›   │
│ 无障碍         权限向导         ›   │
│ 诊断           首帧/延迟        ›   │
│ 帮助           常见问题         ›   │
└────────────────────────────────────┘
```

信任中心：设备名、最近使用、权限（只读/可控制）、撤销；撤销后下一次必须重新配对/授权。

### 11.11 组件、状态与无障碍

#### 11.11.1 组件清单（20+）

| 组件 | 关键状态 | 用途 |
| --- | --- | --- |
| PrimaryButton | default/pressed/disabled/loading | 唯一主操作 |
| SecondaryButton | default/pressed/disabled | 兜底/次要 |
| IconButton | default/pressed/focus/disabled | 工具条 |
| DeviceCard | online/offline/recent/selected | 设备列表 |
| StatusPill | online/waiting/controlling/error | 状态 |
| SessionBar | readonly/controlling/stopped | 会话常驻 |
| ControlDock | A2P/P2A/compact | 控制工具条 |
| BottomSheet | open/closed/dragging | 授权/设置 |
| Dialog | default/destructive/loading | 停止/拒绝 |
| Toast | info/success/warning/error | 轻提示 |
| Banner | info/warning/error | 页面级状态 |
| QRPanel | loading/ready/expired | 接收页 |
| CodeInput | empty/partial/error | 投屏码 |
| ProgressRing | determinate/indeterminate | 连接/首帧 |
| Skeleton | text/card/video | 加载 |
| EmptyState | no-device/no-network/no-result | 空态 |
| ErrorCard | retryable/fatal | 错误 |
| Slider | enabled/disabled | 画质/音量 |
| SegmentedControl | 2–4 segments | 投屏/接收 |
| Tooltip | hover/focus | 图标解释 |
| FocusRing | TV/keyboard | 焦点 |

#### 11.11.2 状态设计

- 加载：骨架/进度环，不用空白转圈超过 1 秒。
- 空态：一图 + 一句原因 + 一个主操作 + 一个兜底。
- 错误：错误码、原因、下一步、重试/返回；不显示异常类名/堆栈。
- 禁用：说明为什么禁用 + 怎么启用；不只灰掉。
- 成功：轻提示 + 状态变化；不用全屏庆祝动画。

#### 11.11.3 无障碍与多端

- TalkBack：所有图标按钮有 contentDescription；控制状态读“正在控制电脑/电脑正在控制”。
- 字体 200%：按钮不截断、列表行可换行、TV 字号不溢出。
- 对比度：正文 4.5:1、大字 3:1、焦点 3:1。
- 键盘/D-pad：Tab/方向键顺序合理；Esc 停止；F 全屏；Ctrl+± 缩放。
- 减少动态效果：系统开关生效；不因动效丢失状态。
- TV：5% 安全区、2dp 焦点环、1.04 放大、3 米可读。
- PC：高 DPI、窗口缩放、多显示器 P1；不把手机布局拉伸。

### 11.12 UI 2.0 验收、指标与上线节奏

#### 11.12.1 验收矩阵

| 维度 | 矩阵 |
| --- | --- |
| 尺寸 | 360dp 手机、600dp 平板、720p/1080p TV、1280×800/1920×1080 PC |
| 比例 | 16:9、4:3、21:9、竖屏 9:16 |
| 主题 | Light / Dark / System / 高对比 |
| 字体 | 100% / 150% / 200% |
| 输入 | 触摸 / 鼠标 / 键盘 / D-pad / TalkBack |
| 状态 | 加载 / 空 / 错 / 禁用 / 等待授权 / 控制中 / 已停止 |

#### 11.12.2 指标

| 指标 | 目标 | 方法 |
| --- | --- | --- |
| 首页 3 秒理解 | 5 人测试 ≥4 人说出“投屏/接收” | 可用性测试 |
| 首次投屏任务成功 | ≥90% | 5–8 人任务测试 |
| 核心任务点击数 | ≤3 | 任务路径 |
| 误触率 | ≤2% | 控制会话采样 |
| 对比度 | 0 失败 | 自动扫描 |
| 视觉回归 | 0 未解释差异 | 截图矩阵 |
| 页面切换 | <200ms | 本地帧计时 |
| 首屏 | <1s（本地） | 冷启动 |

#### 11.12.3 上线节奏

| 阶段 | 内容 | 人日 | 出口 |
| --- | --- | ---: | --- |
| UI-0 | UI 审计、基准、令牌、组件清单 | 5–8 | 设计系统评审通过 |
| UI-1 | 首页/发现/接收/会话/授权 | 8–12 | 核心路径可用 |
| UI-2 | PC 客户端/远程 Android 窗口 | 5–8 | PC 三态可用 |
| UI-3 | TV/设置/信任中心/诊断 | 5–8 | 三端一致 |
| UI-4 | 动效/无障碍/视觉回归/打磨 | 3–5 | UI 验收通过 |
| **合计** | | **26–41** | |

> UI 2.0 与 A2P/P2A 并行；UI-0/UI-1 必须先于 A2P 发布，UI-2/UI-3 可随 P2A 推进。UI 2.0 不是一次性大爆炸改版，按页面分批上线。

## 12. 客户体验提升

### 12.1 前后对比

| 时刻 | 现在 | v2.1 A2P | v2.2 P2A | UI 2.0 |
| --- | --- | --- | --- | --- |
| 看到画面 | 只能看 | 手机可点 PC | PC 可看 Android | 首页 3 秒懂、设备卡直连 |
| 暂停/切应用 | 走回 PC/找遥控器 | 手机点一下 | PC 鼠标/键盘操作 | 会话工具条自动隐藏 |
| 拖进度条 | 回 PC | 手机拖 | PC 拖 | 内容矩形不偏 |
| 怕被控制 | 没有控制功能 | PC 授权 + 双端可见 | Android 授权 + overlay | 授权页说清“谁/能做什么/怎么停” |
| 出错 | 不知道原因 | 错误码 + 下一步 | 同左 | 一图一因一动作 |
| 控制结束 | 无 | 1 秒释放鼠标 | 1 秒释放手势/按键 | 状态条 3 秒收起 |
| 视觉 | 页面各写一套 | 控制态统一 | 控制态统一 | 令牌/组件/三端统一 |

### 12.2 关键体验时刻

**A2P**

1. **入口**：只多一个“控制这台电脑”，不改变投屏主路径。
2. **授权**：PC 弹窗说清“谁、能做什么、怎么停”，30 秒默认拒绝。
3. **首次点击**：手机点哪，PC 光标到哪；2px 内；无“盲点”。
4. **控制中**：双端红点/状态条；工具条不挡内容；可随时停。
5. **退出**：1 秒释放；不卡键；不自动重控；投屏继续。

**P2A**

1. **入口**：PC “远程 Android”工作区，与投屏发送并列；不藏在二级菜单。
2. **授权**：Android 弹窗 + 30 秒倒计时；默认拒绝；已信任也不自动允许。
3. **首次点击**：PC 点哪，Android 屏幕对应位置响应；2px 内。
4. **控制中**：Android 常驻 overlay；PC 工具条 ≤5 个主操作；锁屏/安全窗口停止。
5. **退出**：PC 释放按键、Android 释放手势；不出现“按住不放”。

### 12.3 体验指标

| 指标 | 目标 | 采集 |
| --- | --- | --- |
| A2P 控制入口点击率 | 有控制需求的会话 ≥30%（试运营观察） | 本地计数 |
| A2P 授权成功率 | ≥90%（请求后允许） | 本地计数 |
| P2A 权限向导完成率 | ≥70%（进入向导后开启成功） | 本地计数 |
| P2A 授权成功率 | ≥85% | 本地计数 |
| 首次输入生效 | ≤2 秒（授权后第一次点击） | 时间戳 |
| 控制指令 P95 | ≤100ms（A2P/P2A 各自） | 发送→注入完成 |
| 注入成功率 | ≥99% | 注入/失败计数 |
| 卡键/卡鼠标/卡手势 | 0 次/30 分钟 | releaseAll 计数 |
| 控制中止率 | ≤5%（非用户主动） | 错误码统计 |
| 首页 3 秒理解 | 5 人 ≥4 人 | 可用性测试 |
| 首次投屏任务成功 | ≥90% | 任务测试 |

### 12.4 文案原则

- 一句话说原因，一句话说动作；不写技术名词。
- 例：
  - “电脑拒绝了控制。你可以让电脑端点‘允许控制’再试。”
  - “电脑已锁定，控制已停止。解锁后可重新请求。”
  - “手机没有开启无障碍，无法被控制。去设置开启后可重试。”
  - “当前界面不支持控制。你仍然可以继续投屏。”
- 禁止：“inject failed”“AccessibilityService null”“ERROR 500”。

### 12.5 UI 2.0 带来的体验提升

- **首页**：从“功能入口墙”变成“投屏/接收 + 最近设备”，首屏就知道下一步。
- **设备**：从纯文字列表变成设备卡 + 在线/最近/信号状态，找设备更快。
- **会话**：从“播放器 + 一堆按钮”变成沉浸视频 + 自动隐藏工具条，内容不被挡。
- **授权**：从模糊弹窗变成“设备名 + 操作范围 + 30 秒 + 停止”，信任成本更低。
- **设置**：从散落开关变成分组 + 信任中心 + 诊断，安全能力可找到、可撤销。
- **三端**：手机、PC、TV 同一套令牌/组件，不再像三个产品。

---

## 13. 功能扩展路线

### 13.1 P1（v2.3）

| 能力 | 说明 | 依赖 |
| --- | --- | --- |
| 文本/键盘 | A2P Android IME → PC Unicode；P2A PC 键盘 → Android 焦点输入 | `SendInput` Unicode / Accessibility 节点动作；安全评审 |
| 剪贴板 | 双向文本剪贴板；默认关闭；敏感内容提示 | 现有加密通道；隐私评审 |
| 多显示器 | PC 显示器选择；P2A Android 多显示（如有） | 显示器枚举 |
| 触控板模式 | 相对移动 + 加速度；适合手机小屏 | 手势设置 |
| 双指缩放/旋转 | A2P 映射 Ctrl+滚轮；P2A 映射双指 | 手势状态机 |
| 多设备 | 设备列表、最近设备、切换 | 设备注册表 |
| 文件传输 | 手机↔PC 文件/APK | 现有文件互传计划 |
| 游戏手柄 | Android 手柄/按键映射 → PC | 手柄 API |
| 控制 HUD | 延迟/注入成功率/码率 | 本地埋点 |
| 方向切换 | A2P↔P2A 一键停止+重授权 | FR-16 |

### 13.2 P2（v3.0/另立项目）

| 能力 | 说明 | 判断 |
| --- | --- | --- |
| 群控 | 一台控制器控多台 PC/Android | 会议/教室场景成立才做 |
| 会话接力 | 手机→平板切换控制 | 依赖多设备路由 |
| 浏览器控制 | 零安装浏览器触控板 | WebRTC/安全成本高 |
| 录制/截图 | 控制过程留证 | 隐私/存储责任重 |
| 跨网控制 | 公网/中继 | 与“局域网优先、无账号”冲突；不做 |
| A2A | Android 控制 Android | 价值弱；不做 |

### 13.3 不做清单

- 账号体系、云中转、广告、默认遥测；
- root/ADB/Shizuku 注入；
- 无人值守/隐藏控制；
- 读取窗口内容、键盘记录、剪贴板偷读；
- DRM 绕过、盗链、直播源；
- GPL/AGPL 代码并入 Apache-2.0 仓库；
- 第三方远控 SDK；
- 纯换肤/营销式大图首页。

---

## 14. 验收标准

### 14.1 功能验收

| ID | 验收项 | 通过线 | 追溯 |
| --- | --- | --- | --- |
| AC-01 | 能力协商 | 新 PC+新 Android 显示控制；老端/不支持端只读 | FR-01/10 |
| AC-02 | 默认关闭 | PC 总开关关闭时 0 注入；打开后才可请求 | FR-07/08 |
| AC-03 | 授权 | 30 秒超时拒绝；允许/拒绝行为正确；访客/明文 0 控制 | FR-02/08 |
| AC-04 | 点击 | 四角/中心/边缘点击误差 ≤2px；无双点/漏点 | FR-03/04/05 |
| AC-05 | 拖拽 | 1 秒连续拖拽不丢、不断；释放后无卡键 | FR-03/05 |
| AC-06 | 长按/右键 | 500ms 长按触发右键；不误触左键 | FR-03/05 |
| AC-07 | 滚动 | 双指上下滑触发滚轮；方向正确；无惯性漂移 | FR-03/05 |
| AC-08 | 双端指示 | 控制中双端常驻标识；1 秒内可停止 | FR-06/07 |
| AC-09 | 停止/释放 | 停止/断线/锁屏/切后台 1 秒内 `releaseAll()` | FR-05/08 |
| AC-10 | 错误码 | 授权/冲突/载荷/权限/生命周期错误均有原因+动作；控制失败投屏仍可用 | FR-09 |
| AC-11 | 无障碍 | TalkBack 可读控制状态/停止按钮；200% 字体不截断 | FR-06 |
| AC-12 | 兼容 | API 22/24/29/31/34 投屏正常；控制不可用只读 | FR-10 |
| AC-13 | P2A 反向视频 | PC 看到 Android 屏幕；旋转/切应用可见；30 分钟无花屏 | FR-13 |
| AC-14 | P2A 权限门 | API 24+ 可控制；API 22 只读；无障碍关闭时入口置灰 | FR-14/FR-10 |
| AC-15 | P2A 授权/标识 | Android 授权 30 秒超时；双端可见；1 秒停止 | FR-15 |
| AC-16 | 双向互斥 | A2P/P2A 不同时 ACTIVE；冲突拒绝；切换需重授权 | FR-16 |
| AC-17 | UI 令牌 | 页面无硬编码色值；Light/Dark 对比达标 | FR-17 |
| AC-18 | IA/页面 | 首页 3 秒懂；核心任务 ≤3 击；工具条不挡内容 | FR-18 |
| AC-19 | 无障碍 | TalkBack 全流程；200% 字体不截断；TV 3 米可读 | FR-20 |
| AC-20 | 视觉回归 | 360/720/1080/4:3/21:9 + Light/Dark 0 未解释差异 | FR-20 |
| AC-21 | 授权防刷 | 错 requestId/nonce 拒绝；60 秒第 4 次 `rate_limited` 不弹窗；连续 3 次拒绝 10 分钟冷却；单设备 10 分钟免打扰生效 | FR-02/09 |
| AC-22 | 载荷转义 | `%26/%3D/%25`、UTF-8 多字节、重复 key、未知 key、超长值：`bad_payload` 且 0 注入；`kind=global` 仅 P2A | FR-03/09 |
| AC-23 | UAC/锁屏 | PC 锁屏/UAC 0 注入；Android 息屏/锁屏 1 秒内 0 注入并释放；解锁后不自动恢复 | FR-05/08/14 |
| AC-24 | P2A 生命周期 | Android 14 FGS 通知可见；撤销 MediaProjection/无障碍关闭/进程被杀 1 秒内停止；PC 显示对应状态；重连必须重授权 | FR-13/14/15 |
| AC-25 | 单控制器/方向 | 同向第二请求 `control_busy`；反向请求 `control_direction_conflict`；旧 requestId/nonce `stale_request`；0 旧授权复用 | FR-16 |
| AC-26 | P2P 访客 | 访客/明文在 `AUTH_RESULT` 后由两端本地拒绝；断网/无服务端仍 0 控制 | FR-08 |

### 14.2 性能验收

| ID | 指标 | 通过线 | 方法 |
| --- | --- | --- | --- |
| PC-01 | 控制指令 P95 | ≤100ms | Android 发送时间 → PC 注入完成；LAN；≥300 样本 |
| PC-02 | 注入成功率 | ≥99% | injected / received |
| PC-03 | 30 分钟稳定 | 0 卡键/0 漂移/0 崩溃 | E AVD + Win10；60Hz |
| PC-04 | CPU 增量 | ≤3% | 控制开/关对比 |
| PC-05 | 内存增量 | ≤10MB/端 | 30 分钟 PSS/Working Set |
| PC-06 | 视频不回归 | 帧率/丢帧/首帧不因控制下降 | 控制开/关 A/B |
| PC-07 | P2A 首帧 | 中位 ≤3.0s（LAN，beta） | PC 接收端计时；1080p/720p 各 10 次 |
| PC-08 | P2A 控制 P95 | ≤100ms | PC 发送 → Android 注入完成；≥300 样本 |
| PC-09 | P2A 30 分钟 | 0 卡手势/0 崩溃/0 overlay 丢失 | 物理 Android/AVD + Win10 |
| PC-10 | UI 帧预算 | 页面切换 <200ms；首屏 <1s | 本地帧计时 |

### 14.3 测试矩阵

| 设备/环境 | 用例 | 状态 |
| --- | --- | --- |
| E AVD `emulator-5556`（API34，1920×1080） | 点击/拖拽/长按/滚动/旋转/停止/30min | 待实现后执行 |
| E AVD 720p（override 1280×720） | 坐标/工具条/字号 | 待执行 |
| E AVD 360dp（1080×2340） | 手机布局/工具条/TalkBack | 待执行 |
| Win10 PC | 全用例 | 待执行 |
| Win11 PC | 全用例 | 待环境 |
| 物理 Android 手机/平板 | 触摸/旋转/性能 | 待环境 |
| Android TV/盒子（仅遥控器） | 只读降级 | 待环境 |
| Android 手机（API34） | P2A 授权/点击/返回/30min | 待实现后执行 |
| Android 14（API34） | P2A MediaProjection/FGS 通知/撤销/锁屏/进程被杀 | 待实现后执行 |
| P2P 双端（无服务端） | 访客/明文本地拒绝、0 注入 | 待实现后执行 |
| Android TV/盒子（API34） | P2A 被控；PC 看屏幕；遥控器授权 | 待环境 |
| Android API24 设备 | P2A 最小可用 | 待环境 |
| Android API22 设备 | P2A 只读降级 | 待环境 |
| PC 接收端 Win10/11 | 反向视频/解码/工具条 | 待实现后执行 |
| UI 360dp/720p/1080p/4:3/21:9 | Light/Dark/200% 字体 | 待设计后执行 |

### 14.4 E AVD 复现基线

```powershell
# 仅作测试计划；当前 APK 尚未实现控制
$env:ANDROID_AVD_HOME = 'E:\Android\avd'
& 'E:\Android\sdk\emulator\emulator.exe' -avd airmirror_ui2 -port 5556
& 'E:\Android\sdk\platform-tools\adb.exe' -s emulator-5556 shell wm size
& 'E:\Android\sdk\platform-tools\adb.exe' -s emulator-5556 shell settings get secure enabled_accessibility_services
& 'E:\Android\sdk\platform-tools\adb.exe' -s emulator-5556 shell dumpsys accessibility
```

> A2P MVP **不需要** `enabled_accessibility_services`；上面的检查只用于证明我们不依赖无障碍。P2A 才需要。

---

## 15. 风险与依赖

| 编号 | 风险 | 影响 | 应对 |
| --- | --- | --- | --- |
| R1 | A2P 新单未建；T06405 原范围需重定为 P2A | 排期/责任不清 | 本 PRD 评审后建 A2P 单；T06405 改为 P2A 阶段二 |
| R2 | PC `Robot` 不能处理 UAC/锁屏/提权窗口 | 部分场景不可用 | 明确停止/提示；不承诺安全桌面 |
| R3 | 坐标映射受 letterbox/旋转/系统栏影响 | 点偏 | 内容矩形测量 + 2px 矩阵 + 旋转重算 |
| R4 | Android 端工具条遮挡画面/误触 | 体验差 | 安全区 + 自动淡出 + 返回确认 |
| R5 | 控制被滥用/社会工程 | 信任风险 | 默认关闭、逐会话授权、双端可见、访客禁止、审计 |
| R6 | 首帧 12.56s / 18-20 未达标 | 控制体验被视频拖累 | 先收口 T06402；控制只做 beta |
| R7 | Android TV 无触摸 | A2P 不能当控制器；P2A 可当被控端 | A2P 限手机/平板；TV D-pad P1；P2A 支持 TV 被控 |
| R8 | 物理设备/ Win11 环境缺失 | 验收不完整 | 明确“待环境”，不虚假标 verified |
| R9 | 许可证 | 合规 | 不复制 GPL/AGPL；只参考架构 |
| R10 | 产品方向与用户预期不一致 | 需求错位 | 用 A2P/P2A 方向裁决表让产品签字 |
| R11 | P2A 反向视频解码性能不足 | 卡顿/首帧慢 | FFmpeg 优先；720p30 起步；JCodec 仅兜底 |
| R12 | Android 无障碍被系统杀死/关闭 | P2A 中断 | 前台服务/overlay 检测；关闭即停止；向导重开 |
| R13 | 双向控制形成回环 | 双光标/误操作 | FR-16 互斥；冲突即拒绝 |
| R14 | UI 2.0 大改导致回归 | 老用户迷路/截图全红 | 分批上线；视觉回归；保留旧路径 1 版 |
| R15 | 照搬头部 App 不适配投屏场景 | 好看但难用 | 只学结构；3 秒/3 击/10-foot 验收 |
| R16 | 范围膨胀（两向+UI） | 交付延期 | 分 v2.1/v2.2；UI 与功能并行；发布门分阶段 |

### 15.1 依赖

- T06402：首次投屏冷启动断连/首帧超时；控制发布前必须收口或明确 beta 免责。
- T06405：原 PC→Android MVP；按本 PRD 重定为 P2A 阶段二；A2P 另建实施单。
- 现有 `TrustRegistry`、`PairingLink`、`MediaCipher`、`ReceiverSession.sendControl()`。
- 物理 Android 手机/平板、Win11、Android TV/盒子测试环境。

---

## 16. 实施计划与工作量

| 阶段 | 内容 | 人日 | 出口 |
| --- | --- | ---: | --- |
| M0 范围/UI 评审 | 产品确认 A2P+P2A 分期、UI 2.0 范围；T06405 重定 | 2–3 | 签字 |
| M1 UI 审计/设计系统 | 基准、令牌、组件清单、关键页线框 | 5–8 | UI-0 评审 |
| M2 A2P 协议/Android/PC | 能力位、状态机、触控 Overlay、PC 注入 | 12–18 | A2P 点击/拖拽/滚动 |
| M3 A2P 安全/UI/验证 | 授权、双端指示、错误码、E AVD+Win10 | 7–11 | v2.1 beta |
| M4 P2A 反向视频 | PC 接收端、解码、窗口、首帧 | 15–20 | PC 看到 Android |
| M5 P2A Accessibility/授权 | 权限向导、注入、overlay、Android 授权 | 15–25 | P2A 键鼠/返回/30min |
| M6 UI 页面落地 | 首页/发现/接收/会话/设置/诊断/PC/TV | 10–18 | UI 验收 |
| M7 联调/发布 | 两向互斥、回归、视觉矩阵、文档 | 9–12 | v2.2 beta |
| **合计** | | **75–115 人日** | 串行约 15–23 周；2–3 人并行约 8–14 周 |

> A2P 19–29 人日为 v1.0 估算；本表把 UI 2.0 与 P2A 纳入后总工作量上升。最终以拆单估算为准，不把本表当承诺。

### 16.1 发布门

**v2.1（A2P + UI 基础）**

1. AC-01～AC-12、AC-17～AC-20（A2P 相关）通过；
2. PC-01～PC-06 通过；
3. E AVD 三尺寸 + Win10 实机证据；
4. 0 未授权/访客/明文注入；
5. T06402 收口或发布说明明确 beta 免责；
6. 产品/安全/QA 会签。

**v2.2（P2A + UI 全量）**

1. AC-13～AC-20 全部通过；
2. PC-07～PC-10 通过；
3. 物理 Android 手机 + Android TV/盒子 + Win10/11 证据；
4. API 22 只读、API 24+ 控制；
5. 双向互斥/切换 0 回环；
6. 产品/安全/QA 会签。

---

## 17. 待决问题

| 编号 | 问题 | 建议 | 需要谁定 |
| --- | --- | --- | --- |
| Q1 | A2P/P2A 的版本节奏 | **A2P v2.1，P2A v2.2；两者都做，不砍 P2A** | 产品负责人 |
| Q2 | P2A 是否允许 API 22–23 控制？ | **不允许**；只读；API 24+ 才控制 | 产品/研发 |
| Q3 | UI 2.0 是“全量重做”还是“核心页优先”？ | **全量设计系统 + 分批页面**；先首页/会话/授权，再 PC/TV/设置 | 产品/设计 |
| Q4 | Light/Dark 默认策略 | **跟随系统**；TV 默认 Dark；PC 默认 Light | 设计 |
| Q5 | T06405 如何处理？ | **重定为 P2A 阶段二**；A2P 新建实施单，保留 T06355 溯源 | 项目管理 |
| Q6 | T06402 未收口时是否允许 beta？ | 允许 beta，发布说明写已知问题；不进入稳定版 | 发布负责人 |
| Q7 | P2A 文本/中文输入是否进首版？ | **不进**；P1 再做焦点输入/Unicode | 产品/研发 |
| Q8 | 多显示器/剪贴板/文件传输优先级 | 多显示器 > 剪贴板 > 文件传输 | 产品 |
| Q9 | UI 基准是否包括 Apple TV Remote/Google Home 等 | 包括；只学结构，不复制资产 | 设计/法务 |
| Q10 | A2P 已信任设备是否自动允许控制？ | **不允许**；每次会话确认 | 产品/安全 |

---

## 18. 追溯矩阵

### 18.1 RN → FR

| RN | FR | 版本 |
| --- | --- | --- |
| RN-01/02/04 | FR-01/02/07/12 | v2.1 |
| RN-07/08/13/14 | FR-03/04/05/06/07 | v2.1 |
| RN-15/27/28/29/35/36 | FR-08/10 | v2.1 |
| RN-16/20/21 | FR-11 | v2.1 |
| RN-30/31 | FR-06/11/20 | v2.1 |
| RN-05/06/09/10/11/12/18/19/23/24/33 | P1 | v2.3 |
| RN-03/25/32 | P2/NG | 后续 |
| RN-17 | T06402 | 发布依赖 |
| RN-22/26/34 | 不做/约束 | — |
| RN-37/38/42/48/49 | FR-17 | v2.1 基础 |
| RN-38/39/40/41/47 | FR-18 | v2.1 |
| RN-43/48 | FR-19 | v2.1 |
| RN-30/31/42/44/45/46/50 | FR-20 | v2.2 全量 |
| RN-07/08/11/14/15/31/34 | FR-13/FR-14 | v2.2 |
| RN-04/14/30/35/46 | FR-15 | v2.2 |
| RN-04/14/35/36 | FR-16 | v2.2 |

### 18.2 文档追溯

- 上游历史：跨终端远程控制可行性评估、PRD v1.0（仅 A2P MVP）、PRD v1.1（双向控制 + UI 2.0）；这些过程稿已由本文件替代，不再作为现行入口。
- 评审历史：三期 PRD v1.1 与 UI 2.0 Demo 评审提出 4 个 P0，修订结果已吸收到本文件。
- 竞品基线：[GitHub 竞品研究](../research/AirMirror-研究-GitHub竞品-20261121.md)
- v2.0 边界：[体验优化 PRD v2.0](AirMirror-PRD-体验优化-v2.0-20261121.md)
- 性能 SLO：[性能 SLO v2.0](../validation/AirMirror-规范-性能SLO-v2.0.md)
- UI 令牌：[主题令牌规范](../design/AirMirror-规范-主题令牌-v2.0.md)
- UI 专项：[体验 UI 优化 PRD v1.0](AirMirror-PRD-体验UI优化-v1.0-20261109.md)
- 线协议：[私有通道线协议 v1](../protocol/AirMirror-协议-私有通道线协议-v1.md)
- 首帧与音频的最新复核见[当前验证状态](../validation/AirMirror-验证状态-20261129.md)。

---

## 19. 附录：竞品来源与证据

### 19.1 仓库

- scrcpy — <https://github.com/Genymobile/scrcpy>
- scrcpy 开发文档 — <https://github.com/Genymobile/scrcpy/blob/master/doc/develop.md>
- scrcpy 控制文档 — <https://github.com/Genymobile/scrcpy/blob/master/doc/control.md>
- QtScrcpy — <https://github.com/barry-ran/QtScrcpy>
- QtScrcpy 开发文档 — <https://github.com/barry-ran/QtScrcpy/blob/dev/docs/DEVELOP.md>
- RustDesk — <https://github.com/rustdesk/rustdesk>
- Deskflow — <https://github.com/deskflow/deskflow>
- KDE Connect — <https://github.com/KDE/kdeconnect-kde>
- KDE Connect Android — <https://github.com/KDE/kdeconnect-android>
- Sunshine — <https://github.com/SunshineStream/Sunshine>
- Moonlight — <https://github.com/moonlight-stream/moonlight-qt>
- Deskreen — <https://github.com/pavlobu/deskreen>

### 19.2 UI 与设计参考

- Apple Human Interface Guidelines — <https://developer.apple.com/design/human-interface-guidelines/design-principles>
- Material Design 3 Introduction — <https://m2.material.io/design/introduction>
- TeamViewer Improved Android Apps（Material Design、减少 tab、设备列表） — <https://www.teamviewer.com/tr/global/support/knowledge-base/teamviewer-classic/mobile/android/improved-android-apps/>
- RustDesk UI/功能架构 — <https://github.com/rustdesk/rustdesk>
- Moonlight — <https://github.com/moonlight-stream/moonlight-qt>
- 其他产品（Google Home、Apple TV Remote、AnyDesk、Microsoft Remote Desktop、Spotify、Linear、Airbnb）只参考公开界面结构，不复制截图/资产/代码。

> 设计参考仅用于提炼信息架构、状态、组件与交互规律；AirMirror 的品牌色、插画与组件需自建。

### 19.3 证据口径

- Stars/Forks 为 2026-11-26 GitHub API 快照；只作量级参考，不作为产品优劣结论。
- 竞品能力只写 README / LICENSE / 开发文档明示项；未抓取 issue 区，不编造用户反馈。
- 许可证以仓库文件为准：scrcpy/QtScrcpy Apache-2.0；RustDesk AGPL-3.0；Deskflow GPL-2.0（OpenSSL exception）；Sunshine GPL-3.0；KDE Connect GPL-2.0/3.0；Deskreen AGPL-3.0。
- GPL/AGPL 项目只参考架构与交互，不链接、不复制代码；AirMirror 保持 Apache-2.0。

### 19.4 变更记录

| 版本 | 日期 | 变更 |
| --- | --- | --- |
| v1.0 | 2026-11-26 | 首版：基于 T06355 与 GitHub 调研；修正 P2A 盲控缺口，提出 A2P MVP |
| v1.1 | 2026-11-26 | 按产品裁决改为 A2P+P2A 都做、分两阶段；新增 P2A 反向视频/Accessibility/PC 接收端；新增整体 UI 2.0（设计系统、基准、页面、组件、无障碍、验收） |
| v1.2 | 2026-11-26 | 协议/安全修订：能力门禁双轨收口、`k=v` 白名单+转义、nonce/requestId+防刷、`kind=global`、P2A Android 14 FGS+MediaProjection 生命周期、P2P 双端本地拒绝、A2P 隐私口径、P2A 键盘/中键范围、单控制器/多显示器、验收 AC-21～26、工量 75–115 |

---

> 本文为需求与架构评审稿，不代表功能已实现。所有“已实现/已通过”表述仅适用于本文明确引用的既有能力；控制链路本身尚未开发、尚未实测。


