# AirMirror 跨终端远程控制 PRD v1.0（方向修正版）

| 项 | 内容 |
| --- | --- |
| 文档版本 | v1.0（评审稿） |
| 日期 | 2026-11-26 |
| 项目 | AirMirror 三期（`afe29f1b-d4a9-4eb5-9b4e-e1d3136df58a`） |
| 上游输入 | `docs/AirMirror-跨终端远程控制可行性-T06355-20261126.md` |
| 下游实施单 | T06405（原“PC→Android 远程触控 MVP”，方向需按本 PRD 重新裁决） |
| 竞品快照 | GitHub 公开仓库 README / LICENSE / 开发文档，2026-11-26 |
| 测试基线 | E 盘 AVD `airmirror_ui2` / `emulator-5556`，Android 14 / API 34，1920×1080@320dpi；release 003 |
| 文档性质 | 需求定义与架构建议；**不包含代码实现，不宣称功能已验收** |
| 结论 | **T06355 的工程可行性成立，但“PC→Android”作为首发 MVP 存在“盲控”缺口；建议改为 Android→PC 触控 MVP，PC→Android 降为 P1** |

---

## 0. 结论先行

1. **远程控制不是独立产品，而是投屏会话上的一种“控制模式”。** 投屏解决“看得见”，控制解决“点得到、停得掉”；控制必须默认关闭、逐会话授权、可见、可立即停止。
2. **T06355 的方向需要修正。** 原方案让 PC 控制 Android，但 AirMirror 现有链路只有“PC 画面 → Android 显示”，PC 端看不到 Android 屏幕；PC 发过去的点击是“盲点”，用户不知道点到了什么。这不是体验问题，是产品闭环缺失。
3. **建议首发 MVP 改为 Android→PC 触控**：Android 手机/平板正在显示 PC 画面（现有 PC→Android 视频链路），用户直接在手机/平板上点按、拖拽、滚动，Android 把坐标和手势经同一条 TCP 连接回传给 PC，PC 用现有 `java.awt.Robot` 注入鼠标/滚轮。**视频已有、连接已有、加密/鉴权已有，不需要无障碍服务，不需要反向投屏。**
4. **PC→Android 控制降为 P1**：要看到 Android 屏幕，必须先新增 Android→PC 反向视频通道；再叠加 AccessibilityService 注入。工作量约 8–12 周，超出三期。
5. **首版不做 Android→Android 控制**：价值弱、系统碎片化高，且同样受无障碍开启率限制。
6. **发布门仍受 T06402 约束**：T06129 首次投屏 18/20（90%）、首帧中位 12.56s，未达到 95% 发布门；控制功能只能作为 v2.1 beta / 功能开关，不能拿来掩盖首次投屏问题。

**一句话定位：先做“手机/平板当 PC 的无线触控屏”，把闭环跑通；再谈“PC 控制 Android”。**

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
- 代码事实以 AirMirror 当前 HEAD `78d56a9` 为准；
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
| 线上协议规范冻结，未知 type 必须断连 | `docs/protocol/AirMirror-Wire-Spec-v1.md` §3 |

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

这是本文最重要的调研结论：**AirMirror 现有视频方向天然适合 A2P，不适合 P2A。** T06355 把 P2A 作为 MVP，工程上能讲通，但产品上是盲控。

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
| 控制闭环 | Android 端看到 PC 画面，点按/拖拽/滚动能在 PC 上生效；不出现“盲点” |
| 默认安全 | 控制默认关闭；PC 端逐会话授权；未授权 0 注入；访客 token 0 控制；明文会话 0 控制 |
| 可见可停 | 控制中 PC 和 Android 都有常驻标识；任意一端 1 秒内可停止；断线/锁屏自动释放 |
| 低延迟 | 控制指令 P95 ≤100ms（LAN，发送到 PC 注入完成）；不把视频 glass-to-glass 混入该指标 |
| 不回归投屏 | 控制开启后视频首帧/帧率/内存不出现可观测退化；控制关闭时与原版本一致 |
| 可诊断 | 控制请求/授权/注入/停止/失败有本地计数与错误码；不记录坐标轨迹和文本内容 |

### 4.2 非目标

- 不做公网远程控制、云中继、无人值守、账号体系；
- 不做 PC→Android 首版（P1，需反向视频）；
- 不做 Android→Android 首版；
- 不做 root/ADB/Shizuku 注入；
- 不做全局键盘监听/全局热键（MVP 仅 Android 端输入）；
- 不做文件传输/剪贴板/游戏手柄（P1）；
- 不做 iOS/AirPlay/Google Cast；
- 不做 DRM 绕过、盗链、直播源；
- 不把 GPL/AGPL 代码并入本仓库。

### 4.3 与 v2.0 的关系

- **不改变 v2.0 的 9 项 P0 承诺**；控制是 v2.1 增量，不抢占首帧/稳定性修复资源。
- v2.1 先以 **beta / 功能开关** 交付 A2P MVP；发布说明必须写清“局域网、已建立会话、PC 端需授权”。
- T06402（冷启动断连/首帧超时）未收口前，控制不进入稳定版发布门。

