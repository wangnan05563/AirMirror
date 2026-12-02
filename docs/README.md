# AirMirror 文档索引

本目录只维护现行产品规范、设计契约、技术协议、研究证据、验证状态、质量结论与对外传播素材。任务过程稿、交接快照、待办流转、旧版评审、修复记录及原始日志不再作为正式文档保留。

> 主 PRD 的稳定入口仍为 [`AirMirror-PRD-v1.1.md`](AirMirror-PRD-v1.1.md)，正文当前版本为 v1.6；文件名不随内部版本改名，避免历史引用失效。
> `assets/` 保存原始取证材料，不属于现行规范入口；其中可能包含历史测试结果，判断交付状态以 `validation/` 为准。

## 产品与发布

| 文件 | 内容 |
| --- | --- |
| [AirMirror-PRD-v1.1.md](AirMirror-PRD-v1.1.md) | 主产品需求文档，正文 v1.6 |
| [体验 UI 优化 PRD v1.0](product/AirMirror-PRD-v1.0-体验UI优化-20261109.md) | UX/UI 增量专项基线；与主 PRD 并行，重叠范围以主 PRD 为准 |
| [体验优化 PRD v2.0](product/AirMirror-PRD-v2.0-体验优化-20261121.md) | 39 项体验优化需求与优先级 |
| [跨终端远程控制 PRD v1.2](product/AirMirror-PRD-v1.2-跨终端远程控制-20261126.md) | 现行双向控制、协议、安全与 UI 2.0 规范 |
| [v2.1 交付计划](product/AirMirror-交付计划-v2.1-20261127.md) | P1 画质 HUD 与 PC WGC 单窗口扩展 |
| [v2.0 发布说明](product/AirMirror-发布说明-v2.0-20261126.md) | 候选版交付物、已知问题与发布建议 |
| [v2.0 帮助指南](product/AirMirror-帮助指南-v2.0-20261126.md) | 安装、首次投屏、信任与排障 |
| [UI 2.0 Demo v2](demo/AirMirror-UI2.0-demo-v2.html) | v1.2 PRD 配套双端交互演示，单文件自包含 |

## 宣传与运营

| 文件 | 内容 |
| --- | --- |
| [朋友圈宣传文案（2026-12-02）](promo/AirMirror-宣传-朋友圈文案-20261202.md) | 3 版对外文案、配图、发布细节、事实核对与出图命令；配图与 HTML 源同目录 |

## 设计与交互规范

| 文件 | 内容 |
| --- | --- |
| [UI 基础规范](design/AirMirror-规范-UI基础.md) | 品牌色、字号、焦点、动效与文案基线 |
| [主题令牌 v2.0](design/AirMirror-规范-主题令牌-v2.0.md) | Raw/Semantic/Component 三层、Midnight/Light 与系统明暗 |
| [无障碍规范](design/AirMirror-规范-无障碍.md) | 属性、焦点顺序、读屏与 TC-08 基线 |
| [空态诊断规范](design/AirMirror-规范-空态诊断.md) | 判决映射、四态网络诊断、15 秒窗口与三动作 |
| [错误状态插画规范](design/AirMirror-规范-错误状态插画.md) | 三套插画、错误卡、紧凑布局与加载态 |
| [两步投屏规范](design/AirMirror-规范-两步投屏.md) | 自动选中、扫码回退、发现稳定窗与决策预算 |
| [投屏码轮换规范](design/AirMirror-规范-投屏码轮换.md) | 双层码槽、交叉淡化与低端降级 |
| [TV 布局规范](design/AirMirror-规范-TV布局.md) | 5% 安全区、二维码分档、21:9、长名与 D-pad 焦点链 |

## 安全、配对与信任

| 文件 | 内容 |
| --- | --- |
| [PIN 与访问控制](security/AirMirror-规范-PIN与访问控制.md) | PIN 状态机、锁定策略与三档访问模式 |
| [信任存储 v2](security/AirMirror-规范-信任存储-v2.md) | 记录模型、30 天有效期、迁移与失败回退 |
| [TV 信任中心](security/AirMirror-规范-TV信任中心.md) | 信任列表、撤销、清空与访问控制 UI |
| [二维码配对 v2.0](security/AirMirror-规范-二维码配对-v2.0.md) | 二维码载荷、扫码映射、最近设备与取消 |

## PC 与架构协议

| 文件 | 内容 |
| --- | --- |
| [PC 首启向导 v2.0](pc/AirMirror-规范-PC首启向导-v2.0.md) | 四步首启、错误态与线框 |
| [PC 安装与卸载 v2.0](pc/AirMirror-规范-PC安装与卸载-v2.0.md) | ZIP/setup EXE、静默安装、防火墙与卸载契约 |
| [PC mDNS 协议 v2.0](pc/AirMirror-协议-PC-mDNS-v2.0.md) | `_airmirror._tcp` 发现、记录合成与 UI/CLI 入口 |
| [跨端互投架构](architecture/AirMirror-架构-跨端互投.md) | PC/HarmonyOS 架构评估与可复用边界 |
| [私有通道线协议 v1](protocol/AirMirror-Wire-Spec-v1.md) | AMRC 帧格式、握手、控制与媒体通道 |

## 验证与质量

| 文件 | 内容 |
| --- | --- |
| [当前验证状态（2026-11-29）](validation/AirMirror-验证状态-20261129.md) | 最新通过项、失败结论、验证边界与优先缺口 |
| [体验指标验证方案](validation/AirMirror-方案-体验指标验证.md) | 体验指标、用例与验收判据 |
| [性能 SLO v2.0](validation/AirMirror-规范-性能SLO-v2.0.md) | 首帧、重连、延迟、丢帧、内存与包体标准 |
| [代表设备选型](validation/AirMirror-方案-代表设备选型.md) | A/B/C 设备分级与兼容验证矩阵 |
| [SonarQube 质量报告（2026-11-26）](quality/AirMirror-质量-SonarQube-20261126.md) | 最终指标、质量门禁与构建结果 |

## 调研证据

| 文件 | 内容 |
| --- | --- |
| [GitHub 竞品研究](research/AirMirror-研究-GitHub竞品-20261121.md) | 同类产品能力矩阵与 39 项优化需求 |
| [One UI 7 视觉研究](research/AirMirror-研究-OneUI7视觉-20261115.md) | 视觉方向、组件与平台习惯评估 |
| [竞品数据清洗](research/AirMirror-研究-竞品数据清洗-20261109.md) | 证据分级、许可分类与不可复核项处理 |

## 维护约定

- 新增文档按 `product/`、`design/`、`security/`、`pc/`、`architecture/`、`validation/`、`quality/`、`research/`、`promo/` 归类，并在本索引登记。
- 文件名统一为 `AirMirror-<类型>-<主题>[-v版本][-YYYYMMDD].md`；任务号与需求号写入正文元数据，协议/存储/SLO 等契约保留真实版本号。
- 一次性任务报告、原始日志和过程截图不进入正式文档目录；原始证据放 `assets/` 或 CI，现行结论沉淀到规范或验证状态。
- 文档正文中的 `app/...`、`scripts/...`、`build/...` 路径默认相对仓库根；Markdown 相对链接则相对当前文档。
- 仓库根 `README.md` 是 GitHub 首页入口；单测探测项目根仍以 `settings.gradle.kts` 为标记，不依赖文档文件名。