---

## 5. 用户与场景

| 用户 | 场景 | 关键诉求 | 成功判据 |
| --- | --- | --- | --- |
| 办公演示者 | PC 投到会议室电视，用手机/平板控 PC | 翻页、暂停、切窗口、点按钮，不想走回电脑 | 手机点一下，PC 1 秒内响应；电视画面不变 |
| 家庭用户 | PC 投到客厅电视/手机，窝在沙发看片 | 暂停、快进、选片、调音量（P1） | 不用起身；手机就是触控板 |
| 平板用户 | 平板接收 PC 画面，想直接点 PC 应用 | 平板当无线触控屏 | 点按坐标准确；拖拽不丢 |
| 讲师/培训 | 平板看课件，控制 PC 上的演示软件 | 翻页、激光笔式操作 | 手势稳定；误触少 |
| 父母/同事 | 同网求助，PC 投到对方手机 | 对方能看到画面并点按 | 有授权、有指示、能停止；不做公网 |

### 5.1 核心旅程（A2P MVP）

1. PC 打开 AirMirror，投屏到 Android 手机/平板（现有链路）。
2. Android 端看到 PC 画面，底部出现“控制这台电脑”按钮（默认不自动进入）。
3. 点击后，PC 端弹出“允许 <设备名> 控制这台电脑？”；默认 30 秒不操作即拒绝。
4. 允许后，Android 进入触控模式：单指点击=左键，拖拽=按住移动，长按=右键，双指上下滑=滚轮。
5. PC 端出现常驻“正在被控制”条；Android 端出现“正在控制 PC”条；任意一端可停止。
6. 停止/断线/锁屏/切后台：立即释放所有按键与鼠标，显示“控制已停止”。

### 5.2 明确不承诺的场景

- 公网/跨网控制（AirMirror 跨网投屏默认关闭，控制不叠加）；
- PC 锁屏/UAC 安全桌面/登录界面（`Robot` 无法可靠注入，直接停止并提示）；
- Android TV 仅遥控器、无触摸屏的设备（MVP 不做 D-pad 控制 PC；P1 再评估）；
- 多显示器（MVP 仅主显示器；P1 再做显示器选择）；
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
| RN-07 | 鼠标左键点击、右键菜单、中键（可配置） | scrcpy 鼠标绑定 | P0 | A2P：左键/右键/中键映射；长按=右键；P2A 另定 |
| RN-08 | 拖拽、滚动、长按 | scrcpy/QtScrcpy | P0 | 单指拖拽、双指滚动、长按右键 |
| RN-09 | 双指缩放、旋转、多指手势 | QtScrcpy 多点触控 | P1 | MVP 不做缩放/旋转；P1 映射 Ctrl+滚轮 |
| RN-10 | 键盘输入、中文、快捷键 | scrcpy 文本/UHID；QtScrcpy 中文输入 | P1 | MVP 不做文本；P1 做焦点文本/IME |
| RN-11 | 返回/Home/最近任务/音量/电源 | scrcpy/QtScrcpy 快捷键 | P1 | MVP 只做鼠标/滚轮；P1 做全局动作 |
| RN-12 | 手柄/按键映射/玩游戏 | QtScrcpy keymap；Sunshine 手柄 | P1 | 不在 MVP；P1 评估 |
| RN-13 | 手机当触控板/演示遥控 | KDE Connect virtual touchpad / presentation remote | P0 | **A2P MVP 的核心形态** |
| RN-14 | 控制中要看得见、随时能停 | RustDesk 会话窗口；AirMirror 信任中心 | P0 | 双端常驻标识 + 1 秒停止 |
| RN-15 | 不要读我的屏幕内容/不要偷看 | RustDesk 隐私；AirMirror 日志脱敏 | P0 | 最小权限、不读窗口内容、不记坐标/文本 |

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
| RN-31 | 无障碍/大字体/高对比/读屏 | AirMirror EN-03；KDE Connect | P1 | 控制 UI 必须可用 TalkBack；MVP 至少内容描述 |
| RN-32 | 不装 App 也能看/控 | Deskreen 浏览器 | P2 | 控制不做浏览器；先把双端闭环 |
| RN-33 | Windows/Mac/Linux 都能用 | scrcpy/QtScrcpy/RustDesk/Deskflow | P1 | MVP Windows；macOS 后续 |
| RN-34 | 不要 root、不要开 ADB | AirMirror 消费级定位；scrcpy 的反例 | P0 | A2P 不需要；P2A 也不用 ADB |
| RN-35 | 默认关闭、可审计、可撤销 | RustDesk；AirMirror TrustRegistry | P0 | 逐会话授权、可见、可停 |
| RN-36 | 老设备/老版本不能误开控制 | AirMirror 协议版本化 | P0 | 能力位协商；老端只读 |

---

## 7. 方向裁决：为什么 MVP 是 A2P，不是 P2A

### 7.1 三条链路的闭环检查

| 方向 | 被控端 | 观看端 | 现有视频 | 需要的输入 | 闭环？ | 结论 |
| --- | --- | --- | --- | --- | --- | --- |
| P2A：PC 控制 Android | Android | PC | **缺 Android→PC** | PC→Android + AccessibilityService | 否 | P1；先补反向视频 |
| A2P：Android 控制 PC | PC | Android | **已有 PC→Android** | Android→PC + PC `Robot` | 是 | **MVP** |
| A2A：Android 控制 Android | Android | Android | 已有 Android→Android | Android→Android + AccessibilityService | 是但价值弱 | 不做 |

### 7.2 对 T06355 的修正点

T06355 的结论“PC→Android 触控 MVP 有条件可行”在**单点技术**上成立：

- PC 能发 `CONTROL`；
- Android 能开 AccessibilityService；
- `dispatchGesture` 能注入触摸。

但它漏了一个产品前提：**PC 端必须能看见 Android 屏幕，才能知道自己点到了什么。** 现有链路是 PC 画面 → Android，不是 Android 画面 → PC；PC 发送点击时，用户看到的仍是自己的桌面，点击却落在 Android 上，属于盲控。盲控不能作为首发体验。

### 7.3 为什么 A2P 更可行

- **视频已存在**：PC 发送端 → Android 接收端，画面就是 PC 桌面；
- **连接已存在**：同一条 TCP 连接是全双工，`CONTROL` 双向可用；
- **注入已存在**：PC 端已有 `java.awt.Robot`，补 `mouseMove/mousePress/mouseWheel` 即可；
- **无需 Android 无障碍**：不碰 `INJECT_EVENTS`、不读窗口内容、不需要用户开无障碍；
- **无需反向视频**：不新增 Android 采集/编码/PC 解码；
- **风险更低**：被控端是 PC，授权弹窗在 PC 上，用户看得见；Android 只是控制器。

### 7.4 P2A 何时再做

只有满足以下全部条件，才进入 P2A：

1. 新增 Android→PC 反向视频（Android MediaProjection 采集 + PC 解码渲染）；
2. PC 端有控制接收器/注入器；
3. Android 端有 AccessibilityService 与权限引导；
4. 有物理 TV/盒子测试矩阵；
5. 产品确认“PC 控制 Android”是独立场景，不与 A2P 抢资源。

在此之前，P2A 只保留技术预研，不进入版本承诺。

---

## 8. 版本范围

| 版本 | 范围 | 入口条件 | 出口条件 |
| --- | --- | --- | --- |
| v2.0 | 不做控制 | 当前发布 | 保持 9 项 P0 承诺 |
| v2.1-beta（本文 MVP） | A2P 触控：点击/拖拽/长按/滚动；PC 授权；双端指示；停止；错误码 | T06402 首帧收口或明确 beta 免责；T06405 方向裁决 | 控制 P95 ≤100ms；0 未授权注入；30 分钟稳定；E AVD + Win10 通过 |
| v2.2 | A2P P1：文本/键盘、剪贴板、多显示器、触控板模式、HUD、多设备 | v2.1 数据达标 | 各项独立验收 |
| v3.0（另立项目） | P2A：PC 控制 Android；A2A；群控 | 反向视频 + AccessibilityService 就绪 | 另立 PRD/预算 |

### 8.1 MVP 边界

**做**

- Android 手机/平板作为控制器；PC 作为被控端；
- 单 PC、单 Android、单会话；
- 单指点击/拖拽/长按；双指上下滚动；右键/中键；
- PC 端逐会话授权；双端常驻标识；1 秒停止；
- 加密会话才允许控制；访客 token 禁止；
- 错误码/本地计数/诊断；
- 1080p 与 720p；横竖屏；Windows 10/11。

**不做**

- 文本/中文输入、全局快捷键、游戏手柄；
- 多显示器、多设备、群控；
- 剪贴板、文件传输、录制；
- P2A/A2A；
- 公网/跨网。

---

## 9. 功能需求（FR）

### FR-01 控制能力协商与会话状态

**目标**：只有双方都支持、且会话已授权时才允许输入。

**要求**

1. `Handshake.Capability.TOUCH_INPUT` 由 PC 发送端与 Android 接收端在握手时声明；只有双方交集才显示控制入口。MVP 将 `TOUCH_INPUT` 解释为“端点支持触控控制”，具体方向由 `control_request` 决定；若评审认为该语义不够清晰，P1 再新增独立的 `REMOTE_CONTROL` 位，MVP 不改老位定义。
2. PC 声明条件：Windows + 输入注入可用 + 用户未在设置中关闭“允许被控制”。
3. Android 声明条件：控制器 UI 可用（手机/平板触摸）；Android TV 仅遥控器时 MVP 不声明（P1 再评估 D-pad）。
4. 控制状态机：`IDLE → REQUESTED → GRANTED → ACTIVE → STOPPED / DENIED / ERROR`。
5. 控制必须发生在 `AUTH_RESULT ok=1` 之后；未授权、访客 token、明文会话一律拒绝。
6. 同一 PC 同时只允许一个控制器；第二个请求返回 `control_busy`。
7. 控制停止后，能力位仍保留，但输入入口回到 `IDLE`；不自动重新授权。
8. 老版本不认识 `TOUCH_INPUT`/新 op：按现有规则忽略，不影响投屏。

**验收**

- 老 APK/老 PC 客户端：控制入口不出现，投屏正常。
- 未授权会话注入 0 次；访客 token 注入 0 次；明文会话注入 0 次。
- 第二个控制器请求被明确拒绝，不影响第一个会话。

**追溯**：RN-04、RN-14、RN-27、RN-35、RN-36。

### FR-02 控制授权与同意

**目标**：被控端（PC）明确知道“谁要控制、控制多久、怎么停”。

**要求**

1. Android 端点击“控制这台电脑”后发送 `control_request`，携带设备名、会话 ID、控制器类型。
2. PC 端弹出模态确认：设备名、来源 IP 掩码、可执行的操作（点击/拖拽/滚动）、30 秒倒计时；默认拒绝。
3. 允许后 PC 返回 `control_result allow=1`；拒绝返回 `allow=0` + `reason`。
4. 已信任设备也**不自动允许控制**；每次会话独立确认（可在设置中关闭“允许被控制”，但不能跳过确认）。
5. PC 端可在控制中随时 `control_stop`；Android 端也可主动停止。
6. 授权超时、窗口关闭、PC 锁屏、应用退出都按拒绝/停止处理。

**验收**

- 30 秒不操作自动拒绝；再次请求可重新弹窗。
- 拒绝后 Android 显示“电脑拒绝了控制请求”，不反复弹窗。
- 已信任设备首次控制仍弹窗；不存在“信任=自动控制”。

**追溯**：RN-04、RN-14、RN-27、RN-35。

### FR-03 输入事件模型

**目标**：用最小、可校验的事件表达触摸/滚轮/按键，不传屏幕内容。

**要求**

1. 复用 `CONTROL` 帧，新增 op：`control_request`、`control_result`、`control_stop`、`input`、`input_stats`。
2. 不改 20 字节帧头；不新增帧类型；未知 type 仍按线协议断连。
3. `input` 载荷为 UTF-8 `k=v`，字段：
   - `seq`：单调递增 uint32；接收端丢弃重复/倒退；
   - `kind`：`tap/drag/long/scroll/button`（MVP）；`text/key` 为 P1；
   - `action`：`down/move/up/cancel`；
   - `x/y`：归一化 [0,1]，相对**视频内容矩形**，不是屏幕像素；
   - `pid`：指针 ID（MVP 0/1）；
   - `btn`：`left/right/middle`；
   - `dy`：滚轮格数；
   - `t`：控制器单调时间 ms（仅诊断，不用于跨设备相减）。
4. 单事件 ≤200B；MVP 上限 60 事件/秒，突发 120；超过限流丢弃 move，保留 down/up，避免卡键。
5. 文本/按键 P1 时单独增加 `text`/`key` kind；MVP 不实现。
6. 接收端对未知 kind/action 忽略并计数，不断连。

**验收**

- 编解码单测覆盖：正常、缺字段、超范围、重复 seq、乱序、超长 payload。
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

1. 新增 `PcInputInjector`：`mouseMove`、`mousePress`、`mouseRelease`、`mouseWheel`；中键/右键映射。
2. 只在 `GRANTED/ACTIVE` 状态注入；`IDLE/STOPPED` 不接收 `input`。
3. 任何停止/断线/异常都执行 `releaseAll()`：释放左/中/右键，清理按下状态，避免 PC 卡键。
4. 控制期间 PC 端显示常驻指示；停止按钮优先响应。
5. PC 锁屏/UAC 安全桌面：注入失败或检测到不可用，立即停止并提示“当前桌面不支持控制”。
6. MVP 只支持主显示器；多显示器 P1。
7. 不读取 PC 屏幕内容以外的数据；不记录鼠标轨迹。

**验收**

- 点击/拖拽/右键/中键/滚轮在 Win10/11 正常应用生效。
- 停止后 1 秒内鼠标按键全部释放；任务管理器/资源管理器无卡键。
- 锁屏/UAC 下不产生盲注入；提示可理解。
- 连续 30 分钟无鼠标漂移/卡死。

**追溯**：RN-07、RN-08、RN-14、RN-15。

### FR-06 Android 控制器 UI

**目标**：手机/平板看 PC 画面时，能自然地从“看”切换到“控”。

**要求**

1. 接收页底部增加“控制这台电脑”入口；未授权/不支持时隐藏或置灰并说明原因。
2. 进入控制后显示半透明底部工具条：`退出控制`、`左键/右键`、`滚动`、`触控板/直接触控`（P1）、`键盘`（P1）。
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
- 单击/拖拽/长按/双指滚动全部生效；误触率可接受。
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
3. **访客禁止**：一次性 token/访客会话禁止控制，服务端直接拒绝。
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

1. 统一错误码：`control_disabled`、`control_busy`、`grant_timeout`、`denied`、`insecure_session`、`guest_forbidden`、`unsupported`、`injection_failed`、`coordinate_out_of_bounds`、`rate_limited`、`session_ended`、`desktop_locked`、`unknown`。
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

### 10.2 P2A（P1）目标架构（仅规划，不实施）

```text
Android 采集/编码 ── VIDEO(反向) ──► PC 解码/渲染
PC 键鼠采集 ── CONTROL(input) ──► Android AccessibilityService 注入
```

需要新增：

- Android→PC 反向视频通道（或第二条连接）；
- PC 解码/渲染窗口；
- Android AccessibilityService + 权限引导；
- 物理 TV/盒子矩阵。

### 10.3 协议扩展

#### 10.3.1 能力位

| 位 | 名称 | 声明端 | 条件 |
| --- | --- | --- | --- |
| 0x04 | `TOUCH_INPUT` | PC + Android | PC 允许被控制；Android 有触摸控制 UI；安全会话 |

> MVP 不新增 `TEXT_INPUT`/`KEY_INPUT` 位；文本/键盘 P1 再议。能力位语义按“控制能力”使用，具体 kind 由 op 字段区分。

#### 10.3.2 CONTROL 新 op

| op | 方向 | 字段 | 说明 |
| --- | --- | --- | --- |
| `control_request` | Android→PC | `from`、`sid`、`kind=phone/tablet` | 请求控制 |
| `control_result` | PC→Android | `allow=1/0`、`reason` | 授权结果 |
| `control_stop` | 双向 | `reason=user/timeout/lock/error` | 停止控制 |
| `input` | Android→PC | `seq`、`kind`、`action`、`x`、`y`、`pid`、`btn`、`dy`、`t` | 输入事件 |
| `input_stats` | PC→Android | `seq`、`injected`、`latencyMs`、`dropped` | 统计/诊断 |

**兼容处理**：`SessionControl.decode` 当前只解析 `op/from/allow`，新字段会被丢弃；实现时应新增 `ControlPacket` 编解码器，按 `op` 分发，保留旧 `SessionControl` 不变。未知 op 继续忽略。

#### 10.3.3 事件示例

```text
op=input&seq=42&kind=tap&action=down&x=0.4231&y=0.3187&pid=0&btn=left&t=123456
op=input&seq=43&kind=tap&action=up&x=0.4231&y=0.3187&pid=0&btn=left&t=123502
op=input&seq=44&kind=scroll&dy=-2&t=123610
op=control_result&allow=1&reason=ok
op=control_stop&reason=user
```

### 10.4 坐标映射算法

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

要求：

- 以**视频内容矩形**为基准，不用 `SurfaceView` 全尺寸；
- 旋转后重新测量 `content`；
- 多显示器 P1；MVP 只主屏；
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
| 协议 | `protocol-core/.../Handshake.kt` | 不改位定义；生产端声明 `TOUCH_INPUT` |
| Android | `app/.../receiver/ReceiverSession.kt` | 握手声明、控制状态机、input 路由、发送 result/stats |
| Android | `app/.../receiver/ReceiverActivity.kt` | 控制入口/工具条/状态提示 |
| Android | `app/.../control/ControlOverlayView.kt`（新） | 触摸手势与坐标归一化 |
| Android | `app/.../control/ControlState.kt`（新） | 状态机/错误码 |
| PC | `pc-client/.../SenderEngine.kt` | 声明能力、接收 input、发送 result/stats |
| PC | `pc-client/.../input/PcInputInjector.kt`（新） | Robot 注入/释放 |
| PC | `pc-client/.../input/CoordinateMapper.kt`（新） | 归一化→屏幕坐标 |
| PC | `pc-client/.../ui/ControlConsentDialog.kt`（新） | 授权弹窗 |
| PC | `pc-client/.../ui/ControlIndicator.kt`（新） | 置顶指示/停止 |
| 文档 | `docs/protocol/AirMirror-Wire-Spec-v1.md` | 追加 CONTROL op 语义，不改帧头 |

### 10.9 架构决策记录（ADR）

| ADR | 决策 | 理由 | 代价 |
| --- | --- | --- | --- |
| ADR-01 | 复用 `CONTROL` op，不新增帧类型 | 线协议冻结；未知 type 必须断连，新增 type 会破老端 | 载荷是字符串，需严格校验 |
| ADR-02 | MVP 选 A2P，不选 P2A | 现有视频方向是 PC→Android；A2P 闭环，P2A 盲控 | 需产品确认场景 |
| ADR-03 | PC 注入用 `Robot`，不引入驱动 | 已有依赖；用户态可用；无额外安装 | 不能处理 UAC/锁屏 |
| ADR-04 | 坐标归一化，不传像素 | 分辨率/旋转/letterbox 解耦 | 需内容矩形测量 |
| ADR-05 | 控制默认关闭、逐会话授权 | 控制风险高于投屏 | 多一步确认 |
| ADR-06 | 控制与视频解耦验收 | T06402 未收口；控制不能掩盖首帧问题 | 发布说明需写已知问题 |

---

## 11. UI 升级方案

### 11.1 设计原则

- **控制是一个模式，不是一排按钮。** 进入控制后，界面变“触控板”，退出恢复“播放器”。
- **双端可见。** 被控端和控制器都必须有常驻状态，不能只在一端提示。
- **不遮挡内容。** 工具条/指示条放在安全区，3 米可读，不压字幕/画面关键区。
- **颜色只表达状态。** 青绿=可用/品牌；红色=正在被控制/危险；琥珀=等待授权；不要用颜色作为唯一信息。
- **默认极简。** 未进入控制时只多一个入口；进入后最多 4 个主操作。

### 11.2 视觉令牌（沿用现有风格）

| 令牌 | 值/来源 | 用途 |
| --- | --- | --- |
| `bg` | `#0B1F3A` | 深蓝底 |
| `surface` | `#12314F` | 卡片/工具条 |
| `accent` | `#17C3B2` | 品牌青绿/可执行 |
| `textPrimary` | `#FFFFFF` | 主文字 |
| `textSecondary` | `#B3FFFFFF` | 次级文字 |
| `danger` | `#FF6B6B` | 正在被控制/停止 |
| `warning` | 新增琥珀语义令牌 | 等待授权/权限缺失 |
| `focus` | `#7FE7DD` | TV/平板焦点环 |

> 新颜色先进语义令牌，不在页面写十六进制；与 `AirMirror-主题令牌实现-20261123` 口径一致。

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
│ [退出] [左键] [右键] [滚动] [停止] │
└────────────────────────────────────┘
```

**要求**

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

## 12. 客户体验提升

### 12.1 前后对比

| 时刻 | 现在 | MVP 之后 |
| --- | --- | --- |
| 看到画面 | 只能看 | 可以点 |
| 想暂停/切应用 | 走回 PC 或找遥控器 | 手机上点一下 |
| 想拖进度条 | 回 PC | 手机上拖 |
| 怕被控制 | 没有控制功能 | 默认关闭 + PC 授权 + 双端可见 + 一键停止 |
| 出错 | 不知道原因 | 错误码 + 原因 + 下一步 |
| 控制结束 | 无 | 1 秒释放鼠标，显示“已停止” |

### 12.2 五个关键体验时刻

1. **入口**：只多一个“控制这台电脑”，不改变投屏主路径。
2. **授权**：PC 弹窗说清“谁、能做什么、怎么停”，30 秒默认拒绝。
3. **首次点击**：手机点哪，PC 光标到哪；2px 内；无“盲点”。
4. **控制中**：双端红点/状态条；工具条不挡内容；可随时停。
5. **退出**：1 秒释放；不卡键；不自动重控；投屏继续。

### 12.3 体验指标

| 指标 | 目标 | 采集 |
| --- | --- | --- |
| 控制入口点击率 | 有控制需求的会话 ≥30%（试运营观察，不作发布门） | 本地计数 |
| 授权成功率 | ≥90%（请求后允许） | 本地计数 |
| 首次输入生效 | ≤2 秒（授权后第一次点击） | 时间戳 |
| 控制指令 P95 | ≤100ms | 发送→注入完成 |
| 注入成功率 | ≥99% | 注入/失败计数 |
| 卡键/卡鼠标 | 0 次/30 分钟 | releaseAll 计数 |
| 控制中止率 | ≤5%（非用户主动） | 错误码统计 |

### 12.4 文案原则

- 一句话说原因，一句话说动作；不写技术名词。
- 例：
  - “电脑拒绝了控制。你可以让电脑端点‘允许控制’再试。”
  - “电脑已锁定，控制已停止。解锁后可重新请求。”
  - “当前设备不支持控制。你仍然可以继续投屏。”
- 禁止：“inject failed”“AccessibilityService null”“ERROR 500”。

---

## 13. 功能扩展路线

### 13.1 P1（v2.2）

| 能力 | 说明 | 依赖 |
| --- | --- | --- |
| 文本/键盘 | Android IME 输入 → PC Unicode 注入；支持中文、快捷键 | `SendInput` Unicode 或剪贴板方案；安全评审 |
| 全局动作 | 返回/Home/最近任务/音量/电源（P2A 才有意义；A2P 可做 PC 快捷键） | 按键映射表 |
| 剪贴板 | 双向文本剪贴板；默认关闭；敏感内容提示 | 现有加密通道；隐私评审 |
| 多显示器 | PC 显示器选择；坐标映射到指定屏 | 显示器枚举 |
| 触控板模式 | 相对移动 + 加速度；适合手机小屏 | 手势设置 |
| 双指缩放/旋转 | 映射 Ctrl+滚轮/快捷键 | 手势状态机 |
| 多设备 | 设备列表、最近设备、切换 | 设备注册表 |
| 文件传输 | 手机↔PC 文件/APK | 现有文件互传计划 |
| 游戏手柄 | Android 手柄/按键映射 → PC | 手柄 API |
| 控制 HUD | 延迟/注入成功率/码率 | 本地埋点 |

### 13.2 P2（v3.0/另立项目）

| 能力 | 说明 | 判断 |
| --- | --- | --- |
| P2A：PC 控制 Android | 反向视频 + AccessibilityService | 8–12 周；另立项目 |
| A2A：Android 控制 Android | 手机控制 TV/平板 | 价值弱；不做 |
| 群控 | 一台控制器控多台 PC/Android | 会议/教室场景成立才做 |
| 会话接力 | 手机→平板切换控制 | 依赖多设备路由 |
| 浏览器控制 | 零安装浏览器触控板 | WebRTC/安全成本高 |
| 录制/截图 | 控制过程留证 | 隐私/存储责任重 |
| 跨网控制 | 公网/中继 | 与“局域网优先、无账号”冲突；不做 |

### 13.3 不做清单

- 账号体系、云中转、广告、默认遥测；
- root/ADB/Shizuku 注入；
- 无人值守/隐藏控制；
- 读取窗口内容、键盘记录、剪贴板偷读；
- DRM 绕过、盗链、直播源；
- GPL/AGPL 代码并入 Apache-2.0 仓库；
- 第三方远控 SDK。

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
| AC-10 | 错误码 | 12 类错误有原因+动作；控制失败投屏仍可用 | FR-09 |
| AC-11 | 无障碍 | TalkBack 可读控制状态/停止按钮；200% 字体不截断 | FR-06 |
| AC-12 | 兼容 | API 22/24/29/31/34 投屏正常；控制不可用只读 | FR-10 |

### 14.2 性能验收

| ID | 指标 | 通过线 | 方法 |
| --- | --- | --- | --- |
| PC-01 | 控制指令 P95 | ≤100ms | Android 发送时间 → PC 注入完成；LAN；≥300 样本 |
| PC-02 | 注入成功率 | ≥99% | injected / received |
| PC-03 | 30 分钟稳定 | 0 卡键/0 漂移/0 崩溃 | E AVD + Win10；60Hz |
| PC-04 | CPU 增量 | ≤3% | 控制开/关对比 |
| PC-05 | 内存增量 | ≤10MB/端 | 30 分钟 PSS/Working Set |
| PC-06 | 视频不回归 | 帧率/丢帧/首帧不因控制下降 | 控制开/关 A/B |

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
| R1 | T06355 方向被推翻，T06405 需重裁 | 排期/资源浪费 | 本 PRD 先评审；T06405 暂不实施，等方向确认 |
| R2 | PC `Robot` 不能处理 UAC/锁屏/提权窗口 | 部分场景不可用 | 明确停止/提示；不承诺安全桌面 |
| R3 | 坐标映射受 letterbox/旋转/系统栏影响 | 点偏 | 内容矩形测量 + 2px 矩阵 + 旋转重算 |
| R4 | Android 端工具条遮挡画面/误触 | 体验差 | 安全区 + 自动淡出 + 返回确认 |
| R5 | 控制被滥用/社会工程 | 信任风险 | 默认关闭、逐会话授权、双端可见、访客禁止、审计 |
| R6 | 首帧 12.56s / 18-20 未达标 | 控制体验被视频拖累 | 先收口 T06402；控制只做 beta |
| R7 | Android TV 无触摸 | 不能当控制器 | MVP 限手机/平板；TV D-pad P1 |
| R8 | 物理设备/ Win11 环境缺失 | 验收不完整 | 明确“待环境”，不虚假标 verified |
| R9 | 许可证 | 合规 | 不复制 GPL/AGPL；只参考架构 |
| R10 | 产品方向与用户预期不一致 | 需求错位 | 用 A2P/P2A 方向裁决表让产品签字 |

### 15.1 依赖

- T06402：首次投屏冷启动断连/首帧超时；控制发布前必须收口或明确 beta 免责。
- T06405：原 PC→Android MVP；需按本 PRD 重新裁决方向。
- 现有 `TrustRegistry`、`PairingLink`、`MediaCipher`、`ReceiverSession.sendControl()`。
- 物理 Android 手机/平板、Win11、Android TV/盒子测试环境。

---

## 16. 实施计划与工作量

| 阶段 | 内容 | 人日 | 出口 |
| --- | --- | ---: | --- |
| M0 方向裁决 | 产品确认 A2P vs P2A；T06405 重裁 | 1–2 | 签字 |
| M1 协议与状态机 | `CONTROL` 新 op、能力位、状态机、单测 | 3–5 | JVM 单测全绿 |
| M2 Android 控制器 | 触控 Overlay、手势、工具条、错误态 | 4–6 | E AVD 点击/拖拽/滚动 |
| M3 PC 注入 | `PcInputInjector`、坐标映射、释放、指示条 | 4–6 | Win10 全用例 |
| M4 安全与 UI | 授权弹窗、双端指示、错误码、日志 | 3–4 | 0 未授权注入 |
| M5 验证 | E AVD 三尺寸 + Win10 + 30 分钟 | 4–6 | AC/PC 通过 |
| **合计** | A2P MVP | **19–29 人日**（约 4–6 周） | |

> T06355 对 P2A 的估算是 21–34 人日；A2P 少了 AccessibilityService 与权限引导，但多了 PC 注入/授权 UI。最终以拆单估算为准，不把本表当承诺。

### 16.1 发布门

1. AC-01～AC-12 全部通过；
2. PC-01～PC-06 全部通过；
3. E AVD 三尺寸 + Win10 实机证据；
4. 0 未授权/访客/明文注入；
5. T06402 收口或发布说明明确 beta 免责；
6. 产品/安全/QA 会签。

---

## 17. 待决问题

| 编号 | 问题 | 建议 | 需要谁定 |
| --- | --- | --- | --- |
| Q1 | 首发方向选 A2P 还是坚持 T06355 的 P2A？ | **A2P**：闭环、无 Android 权限、复用视频；P2A 需反向视频 | 产品负责人 |
| Q2 | A2P 是否允许“已信任设备自动允许控制”？ | **不允许**；每次会话确认 | 产品/安全 |
| Q3 | 文本/键盘是否进 MVP？ | **不进**；P1 再做 Unicode 注入 | 产品/研发 |
| Q4 | Android TV 仅遥控器是否做 D-pad 控制 PC？ | P1；MVP 限手机/平板 | 产品 |
| Q5 | 是否允许 PC 客户端最小化到托盘后继续被控？ | 允许，但指示条常驻、托盘可停 | 产品 |
| Q6 | T06405 是改方向还是关闭重开？ | 建议改标题/描述为 A2P；保留派生溯源 | 项目管理 |
| Q7 | T06402 未收口时是否允许 beta 发布？ | 允许 beta，但发布说明必须写已知问题；不进入稳定版 | 发布负责人 |
| Q8 | 多显示器/剪贴板/文件传输的优先级 | 多显示器 > 剪贴板 > 文件传输 | 产品 |

---

## 18. 追溯矩阵

### 18.1 RN → FR

| RN | FR | 版本 |
| --- | --- | --- |
| RN-01/02/04 | FR-01/02/07/12 | MVP |
| RN-07/08/13/14 | FR-03/04/05/06/07 | MVP |
| RN-15/27/28/29/35/36 | FR-08/10 | MVP |
| RN-16/20/21 | FR-11 | MVP |
| RN-30/31 | FR-06/11 | MVP |
| RN-05/06/09/10/11/12/18/19/23/24/33 | P1 | v2.2 |
| RN-03/25/32 | P2/NG | 后续 |
| RN-17 | T06402 | 发布依赖 |
| RN-22/26/34 | 不做/约束 | — |

### 18.2 文档追溯

- 上游：`docs/AirMirror-跨终端远程控制可行性-T06355-20261126.md`
- 竞品基线：`docs/AirMirror-GitHub竞品调研与优化需求-20261121.md`
- v2.0 边界：`docs/AirMirror-优化PRD-v2.0-20261121.md`
- 性能 SLO：`docs/AirMirror-性能SLO-v2.0-20261122.md`
- UI 令牌：`docs/AirMirror-主题令牌实现-20261123.md`
- 线协议：`docs/protocol/AirMirror-Wire-Spec-v1.md`
- 首帧问题：`docs/AirMirror-发布回归-T06129-20261126.md`、T06402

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

### 19.2 证据口径

- Stars/Forks 为 2026-11-26 GitHub API 快照；只作量级参考，不作为产品优劣结论。
- 竞品能力只写 README / LICENSE / 开发文档明示项；未抓取 issue 区，不编造用户反馈。
- 许可证以仓库文件为准：scrcpy/QtScrcpy Apache-2.0；RustDesk AGPL-3.0；Deskflow GPL-2.0（OpenSSL exception）；Sunshine GPL-3.0；KDE Connect GPL-2.0/3.0；Deskreen AGPL-3.0。
- GPL/AGPL 项目只参考架构与交互，不链接、不复制代码；AirMirror 保持 Apache-2.0。

### 19.3 变更记录

| 版本 | 日期 | 变更 |
| --- | --- | --- |
| v1.0 | 2026-11-26 | 首版：基于 T06355 与 GitHub 调研；修正 P2A 盲控缺口，提出 A2P MVP |

---

> 本文为需求与架构评审稿，不代表功能已实现。所有“已实现/已通过”表述仅适用于本文明确引用的既有能力；控制链路本身尚未开发、尚未实测。
